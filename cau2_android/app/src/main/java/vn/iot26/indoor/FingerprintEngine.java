package vn.iot26.indoor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/**
 * Fast-response BLE indoor positioning engine:
 * - Two-stage RSSI filtering (2s/5s/10s median + adaptive dB EMA) to stop middle-of-map jitter.
 * - Proximity-weighted least squares with y-axis Kit1-Kit3 differential stabilization for the 4th corner.
 * - Unbounded envelope check to detect and report when the phone leaves the 3-kit area.
 * - Distance-triggered arrow hysteresis (0.80/0.90 m desk, 1.50/1.65 m room).
 */
public final class FingerprintEngine {
    public static final String MODEL_ID = "desk_3x1_p1234_v1";
    public static final String METHOD = "Fingerprint WKNN k=4 + EMA";
    public static final int WINDOW_MS = 2000;
    public static final int MAX_GAP_MS = 5000;
    public static final int MAX_WINDOW_MS = 10000;
    public static final int POSITION_UPDATE_MS = 1000;
    public static final double POSITION_ALPHA = .35;
    public static final double DEFAULT_POWER_1M = -55.0;
    public static final double DEFAULT_PATH_LOSS = 2.0;
    public static final double DESK_ARROW_ON_M = 0.80;
    public static final double DESK_ARROW_OFF_M = 0.90;
    public static final double ROOM_ARROW_ON_M = 1.50;
    public static final double ROOM_ARROW_OFF_M = 1.65;
    private static final double NEAR_ZERO_RAW = 0.15;
    // Antenna coordinates in metres. Both the drawing and distances use this survey.
    static final float[][] KIT={{0,0},{3,0},{0,1}};
    static final String ROOM_METHOD="RSSI least squares + EMA";
    static final float[][] ROOM={{0,0},{4,0},{0,4}};
    private boolean room;
    private final double[] power={DEFAULT_POWER_1M,DEFAULT_POWER_1M,DEFAULT_POWER_1M};
    private double pathLoss=DEFAULT_PATH_LOSS;

    public void configure(boolean enabled,double[] atOneMetre) {
        configure(enabled,atOneMetre,DEFAULT_PATH_LOSS);
    }
    public void configure(boolean enabled,double[] atOneMetre,double n) {
        reset();room=enabled;
        System.arraycopy(atOneMetre,0,power,0,3);
        pathLoss=Math.max(1.4,Math.min(4.0,n));
    }
    public double pathLoss() { return pathLoss; }

