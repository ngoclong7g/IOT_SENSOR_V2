package vn.iot26.indoor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;

/** Fast-response RSSI medians (2s/5s/10s), proximity-weighted least squares and adaptive 1s EMA. */
public final class FingerprintEngine {
    public static final String MODEL_ID = "desk_3x1_p1234_v1";
    public static final String METHOD = "Fingerprint WKNN k=4 + EMA";
    public static final int WINDOW_MS = 2000;
    public static final int MAX_GAP_MS = 5000;
    public static final int MAX_WINDOW_MS = 10000;
    public static final int POSITION_UPDATE_MS = 1000;
    public static final double POSITION_ALPHA = .35;
    private static final double NEAR_ZERO_RAW = 0.15;
    // Antenna coordinates in metres. Both the drawing and distances use this survey.
    static final float[][] KIT={{0,0},{3,0},{0,1}};
    static final String ROOM_METHOD="RSSI least squares + EMA";
    static final float[][] ROOM={{0,0},{4,0},{0,4}};
    private boolean room;
    private final double[] power={-59,-59,-59};
    public void configure(boolean enabled,double[] atOneMetre) {
        reset();room=enabled;
        System.arraycopy(atOneMetre,0,power,0,3);
    }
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
     * Đổi RSSI sang khoảng cách (m) theo mốc 1 m đã hiệu chuẩn (mặc định -59 dBm, n=2.5).
     * Khi đưa điện thoại sát anten (raw <= 0.15, tương đương RSSI >= power + 20.6 dB) thì
     * kéo mượt về đúng 0.00 m thay vì bị chặn sàn 0.15 m, vẫn giữ nguyên 1.00 m tại mốc 1 m.
     */
    public static double rssiToDistance(double rssi,double power1m,double cap) {
        double raw=Math.pow(10.0,(power1m-rssi)/25.0);
        double d;
        if (raw<=NEAR_ZERO_RAW) d=0.0;
        else if (raw<1.0) d=(raw-NEAR_ZERO_RAW)/(1.0-NEAR_ZERO_RAW);
        else d=raw;
        return Math.max(0.0,Math.min(cap,d));
    }
    private static double weightedCost(float[][] anchors,Double[] d,double x,double y) {
        double sum=0;
        for (int i=0;i<3;i++) {
            double di=d[i];
            double w=1.0/((di+0.05)*(di+0.05));
            double e=Math.hypot(x-anchors[i][0],y-anchors[i][1])-di;
            sum+=w*e*e;
        }
        return sum;
    }
    /**
     * Định vị bình phương tối thiểu có trọng số ưu tiên mốc gần trong biên bản đồ
     * (dùng chung cho cả Bàn 3 × 1 m và Phòng 4 × 4 m). Mốc ở rất gần (d -> 0) có
     * trọng số lớn để khi đứng sát kit chấm tiến sát 0.00 m thay vì bị kéo lệch bởi
     * sai số đa đường của các kit ở xa hay bị nhốt trong hộp P1–P4.
     */
    public static double[] locateByDistances(Double[] d,boolean room) {
        float[][] anchors=room?ROOM:KIT;
        double width=room?ROOM[1][0]:KIT[1][0],height=room?ROOM[2][1]:KIT[2][1];
        double step=0.10;
        double bestX=width/2,bestY=height/2,bestCost=Double.POSITIVE_INFINITY;
        int nx=(int)Math.round(width/step),ny=(int)Math.round(height/step);
        for (int ix=0;ix<=nx;ix++) {
            double x=Math.min(width,ix*step);
            for (int iy=0;iy<=ny;iy++) {
                double y=Math.min(height,iy*step);
                double cost=weightedCost(anchors,d,x,y);
                if (cost<bestCost) { bestCost=cost;bestX=x;bestY=y; }
            }
        }
        double fine=step;
        for (int level=0;level<8;level++) {
            fine/=5.0;
            double cx=bestX,cy=bestY;
            for (int ix=-5;ix<=5;ix++) {
                double x=Math.max(0,Math.min(width,cx+ix*fine));
                for (int iy=-5;iy<=5;iy++) {
                    double y=Math.max(0,Math.min(height,cy+iy*fine));
                    double cost=weightedCost(anchors,d,x,y);
                    if (cost<bestCost) { bestCost=cost;bestX=x;bestY=y; }
                }
            }
        }
        return new double[]{bestX,bestY};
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
        public double x, y;
        public boolean room;
        public int windowMs=WINDOW_MS;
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
        /** Board gần nhất theo khoảng cách RSSI đo trực tiếp (dùng khi chưa có vị trí). */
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
    private long positionAt = -1;
    private double positionX, positionY, lastRawX, lastRawY;
    private double lastRawDx, lastRawDy;
    private int rejectedStreak, sameDirStreak;
    public FingerprintEngine() { for (int i=0;i<3;i++) samples.add(new ArrayDeque<>()); }
    public void reset() {
        for (ArrayDeque<Sample> list:samples) list.clear();
        Arrays.fill(latest,null);Arrays.fill(lastMs,0);
        clearPosition();
    }
    private void clearPosition() { positionAt=-1;positionX=positionY=0;lastRawDx=lastRawDy=0;rejectedStreak=0;sameDirStreak=0; }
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
        // Trần 1.25 × đường chéo bản đồ chống bùng nổ trường xa; sàn 0.00 m khi áp sát anten.
        double cap=1.25*Math.hypot(room?ROOM[1][0]:KIT[1][0],room?ROOM[2][1]:KIT[2][1]);
        double maxIqr=0;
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
                out.distance[i]=rssiToDistance(out.rssi[i],power[i],cap);
                maxIqr=Math.max(maxIqr,values[(3*values.length)/4]-values[values.length/4]);
            }
            out.sensorAgeMs[i]=latest[i]==null ? Long.MAX_VALUE : now-lastMs[i];
            if (latest[i]!=null && out.sensorAgeMs[i]>=0 && out.sensorAgeMs[i]<=MAX_GAP_MS) out.frames[i]=latest[i];
            if (values.length<3) ready=false;
        }
        if (!ready) { clearPosition();return out; }
        if (!updatePosition && (positionAt<0 || now<positionAt || now-positionAt>2L*MAX_GAP_MS)) {
            clearPosition();out.reason="Chờ lần cập nhật vị trí (1 giây)";return out;
        }
        // UI reads and uploads may request the same snapshot many times. Apply the EMA
        // at most once per POSITION_UPDATE_MS (1s), never once per render/callback. Reacquisition
        // starts at the fresh estimate instead of dragging along a stale position.
        long elapsed=positionAt<0 ? 0 : now-positionAt;
        if (updatePosition) {
            // Dùng chung định vị khoảng cách có trọng số ưu tiên mốc gần cho cả Bàn 3 × 1 m
            // và Phòng 4 × 4 m (loại bỏ bảng P1–P4 bị đảo Kit 1 ↔ Kit 3 và bẫy hộp 0.5–2.5 m).
            double[] point=locateByDistances(out.distance,room);
            double resid=room ? distanceResidual(point,out.distance,true) : 0;
            if (positionAt<0 || elapsed<0 || elapsed>2L*MAX_GAP_MS) {
                positionX=lastRawX=point[0];positionY=lastRawY=point[1];positionAt=now;
                lastRawDx=lastRawDy=0;rejectedStreak=0;sameDirStreak=0;
            } else if (elapsed>=POSITION_UPDATE_MS) {
                double dx=point[0]-positionX,dy=point[1]-positionY;
                double shift=Math.hypot(dx,dy);
                double mean=(out.distance[0]+out.distance[1]+out.distance[2])/3;
                double minDist=Math.min(out.distance[0],Math.min(out.distance[1],out.distance[2]));
                if (room && minDist>0.35 && shift>1.0 && resid>Math.max(1.5,0.5*mean) && rejectedStreak<2) {
                    // Ba khoảng cách đều ở xa và không thể giao nhau trên bản đồ 4 × 4 m:
                    // bỏ qua tối đa 2 nhịp để chống nhảy điểm giả, không chặn khi áp sát kit.
                    rejectedStreak++;positionAt=now;
                } else {
                    rejectedStreak=0;
                    double conf=1.0/(1.0+Math.pow(maxIqr/5.0,2));
                    double alpha=0.35*conf+0.05;
                    boolean confirmed=Math.hypot(point[0]-lastRawX,point[1]-lastRawY)<.35;
                    if (minDist<=0.05 && confirmed) {
                        alpha=shift<=0.50 ? 1.0 : Math.max(alpha,0.85);
                    } else if (shift>.35) {
                        boolean sameDir=(point[0]-lastRawX)*lastRawDx+(point[1]-lastRawY)*lastRawDy>0;
                        sameDirStreak=sameDir?sameDirStreak+1:0;
                        if (confirmed && minDist<=0.15) alpha=Math.max(alpha,0.75);
                        else if (confirmed && conf>0.35) alpha=Math.max(alpha,0.60);
                        else if (sameDirStreak>=1 && conf>0.40) alpha=Math.max(alpha,0.50);
                        else alpha=Math.min(alpha,.25/shift);
                    } else {
                        sameDirStreak=0;
                        if (minDist<=0.15 && confirmed) alpha=Math.max(alpha,0.65);
                        else if (shift<.15) alpha*=.5;
                    }
                    positionX+=alpha*dx;positionY+=alpha*dy;positionAt=now;
                    lastRawDx=point[0]-lastRawX;lastRawDy=point[1]-lastRawY;
                    lastRawX=point[0];lastRawY=point[1];
                }
            }
        }
        out.available=true;out.x=positionX;out.y=positionY;out.reason=null;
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
            // All four references participate. Removing the hard third/fourth cutoff
            // avoids jumps when nearly equal RSSI distances exchange their ranking.
            // Inverse-square weights retain local reference detail instead of
            // pulling every estimate towards the centre of the reference map.
            double w=1/squared;
            x+=w*reference[0];y+=w*reference[1];total+=w;
        }
        return new double[]{x/total,y/total};
    }
    public static double soilPercent(long raw) { return Math.max(0,Math.min(100,100.0*(3102-raw)/(3102-2250))); }
}