    static double separation(int a,int b) {
        return Math.hypot(KIT[a][0]-KIT[b][0],KIT[a][1]-KIT[b][1]);
    }
    /** Khoảng cách giữa ba board tự tính từ bản đồ đang dùng (1-2, 1-3, 2-3). */
    public static double[] baselines(boolean room) {
        float[][] anchors=room?ROOM:KIT;
        return new double[]{
            Math.hypot(anchors[0][0]-anchors[1][0],anchors[0][1]-anchors[1][1]),
            Math.hypot(anchors[0][0]-anchors[2][0],anchors[0][1]-anchors[2][1]),
            Math.hypot(anchors[1][0]-anchors[2][0],anchors[1][1]-anchors[2][1])
        };
    }
    /**
     * Đổi RSSI sang khoảng cách (m) theo mốc 1 m và hệ số suy hao n (mặc định -55 dBm, n=2.0).
     * Khi áp sát anten (raw <= 0.15) kéo mượt về đúng 0.00 m, vẫn giữ đúng 1.00 m tại mốc 1 m.
     */
    public static double rssiToDistance(double rssi,double power1m,double cap) {
        return rssiToDistance(rssi,power1m,DEFAULT_PATH_LOSS,cap);
    }
    public static double rssiToDistance(double rssi,double power1m,double n,double cap) {
        double clampedN=Math.max(1.4,Math.min(4.0,n));
        double raw=Math.pow(10.0,(power1m-rssi)/(10.0*clampedN));
        double d;
        if (raw<=NEAR_ZERO_RAW) d=0.0;
        else if (raw<1.0) d=(raw-NEAR_ZERO_RAW)/(1.0-NEAR_ZERO_RAW);
        else d=raw;
        return Math.max(0.0,Math.min(cap,d));
    }
    private static double weightedCost(float[][] anchors,Double[] d,double x,double y,boolean room) {
        double sum=0;
        for (int i=0;i<3;i++) {
            double di=d[i];
            double denom=di+0.08;
            double w=1.0/(denom*denom);
            double e=Math.hypot(x-anchors[i][0],y-anchors[i][1])-di;
            sum+=w*e*e;
        }
        // Khi không áp sát kit nào (gồm cạnh/góc thứ 4), hiệu khoảng cách Kit 1 - Kit 3
        // giúp ổn định hướng trục y (nửa trên vs nửa dưới) mà không làm lệch nghiệm chính xác.
        double minDist=Math.min(d[0],Math.min(d[1],d[2]));
        if (minDist>0.35) {
            double geomDiffY=Math.hypot(x-anchors[0][0],y-anchors[0][1])
                    -Math.hypot(x-anchors[2][0],y-anchors[2][1]);
            double diffErr=geomDiffY-(d[0]-d[2]);
            sum+=(room?0.15:0.35)*diffErr*diffErr;
        }
        return sum;
    }
    private static double[] solveInBox(Double[] d,boolean room,double minX,double maxX,double minY,double maxY,double coarseStep,int levels) {
        float[][] anchors=room?ROOM:KIT;
        double bestX=(minX+maxX)/2,bestY=(minY+maxY)/2,bestCost=Double.POSITIVE_INFINITY;
        int nx=(int)Math.round((maxX-minX)/coarseStep),ny=(int)Math.round((maxY-minY)/coarseStep);
        for (int ix=0;ix<=nx;ix++) {
            double x=Math.min(maxX,minX+ix*coarseStep);
            for (int iy=0;iy<=ny;iy++) {
                double y=Math.min(maxY,minY+iy*coarseStep);
                double cost=weightedCost(anchors,d,x,y,room);
                if (cost<bestCost) { bestCost=cost;bestX=x;bestY=y; }
            }
        }
        double fine=coarseStep;
        for (int level=0;level<levels;level++) {
            fine/=5.0;
            double cx=bestX,cy=bestY;
            for (int ix=-5;ix<=5;ix++) {
                double x=Math.max(minX,Math.min(maxX,cx+ix*fine));
                for (int iy=-5;iy<=5;iy++) {
                    double y=Math.max(minY,Math.min(maxY,cy+iy*fine));
                    double cost=weightedCost(anchors,d,x,y,room);
                    if (cost<bestCost) { bestCost=cost;bestX=x;bestY=y; }
                }
            }
        }
        return new double[]{bestX,bestY};
    }
    /** Định vị bình phương tối thiểu có trọng số trong biên bản đồ (Bàn 3 × 1 m hoặc Phòng 4 × 4 m). */
    public static double[] locateByDistances(Double[] d,boolean room) {
        double width=room?ROOM[1][0]:KIT[1][0],height=room?ROOM[2][1]:KIT[2][1];
        return solveInBox(d,room,0,width,0,height,0.10,8);
    }
    /** Giải tọa độ mở rộng ngoài khung (±4 m) để phát hiện khi điện thoại bước ra ngoài phạm vi 3 kit. */
    public static double[] locateUnbounded(Double[] d,boolean room) {
        double width=room?ROOM[1][0]:KIT[1][0],height=room?ROOM[2][1]:KIT[2][1];
        return solveInBox(d,room,-4.0,width+4.0,-4.0,height+4.0,0.20,6);
    }
    /** Khoảng cách Euclid từ điểm p tới khung bản đồ [0..W] × [0..H] (0 nếu nằm trong khung). */
    public static double outsideMargin(double[] p,boolean room) {
        double w=room?ROOM[1][0]:KIT[1][0],h=room?ROOM[2][1]:KIT[2][1];
        double ox=p[0]<0?-p[0]:p[0]>w?p[0]-w:0;
        double oy=p[1]<0?-p[1]:p[1]>h?p[1]-h:0;
        return Math.hypot(ox,oy);
    }
    /** Kiểm tra tập khoảng cách 3 kit có nằm ngoài phạm vi hình học của bản đồ hay không. */
    public static boolean isOutOfRangeDistances(Double[] d,boolean room) {
        double minDist=Math.min(d[0],Math.min(d[1],d[2]));
        double meanDist=(d[0]+d[1]+d[2])/3.0;
        if (room) {
            if (minDist>4.50) return true;
            if (minDist<=1.20 || meanDist<=3.80) return false;
            return outsideMargin(locateUnbounded(d,true),true)>1.10;
        }
        if (minDist>2.20) return true;
        if (minDist<=0.60 || meanDist<=2.35) return false;
        return outsideMargin(locateUnbounded(d,false),false)>0.75;
    }
    /** RMS của (khoảng cách hình học - khoảng cách đo); lớn = ba đường tròn không giao nhau. */
    static double distanceResidual(double[] p,Double[] d,boolean room) {
        float[][] anchors=room?ROOM:KIT;
        double sum=0;
        for (int i=0;i<3;i++) {
            double e=Math.hypot(p[0]-anchors[i][0],p[1]-anchors[i][1])-d[i];
            sum+=e*e;
        }
        return Math.sqrt(sum/3);
    }
    /** Ước lượng hệ số suy hao n từ mốc xa khi đứng sát Kit 2 (khoảng cách tới Kit 1 là W). */
    public static double estimatePathLossAtKit2(double rssiKit1,double powerKit1,boolean room) {
        double dist=room?ROOM[1][0]:KIT[1][0];
        double raw=(powerKit1-rssiKit1)/(10.0*Math.log10(dist));
        return Math.max(1.5,Math.min(3.8,raw));
    }
    public static final double[][] REFERENCES = {
        {.5,.25,-52,-65,-45}, {2.5,.25,-60.5,-43,-67},
        {.5,.75,-35,-61,-51}, {2.5,.75,-66,-43,-73}
    };
    public static final class Snapshot {
        public final Double[] rssi = new Double[3];
        public final Double[] distance = new Double[3];
        public final int[] counts = new int[3];
        public final BeaconFrame[] frames = new BeaconFrame[3];
        public final long[] sensorAgeMs = new long[3];
        public boolean available;
        public boolean outOfRange;
        public double x, y;
        public boolean room;
        public int windowMs=WINDOW_MS;
        /** Chỉ số kit (0..2) để vẽ mũi tên khoảng cách khi đứng đủ gần; -1 khi đang ở giữa bản đồ. */
        public int nearKit=-1;
        public double range(int i) {
            float[][] anchors=room?ROOM:KIT;
            return available ? Math.hypot(x-anchors[i][0],y-anchors[i][1]) : Double.NaN;
        }
        public int nearest() {
            if (!available) return -1;
            int best=0;
            for(int i=1;i<KIT.length;i++) if(range(i)<range(best)) best=i;
            return best;
        }
        /** Board gần nhất theo khoảng cách RSSI đo trực tiếp (dùng khi chưa có vị trí / ngoài phạm vi). */
        public int nearestByDistance() {
            int best=-1;
            for (int i=0;i<3;i++)
                if (distance[i]!=null && distance[i]>=0 && (best<0 || distance[i]<distance[best])) best=i;
            return best;
        }
        public String reason = "Chờ đủ 3 kit, mỗi kit ít nhất 3 mẫu trong 2–10 giây";
        public String zone() { if(room) return x<2?"Nửa trái phòng":"Nửa phải phòng"; return x < 1.5 ? "Nửa trái bàn" : "Nửa phải bàn"; }
    }
    private static final class Sample {
        final int rssi; final long time;
        Sample(int value,long at) { rssi=value;time=at; }
    }
    private final ArrayList<ArrayDeque<Sample>> samples = new ArrayList<>();
    private final BeaconFrame[] latest = new BeaconFrame[3];
    private final long[] lastMs = new long[3];
    private final double[] smoothRssi = new double[3];
    private boolean hasSmoothRssi;
    private long positionAt = -1;
    private double positionX, positionY, lastRawX, lastRawY;
    private double lastRawDx, lastRawDy;
    private int rejectedStreak, sameDirStreak, outOfRangeStreak;
    private boolean outOfRangeState, everHadPosition;
    private String outOfRangeReason;
    private int arrowKit = -1;

    public FingerprintEngine() { for (int i=0;i<3;i++) samples.add(new ArrayDeque<>()); }
    public void reset() {
        for (ArrayDeque<Sample> list:samples) list.clear();
        Arrays.fill(latest,null);Arrays.fill(lastMs,0);
        everHadPosition=false;
        clearPosition();
    }
    private void clearPosition() {
        positionAt=-1;positionX=positionY=0;lastRawDx=lastRawDy=0;
        rejectedStreak=0;sameDirStreak=0;outOfRangeStreak=0;
        outOfRangeState=false;outOfRangeReason=null;
        hasSmoothRssi=false;arrowKit=-1;
    }
    public void add(BeaconFrame frame,int rssi,long time) {
        if (frame==null || frame.version!=3 || frame.anchorId<1 || frame.anchorId>3
                || frame.sensorType!=frame.anchorId || rssi>=0 || rssi < -127) return;
        int i=frame.anchorId-1;
        if (latest[i]!=null && time<lastMs[i]) return;
        ArrayDeque<Sample> list=samples.get(i);
        if (!list.isEmpty() && time-lastMs[i]>MAX_GAP_MS) {
            list.clear();
            clearPosition();
        }
        // A repeated callback for the same radio observation must not inflate sample counts.
        if (!list.isEmpty() && list.peekLast().time==time && list.peekLast().rssi==rssi) return;
        list.addLast(new Sample(rssi,time));
        while (list.size()>512) list.removeFirst();
        latest[i]=frame;lastMs[i]=time;
    }
    public Snapshot snapshot(long now) { return snapshot(now,true); }
    /** Read radio freshness and the last filtered point without advancing the filter. */
    public Snapshot current(long now) { return snapshot(now,false); }

    private void updateArrowKit(double px,double py) {
        float[][] anchors=room?ROOM:KIT;
        int best=0;
        double bestDist=Math.hypot(px-anchors[0][0],py-anchors[0][1]);
        for (int i=1;i<3;i++) {
            double di=Math.hypot(px-anchors[i][0],py-anchors[i][1]);
            if (di<bestDist) { best=i;bestDist=di; }
        }
        double onThresh=room?ROOM_ARROW_ON_M:DESK_ARROW_ON_M;
        double offThresh=room?ROOM_ARROW_OFF_M:DESK_ARROW_OFF_M;
        if (bestDist<=onThresh) {
            arrowKit=best;
        } else if (arrowKit>=0) {
            double curDist=Math.hypot(px-anchors[arrowKit][0],py-anchors[arrowKit][1]);
            if (curDist>offThresh) arrowKit=-1;
        }
    }

    private Snapshot snapshot(long now,boolean updatePosition) {
        Snapshot out=new Snapshot();out.room=room;
        boolean ready=true;
        // Expand all three medians together only when a fresh beacon is sparse (2s -> 5s -> 10s).
        for (ArrayDeque<Sample> list:samples) {
            while (!list.isEmpty() && (now-list.peekFirst().time>MAX_WINDOW_MS || list.peekFirst().time>now)) list.removeFirst();
            if (list.isEmpty() || now-list.peekLast().time>MAX_GAP_MS) {
                list.clear();
            }
        }
        int[] tiers={WINDOW_MS,MAX_GAP_MS,MAX_WINDOW_MS};
        out.windowMs=WINDOW_MS;
        for (int tier:tiers) {
            boolean allHaveThree=true;
            for (ArrayDeque<Sample> list:samples) {
                int c=0;
                for (Sample item:list) if (now-item.time<=tier) c++;
                if (c<3) { allHaveThree=false;break; }
            }
            if (allHaveThree) { out.windowMs=tier;break; }
        }
        double cap=1.25*Math.hypot(room?ROOM[1][0]:KIT[1][0],room?ROOM[2][1]:KIT[2][1]);
        double maxIqr=0;
        int missingCount=0;
        StringBuilder missing=new StringBuilder();
        for (int i=0;i<3;i++) {
            ArrayDeque<Sample> list=samples.get(i);
            int count=0;
            for (Sample item:list) if(now-item.time<=out.windowMs) count++;
            double[] values=new double[count];int j=0;
            for (Sample item:list) if(now-item.time<=out.windowMs) values[j++]=item.rssi;
            Arrays.sort(values);
            out.counts[i]=values.length;
            if (values.length>0) {
                out.rssi[i]=values.length%2==1 ? values[values.length/2] : (values[values.length/2-1]+values[values.length/2])/2;
                out.distance[i]=rssiToDistance(out.rssi[i],power[i],pathLoss,cap);
                maxIqr=Math.max(maxIqr,values[(3*values.length)/4]-values[values.length/4]);
            }
            out.sensorAgeMs[i]=latest[i]==null ? Long.MAX_VALUE : now-lastMs[i];
            if (latest[i]!=null && out.sensorAgeMs[i]>=0 && out.sensorAgeMs[i]<=MAX_GAP_MS) out.frames[i]=latest[i];
            if (values.length<3) {
                ready=false;missingCount++;
                if (missing.length()>0) missing.append(", ");
                missing.append("Kit ").append(i+1);
            }
        }
        if (!ready) {
            boolean hadPosition=everHadPosition || positionAt>=0 || outOfRangeState;
            clearPosition();
            if (hadPosition) {
                out.outOfRange=true;
                out.reason="Ngoài phạm vi 3 kit (mất tín hiệu "+missing+")";
            } else if (missingCount<3) {
                out.reason="Chờ đủ 3 kit (đang thiếu "+missing+")";
            }
            return out;
        }
        if (!updatePosition) {
            if (outOfRangeState) {
                if (positionAt>=0 && now>=positionAt && now-positionAt<=2L*MAX_GAP_MS) {
                    out.outOfRange=true;out.available=false;out.reason=outOfRangeReason;return out;
                }
                clearPosition();
            }
            if (positionAt<0 || now<positionAt || now-positionAt>2L*MAX_GAP_MS) {
                clearPosition();out.reason="Chờ lần cập nhật vị trí (1 giây)";return out;
            }
            out.available=true;out.x=positionX;out.y=positionY;out.nearKit=arrowKit;out.reason=null;
            return out;
        }

        long elapsed=positionAt<0 ? 0 : now-positionAt;
        boolean freshStart=positionAt<0 || elapsed<0 || elapsed>2L*MAX_GAP_MS;
        if (freshStart || elapsed>=POSITION_UPDATE_MS) {
            // Kiểm tra ngoài phạm vi trực tiếp từ trung vị 2 giây (đã lọc 8–10 gói BLE)
            // với xác nhận 2 nhịp liên tiếp để phát hiện nhanh khi người dùng bước ra ngoài biên.
            Double[] rawUnbounded=new Double[3];
            for (int i=0;i<3;i++) rawUnbounded[i]=rssiToDistance(out.rssi[i],power[i],pathLoss,20.0);
            boolean rawOut=isOutOfRangeDistances(rawUnbounded,room);
            if (rawOut) {
                outOfRangeStreak++;
                if (freshStart || outOfRangeState || outOfRangeStreak>=2) {
                    int nearId=out.nearestByDistance();
                    double nearD=nearId>=0 ? rawUnbounded[nearId] : Double.NaN;
                    outOfRangeState=true;everHadPosition=true;
                    outOfRangeReason=nearId>=0
                            ? String.format(Locale.US,"Ngoài phạm vi 3 kit (gần Kit %d nhất ≈ %.2f m)",nearId+1,nearD)
                            : "Ngoài phạm vi 3 kit";
                    positionAt=now;arrowKit=-1;hasSmoothRssi=false;
                    out.outOfRange=true;out.available=false;out.reason=outOfRangeReason;
                    return out;
                }
                positionAt=now;
                out.available=true;out.x=positionX;out.y=positionY;out.nearKit=arrowKit;out.reason=null;
                return out;
            }
            // Trong phòng 4 × 4 m, nếu 3 khoảng cách đo thô đều ở xa nhưng hoàn toàn không thể
            // giao nhau (vd: cả 3 kit cùng 1 m), bỏ qua tối đa 2 nhịp trước khi làm bẩn smoothRssi.
            if (room && !freshStart && !outOfRangeState && rejectedStreak<2) {
                double rawMin=Math.min(out.distance[0],Math.min(out.distance[1],out.distance[2]));
                double rawMean=(out.distance[0]+out.distance[1]+out.distance[2])/3.0;
                double[] rawPoint=locateByDistances(out.distance,true);
                double rawShift=Math.hypot(rawPoint[0]-positionX,rawPoint[1]-positionY);
                double rawResid=distanceResidual(rawPoint,out.distance,true);
                if (rawMin>0.35 && rawShift>1.0 && rawResid>Math.max(1.5,0.5*rawMean)) {
                    rejectedStreak++;positionAt=now;
                    out.available=true;out.x=positionX;out.y=positionY;out.nearKit=arrowKit;out.reason=null;
                    return out;
                }
            }
            // Tầng 1: làm mượt RSSI trên miền dB trước khi đổi sang khoảng cách (mét)
            // để nhiễu đa đường ±2–3 dB ở giữa bản đồ không bị hàm mũ khuếch đại thành nhảy vị trí.
            if (freshStart || !hasSmoothRssi || outOfRangeState) {
                for (int i=0;i<3;i++) smoothRssi[i]=out.rssi[i];
                hasSmoothRssi=true;
            } else {
                for (int i=0;i<3;i++) {
                    double delta=Math.abs(out.rssi[i]-smoothRssi[i]);
                    double beta;
                    if (out.rssi[i]>=power[i]+15.0) beta=0.80;
                    else if (delta<=3.0) beta=0.25;
                    else if (delta<=5.0) beta=0.45;
                    else beta=0.70;
                    smoothRssi[i]+=beta*(out.rssi[i]-smoothRssi[i]);
                }
            }
            Double[] solveDist=new Double[3];
            for (int i=0;i<3;i++) solveDist[i]=rssiToDistance(smoothRssi[i],power[i],pathLoss,cap);
            // Đang ở trong phạm vi 3 kit.
            boolean returningFromOutside=outOfRangeState;
            outOfRangeStreak=0;outOfRangeState=false;outOfRangeReason=null;
            double[] point=locateByDistances(solveDist,room);
            double resid=room ? distanceResidual(point,solveDist,true) : 0;
            if (freshStart || returningFromOutside) {
                positionX=lastRawX=point[0];positionY=lastRawY=point[1];positionAt=now;
                lastRawDx=lastRawDy=0;rejectedStreak=0;sameDirStreak=0;everHadPosition=true;
                updateArrowKit(positionX,positionY);
            } else {
                double dx=point[0]-positionX,dy=point[1]-positionY;
                double shift=Math.hypot(dx,dy);
                double mean=(solveDist[0]+solveDist[1]+solveDist[2])/3.0;
                double minDist=Math.min(solveDist[0],Math.min(solveDist[1],solveDist[2]));
                if (room && minDist>0.35 && shift>1.0 && resid>Math.max(1.5,0.5*mean) && rejectedStreak<2) {
                    rejectedStreak++;positionAt=now;
                } else {
                    rejectedStreak=0;
                    double conf=1.0/(1.0+Math.pow(maxIqr/5.0,2));
                    boolean confirmed=Math.hypot(point[0]-lastRawX,point[1]-lastRawY)<.35;
                    boolean sameDir=(point[0]-lastRawX)*lastRawDx+(point[1]-lastRawY)*lastRawDy>0;
                    double alpha;
                    if (minDist<=0.05 && confirmed) {
                        alpha=shift<=0.50 ? 1.0 : 0.85;
                        sameDirStreak=0;
                    } else if (minDist<=0.35) {
                        double base=0.35*conf+0.05;
                        if (shift>.35) {
                            sameDirStreak=sameDir?sameDirStreak+1:0;
                            if (confirmed && minDist<=0.15) alpha=Math.max(base,0.75);
                            else if (confirmed && conf>0.35) alpha=Math.max(base,0.60);
                            else if (sameDirStreak>=1 && conf>0.40) alpha=Math.max(base,0.50);
                            else alpha=Math.min(base,.25/shift);
                        } else {
                            sameDirStreak=0;
                            if (minDist<=0.15 && confirmed) alpha=Math.max(base,0.65);
                            else if (shift<.15) alpha=base*.5;
                            else alpha=base;
                        }
                    } else {
                        // Vùng giữa bản đồ: thêm deadband chống rung khi đứng yên,
                        // nhưng vẫn bám nhanh khi di chuyển thật cùng hướng hoặc đổi vị trí rõ ràng.
                        if (shift<.25) {
                            sameDirStreak=0;
                            alpha=shift<.12 ? 0.06 : 0.12*conf+0.03;
                        } else {
                            sameDirStreak=sameDir?sameDirStreak+1:0;
                            if (confirmed && shift>.45 && conf>0.40) alpha=0.45;
                            else if (sameDirStreak>=2 && conf>0.40) alpha=0.50;
                            else if (shift>.35) alpha=Math.min(0.22*conf+0.04,.20/shift);
                            else alpha=0.18*conf+0.04;
                        }
                    }
                    positionX+=alpha*dx;positionY+=alpha*dy;positionAt=now;
                    lastRawDx=point[0]-lastRawX;lastRawDy=point[1]-lastRawY;
                    lastRawX=point[0];lastRawY=point[1];
                    updateArrowKit(positionX,positionY);
                }
            }
        }
        if (outOfRangeState) {
            out.outOfRange=true;out.available=false;out.reason=outOfRangeReason;
            return out;
        }
        out.available=true;out.x=positionX;out.y=positionY;out.nearKit=arrowKit;out.reason=null;
        return out;
    }

    // Search the floor in 5 cm increments. Penalize multiplicative range errors
    // equally for near and distant beacons. Grid spacing is not accuracy.
    static double[] locateRoom(Double[] ranges) {
        double min=Double.POSITIVE_INFINITY;
        double[] best=new double[2];
        for(int ix=0;ix<=80;ix++) for(int iy=0;iy<=80;iy++) {
            double x=ix*.05,y=iy*.05,cost=0;
            for(int i=0;i<ROOM.length;i++) {
                double d=Math.hypot(x-ROOM[i][0],y-ROOM[i][1]);
                double residual=Math.log(Math.max(.1,d)/Math.max(.1,ranges[i]));
                cost+=residual*residual;
            }
            if(cost<min) { min=cost;best[0]=x;best[1]=y; }
        }
        return best;
    }
    public static double[] locate(Double[] rssi) {
        if (rssi==null || rssi.length!=3) throw new IllegalArgumentException("Cần ba RSSI");
        for (Double n:rssi) if (n==null || !Double.isFinite(n) || n>=0 || n < -127) throw new IllegalArgumentException("RSSI không hợp lệ");
        double x=0,y=0,total=0;
        for (double[] reference:REFERENCES) {
            double squared=0;
            for (int j=0;j<3;j++) squared+=Math.pow(rssi[j]-reference[j+2],2);
            if (squared<1e-18) return new double[]{reference[0],reference[1]};
            double w=1/squared;
            x+=w*reference[0];y+=w*reference[1];total+=w;
        }
        return new double[]{x/total,y/total};
    }
    public static double soilPercent(long raw) { return Math.max(0,Math.min(100,100.0*(3102-raw)/(3102-2250))); }
}
