package vn.iot26.indoor;

import org.junit.Test;
import org.json.JSONObject;
import static org.junit.Assert.*;

/** Radio replays, near-contact accuracy, middle-of-map stability, 4th corner and out-of-range tests. */
public class PositionStabilityTest {
    private static final Double[] NEAR_KIT1={-34.,-65.,-56.};
    private static final Double[] NEAR_KIT2={-64.5,-34.,-62.};
    private static final Double[] NEAR_KIT3={-56.,-67.,-34.};
    private static final Double[] DESK_CENTER={-59.,-59.,-59.}; // d ≈ 1.58 m tới cả 3 kit ở mặc định -55 dBm, n=2.0
    private static final Double[] PHOTO_A={-56.,-62.,-60.};
    private static final Double[] PHOTO_B={-53.,-61.,-58.};

    @Test public void rangesAndNearestFollowMap() {
        FingerprintEngine.Snapshot s=new FingerprintEngine.Snapshot();
        assertEquals(-1,s.nearest());
        s.available=true;s.x=.5;s.y=.25;
        assertEquals(0,s.nearest());assertEquals(Math.hypot(.5,.25),s.range(0),1e-8);
        s.y=.75;assertEquals(2,s.nearest());
        s.x=2.5;assertEquals(1,s.nearest());
        assertEquals(Math.sqrt(10),FingerprintEngine.separation(1,2),1e-8);
    }
    @Test public void standingNextToEachKitIdentifiesCorrectKitAndNearZeroDistanceOnDesk() {
        FingerprintEngine e=new FingerprintEngine();
        samples(e,NEAR_KIT1,1000);
        FingerprintEngine.Snapshot s1=e.snapshot(1000);
        assertTrue(s1.available);assertFalse(s1.outOfRange);
        assertEquals("Đứng sát Kit 1 phải chỉ Kit 1, không đảo sang Kit 3",0,s1.nearest());
        assertEquals(0,s1.nearKit);
        assertEquals(0.0,s1.distance[0],1e-9);
        assertTrue("Khoảng cách bản đồ khi sát Kit 1 phải < 2 cm (actual="+s1.range(0)+")",s1.range(0)<.02);

        e.reset();samples(e,NEAR_KIT2,2000);
        FingerprintEngine.Snapshot s2=e.snapshot(2000);
        assertTrue(s2.available);assertFalse(s2.outOfRange);
        assertEquals("Đứng sát Kit 2 phải chỉ Kit 2",1,s2.nearest());
        assertEquals(1,s2.nearKit);
        assertEquals(0.0,s2.distance[1],1e-9);
        assertTrue("Khoảng cách bản đồ khi sát Kit 2 phải < 2 cm (actual="+s2.range(1)+")",s2.range(1)<.02);

        e.reset();samples(e,NEAR_KIT3,3000);
        FingerprintEngine.Snapshot s3=e.snapshot(3000);
        assertTrue(s3.available);assertFalse(s3.outOfRange);
        assertEquals("Đứng sát Kit 3 phải chỉ Kit 3, không đảo sang Kit 1",2,s3.nearest());
        assertEquals(2,s3.nearKit);
        assertEquals(0.0,s3.distance[2],1e-9);
        assertTrue("Khoảng cách bản đồ khi sát Kit 3 phải < 2 cm (actual="+s3.range(2)+")",s3.range(2)<.02);
    }
    @Test public void standingInMiddleIsSteadyAndHidesProximityArrow() {
        FingerprintEngine e=new FingerprintEngine();
        samples(e,DESK_CENTER,1000);
        FingerprintEngine.Snapshot prev=e.snapshot(1000);
        assertTrue(prev.available);
        assertEquals("Ở giữa bàn (1.58 m > 0.80 m) không được hiện mũi tên khoảng cách",-1,prev.nearKit);
        assertEquals(1.5,prev.x,.05);assertEquals(.5,prev.y,.05);

        // Nhiễu ±3 dB luân phiên quanh tâm bàn mỗi giây không được làm chấm nhảy lung tung.
        Double[][] flutter={
            {-56.,-62.,-59.},{-62.,-56.,-59.},{-59.,-57.,-62.},{-57.,-61.,-57.},
            {-61.,-58.,-60.},{-58.,-61.,-58.},{-60.,-57.,-61.},{-59.,-60.,-58.}
        };
        for (int k=0;k<flutter.length;k++) {
            long now=2000+k*1000L;
            samples(e,flutter[k],now);
            FingerprintEngine.Snapshot cur=e.snapshot(now);
            assertTrue("Nhiễu nhẹ ở giữa bàn không được báo nhầm ngoài phạm vi",cur.available && !cur.outOfRange);
            assertEquals("Vẫn ở giữa bàn nên không bật mũi tên",-1,cur.nearKit);
            double step=Math.hypot(cur.x-prev.x,cur.y-prev.y);
            assertTrue("Bước nhảy khi đứng yên ở giữa phải nhỏ (step="+step+", k="+k+")",step<.12);
            assertTrue("Chấm phải giữ quanh tâm bàn (err="+Math.hypot(cur.x-1.5,cur.y-.5)+")",
                Math.hypot(cur.x-1.5,cur.y-.5)<.30);
            prev=cur;
        }
    }
    @Test public void proximityArrowTurnsOnNearKitAndTurnsOffInMiddleWithHysteresis() {
        FingerprintEngine e=new FingerprintEngine();
        // Tâm bàn: cách Kit 1 ≈ 1.58 m -> mũi tên tắt.
        samples(e,DESK_CENTER,1000);
        assertEquals(-1,e.snapshot(1000).nearKit);

        // Lại gần Kit 1 (~0.35 m) -> mũi tên bật chỉ Kit 1.
        e.reset();
        samples(e,new Double[]{-47.,-64.,-55.},2000);
        FingerprintEngine.Snapshot near=e.snapshot(2000);
        assertTrue(near.available);
        assertTrue("Cách Kit 1 phải <= 0.80 m (actual="+near.range(0)+")",near.range(0)<=.80);
        assertEquals("Trong ngưỡng <= 0.80 m phải bật mũi tên Kit 1",0,near.nearKit);

        // Ra xa lại vùng giữa (> 0.90 m) -> mũi tên tắt.
        e.reset();
        samples(e,DESK_CENTER,5000);
        assertEquals(-1,e.snapshot(5000).nearKit);
    }
    @Test public void fourthCornerLocatesAccuratelyAndStaysInRange() {
        // Bàn 3 × 1 m: góc trống thứ 4 là (3, 1), khoảng cách thật [3.16, 1.00, 3.00] -> RSSI ≈ [-65, -55, -64.5].
        FingerprintEngine desk=new FingerprintEngine();
        samples(desk,new Double[]{-65.,-55.,-64.},1000);
        FingerprintEngine.Snapshot sd=desk.snapshot(1000);
        assertTrue("Góc thứ 4 trên bàn phải ở trong phạm vi",sd.available && !sd.outOfRange);
        assertTrue("Góc thứ 4 phải ở phía phải (x="+sd.x+")",sd.x>2.5);
        assertTrue("Góc thứ 4 phải ở nửa trên (y="+sd.y+")",sd.y>.65);

        // Phòng 4 × 4 m: góc trống thứ 4 là (4, 4), khoảng cách thật [5.66, 4.00, 4.00] -> RSSI ≈ [-70, -67, -67].
        FingerprintEngine room=new FingerprintEngine();
        room.configure(true,new double[]{-55,-55,-55},2.0);
        samples(room,new Double[]{-70.,-67.,-67.},1000);
        FingerprintEngine.Snapshot sr=room.snapshot(1000);
        assertTrue("Góc thứ 4 trong phòng 4x4 phải ở trong phạm vi",sr.available && !sr.outOfRange);
        assertTrue("Góc thứ 4 phòng 4x4 phải ở góc trên phải (x="+sr.x+", y="+sr.y+")",sr.x>3.5 && sr.y>3.5);
    }
    @Test public void leavingThreeKitAreaTriggersOutOfRangeAndRecoversOnReturn() throws Exception {
        // Bắt đầu quét khi đang đứng sẵn ngoài phạm vi (cách cả 3 kit > 3.5 m).
        FingerprintEngine freshOut=new FingerprintEngine();
        samples(freshOut,new Double[]{-66.,-66.,-66.},1000);
        FingerprintEngine.Snapshot s0=freshOut.snapshot(1000);
        assertFalse(s0.available);assertTrue(s0.outOfRange);
        assertTrue(s0.reason.contains("Ngoài phạm vi 3 kit"));
        JSONObject payload=MobileEvent.create(s0,"phone_01","out:1",1000);
        assertFalse(payload.getJSONObject("frame").getBoolean("position_available"));
        assertTrue(payload.getJSONObject("frame").isNull("x_m"));
        assertTrue(payload.getJSONObject("frame").getString("position_reason").contains("Ngoài phạm vi"));

        // Đang đứng trong bàn tại Kit 1, rồi đi ra ngoài phía phải bàn (4.5, 0.5) -> d ≈ [4.5, 1.6, 4.5].
        FingerprintEngine e=new FingerprintEngine();
        samples(e,NEAR_KIT1,1000);
        assertTrue(e.snapshot(1000).available);
        FingerprintEngine.Snapshot cur=null;
        for (int i=1;i<=5;i++) {
            long now=1000+i*1000L;
            samples(e,new Double[]{-68.,-59.,-68.},now);
            cur=e.snapshot(now);
        }
        assertTrue("Đi ra ngoài biên bàn phải báo Ngoài phạm vi 3 kit",cur.outOfRange && !cur.available);
        assertEquals(-1,cur.nearKit);

        // Bước quay lại sát Kit 2 -> phục hồi vị trí ngay lập tức.
        samples(e,NEAR_KIT2,8100);
        FingerprintEngine.Snapshot back=e.snapshot(8100);
        assertTrue("Quay lại vùng 3 kit phải định vị lại ngay",back.available && !back.outOfRange);
        assertEquals(1,back.nearest());
        assertTrue(back.range(1)<.03);
    }
    @Test public void estimatePathLossAtKit2MatchesRealMeasurement() {
        double n=FingerprintEngine.estimatePathLossAtKit2(-64.5,-55.0,false);
        assertEquals(1.99,n,.02);
    }
    @Test public void standingNextToKit2InRoomModeIsNotBlockedByFarMultipathResidual() {
        FingerprintEngine e=new FingerprintEngine();e.configure(true,new double[]{-55,-55,-55},2.0);
        samples(e,NEAR_KIT1,1000);
        FingerprintEngine.Snapshot start=e.snapshot(1000);
        assertEquals(0,start.nearest());
        FingerprintEngine.Snapshot cur=start;
        for (int i=1;i<=5;i++) {
            long now=1000+i*1000L;
            samples(e,new Double[]{-64.5,-34.,-65.},now);
            cur=e.snapshot(now);
        }
        assertEquals("Đi tới sát Kit 2 trong phòng 4x4 không bị chặn bởi sai số đa đường kit xa",1,cur.nearest());
        assertTrue("Phải hội tụ về sát Kit 2 trong 5 giây (actual="+cur.range(1)+")",cur.range(1)<.02);
    }
    @Test public void deskModeUsesPerKitCalibrationPower() {
        FingerprintEngine e=new FingerprintEngine();e.configure(false,new double[]{-50,-55,-55},2.0);
        samples(e,new Double[]{-50.,-55.,-55.},1000);
        FingerprintEngine.Snapshot s=e.snapshot(1000);
        assertEquals(1.0,s.distance[0],1e-9);
        assertEquals(1.0,s.distance[1],1e-9);
        assertEquals(1.0,s.distance[2],1e-9);
    }
    @Test public void sparseFreshAdvertisingSurvivesButOfflineBoardExpires() {
        FingerprintEngine e=new FingerprintEngine();
        for(int t=1000;t<=7000;t+=3000)
            for(int id=1;id<=3;id++) e.add(MobileContractTest.frame(id,100,0,1),-58,t);
        FingerprintEngine.Snapshot s=e.snapshot(7100);
        assertTrue(s.available);assertEquals(10000,s.windowMs);
        assertFalse(e.current(12001).available);
        samples(e,PHOTO_B,13000);assertTrue(e.snapshot(13000).available);
    }
    @Test public void oneBadWindowDoesNotTeleportAcrossDesk() {
        FingerprintEngine e=new FingerprintEngine();samples(e,NEAR_KIT1,1000);
        FingerprintEngine.Snapshot first=e.snapshot(1000);
        samples(e,NEAR_KIT2,2000);
        FingerprintEngine.Snapshot spike=e.snapshot(2000);
        assertTrue("Một cửa sổ nhiễu đơn lẻ không được nhảy quá 25 cm",
            Math.hypot(spike.x-first.x,spike.y-first.y)<=.251);
    }
    @Test public void roomGeometryAndJson() throws Exception {
        double[] p=FingerprintEngine.locateRoom(new Double[]{Math.sqrt(10),Math.sqrt(18),Math.sqrt(2)});
        assertEquals(1,p[0],.01);assertEquals(3,p[1],.01);
        FingerprintEngine e=new FingerprintEngine();e.configure(true,new double[]{-55,-55,-55},2.0);
        samples(e,new Double[]{-65.,-68.,-58.},1000);
        FingerprintEngine.Snapshot s=e.snapshot(1000);
        assertTrue(s.available);
        assertEquals(2,s.nearest());assertTrue(s.y>2);
        assertEquals("room_4x4_v1",MobileEvent.create(s,"test","r1",1000).getJSONObject("frame").getString("model_id"));
    }
    private static void samples(FingerprintEngine e,Double[] rssi,long end) {
        for (int id=1;id<=3;id++) for (int j=2;j>=0;j--)
            e.add(MobileContractTest.frame(id,id==3?2400:100,0,1),(int)Math.round(rssi[id-1]),end-j);
    }
    private static Double[] reference(int index) {
        double[] r=FingerprintEngine.REFERENCES[index];return new Double[]{r[2],r[3],r[4]};
    }
    private static double separation(double[] a,double[] b) { return Math.hypot(a[0]-b[0],a[1]-b[1]); }
    @Test public void reportedStationaryRadioVectorsNoLongerCauseSixtySixCentimetreJump() {
        double[] a=FingerprintEngine.locate(new Double[]{-59.,-64.,-66.}),b=FingerprintEngine.locate(new Double[]{-56.,-63.,-63.});
        assertTrue("The two reported radio vectors should differ by less than 20 cm",separation(a,b)<.20);
    }
    @Test public void smallNoiseNearAReferenceDoesNotPullPositionTowardsRoomCentre() {
        for (int i=0;i<4;i++) for (int j=0;j<3;j++) for (int sign:new int[]{-1,1}) {
            Double[] radio=reference(i);radio[j]+=sign;
            double[] p=FingerprintEngine.locate(radio),ref=FingerprintEngine.REFERENCES[i];
            assertTrue("A 1 dB perturbation near a measured point should stay local",Math.hypot(p[0]-ref[0],p[1]-ref[1])<.03);
        }
    }
    @Test public void crossingThirdAndFourthNeighbourBoundaryIsContinuous() {
        Double[] pa={-59.,-64.,-66.},pb={-56.,-63.,-63.};
        double[] before=FingerprintEngine.locate(pa);
        for (int i=1;i<=100;i++) {
            Double[] radio=new Double[3];
            for (int j=0;j<3;j++) radio[j]=pa[j]+i/100.0*(pb[j]-pa[j]);
            double[] next=FingerprintEngine.locate(radio);
            assertTrue("An adjacent 0.01 step must not switch the point by decimetres",separation(before,next)<.003);
            before=next;
        }
    }
    @Test public void updatesOnlyOncePerSecondDespiteRepeatedUiAndUploadReads() {
        FingerprintEngine e=new FingerprintEngine();samples(e,PHOTO_A,1000);
        FingerprintEngine.Snapshot first=e.snapshot(1000);
        samples(e,PHOTO_B,1999);
        assertEquals(first.x,e.snapshot(1999).x,0);
        FingerprintEngine.Snapshot next=e.snapshot(2000);
        assertNotEquals(first.x,next.x,0);
        for (int i=0;i<20;i++) assertEquals(next.x,e.snapshot(2000).x,0);
        assertEquals(next.x,e.snapshot(2001).x,0);
        assertTrue(Math.hypot(next.x-first.x,next.y-first.y)<.25);
    }
    @Test public void uiPollingFrequencyDoesNotMultiplyFilterStrength() {
        FingerprintEngine often=new FingerprintEngine(),rarely=new FingerprintEngine();
        samples(often,PHOTO_A,1000);samples(rarely,PHOTO_A,1000);
        often.snapshot(1000);rarely.snapshot(1000);
        for (long now=1100;now<=2000;now+=100) {
            samples(often,PHOTO_B,now);samples(rarely,PHOTO_B,now);
            often.snapshot(now);
        }
        assertEquals(rarely.snapshot(2000).x,often.snapshot(2000).x,1e-12);
        assertEquals(rarely.snapshot(2000).y,often.snapshot(2000).y,1e-12);
    }
    @Test public void uiReadsCannotAdvancePositionAheadOfTheUpdateTick() {
        FingerprintEngine e=new FingerprintEngine();samples(e,PHOTO_A,1000);
        assertFalse(e.current(1000).available);
        FingerprintEngine.Snapshot first=e.snapshot(1500);
        assertTrue(first.available);assertEquals(first.x,e.current(1500).x,0);
        samples(e,PHOTO_B,2499);
        assertEquals("A UI read cannot advance the due filter step",first.x,e.current(2500).x,0);
        FingerprintEngine.Snapshot upload=e.snapshot(2500);
        assertEquals(upload.x,e.current(2500).x,0);assertNotEquals(first.x,upload.x,0);
        assertFalse(e.current(8000).available);
    }
    @Test public void missingKitHidesPositionMarksOutOfRangeAndReacquisitionIsFresh() {
        FingerprintEngine e=new FingerprintEngine();samples(e,NEAR_KIT1,1000);
        assertTrue(e.snapshot(1000).available);
        for (int id=1;id<=2;id++) for (int j=0;j<3;j++)
            e.add(MobileContractTest.frame(id,100,0,1),-58,7000+j);
        FingerprintEngine.Snapshot lost=e.snapshot(7002);
        assertFalse("Smoothing cannot keep a missing kit alive",lost.available);
        assertTrue("Mất tín hiệu sau khi đã định vị phải báo ngoài phạm vi",lost.outOfRange);
        samples(e,NEAR_KIT2,7100);
        FingerprintEngine.Snapshot fresh=e.snapshot(7100);
        double[] raw=FingerprintEngine.locateByDistances(fresh.distance,false);
        assertTrue(fresh.available);assertFalse(fresh.outOfRange);
        assertEquals(raw[0],fresh.x,1e-12);assertEquals(raw[1],fresh.y,1e-12);
    }
    @Test public void resetAndLongUnobservedGapStartFromFreshEstimate() {
        FingerprintEngine e=new FingerprintEngine();samples(e,NEAR_KIT1,1000);e.snapshot(1000);
        e.reset();samples(e,NEAR_KIT2,2000);
        assertTrue(e.snapshot(2000).x>2.95);
        samples(e,NEAR_KIT1,20000);
        assertTrue(e.snapshot(20000).x<.05);
    }
    @Test public void sustainedMovementConvergesQuicklyAcrossDesk() {
        FingerprintEngine e=new FingerprintEngine();samples(e,NEAR_KIT1,1000);e.snapshot(1000);
        double previousError=Double.POSITIVE_INFINITY;
        for (int i=1;i<=5;i++) {
            long now=1000+i*1000L;samples(e,NEAR_KIT2,now);
            FingerprintEngine.Snapshot s=e.snapshot(now);
            double error=s.range(1);
            assertTrue(s.available);assertTrue(error<=previousError+1e-9);
            assertTrue(s.x>=0 && s.x<=3 && s.y>=0 && s.y<=1);
            previousError=error;
        }
        assertTrue("Di chuyển từ Kit 1 sang Kit 2 phải hội tụ sát 0 m (err="+previousError+")",previousError<.02);

        // Chuyển tiếp từ Kit 2 sang Kit 3 (góc trên trái) cũng hội tụ nhanh và chỉ đúng Kit 3.
        FingerprintEngine.Snapshot s3=null;
        for (int i=1;i<=5;i++) {
            long now=6000+i*1000L;samples(e,NEAR_KIT3,now);
            s3=e.snapshot(now);
        }
        assertEquals(2,s3.nearest());
        assertTrue("Di chuyển sang Kit 3 phải về sát 0.00 m (err="+s3.range(2)+")",s3.range(2)<.02);
    }
    @Test public void isolatedRssiOutlierCannotDisplaceMedianPosition() {
        FingerprintEngine e=new FingerprintEngine();samples(e,PHOTO_A,1000);
        double x=e.snapshot(1000).x;
        e.add(MobileContractTest.frame(1,100,0,1),-100,1001);
        FingerprintEngine.Snapshot s=e.snapshot(1001);
        assertEquals(-56,s.rssi[0],0);assertEquals(x,s.x,0);
    }
    @Test public void interBoardBaselinesAreComputedFromActiveMap() {
        double[] desk=FingerprintEngine.baselines(false);
        assertEquals(3,desk[0],1e-9);assertEquals(1,desk[1],1e-9);assertEquals(Math.sqrt(10),desk[2],1e-9);
        double[] room=FingerprintEngine.baselines(true);
        assertEquals(4,room[0],1e-9);assertEquals(4,room[1],1e-9);assertEquals(Math.sqrt(32),room[2],1e-9);
    }
    @Test public void trilaterationRecoversExactPointFromConsistentDistances() {
        double d=Math.hypot(1.5,.5);
        double[] p=FingerprintEngine.locateByDistances(new Double[]{d,d,d},false);
        assertEquals(1.5,p[0],1e-9);assertEquals(.5,p[1],1e-9);
        double[] pr=FingerprintEngine.locateByDistances(new Double[]{Math.sqrt(10),Math.sqrt(18),Math.sqrt(2)},true);
        assertEquals(1,pr[0],1e-6);assertEquals(3,pr[1],1e-6);
    }
    @Test public void roomTrilaterationIsContinuousUnderSmallRssiNoise() {
        FingerprintEngine e=new FingerprintEngine();e.configure(true,new double[]{-55,-55,-55},2.0);
        samples(e,new Double[]{-65.,-68.,-58.},1000);
        FingerprintEngine.Snapshot first=e.snapshot(1000);
        samples(e,new Double[]{-64.,-69.,-59.},2000);
        FingerprintEngine.Snapshot next=e.snapshot(2000);
        assertTrue("±1 dB quanh một điểm cố định không được làm chấm nhảy xa",
            Math.hypot(next.x-first.x,next.y-first.y)<.25);
    }
    @Test public void inconsistentFarRoomDistancesDoNotTeleport() {
        FingerprintEngine e=new FingerprintEngine();e.configure(true,new double[]{-55,-55,-55},2.0);
        samples(e,new Double[]{-65.,-68.,-58.},1000);
        FingerprintEngine.Snapshot s0=e.snapshot(1000);
        samples(e,new Double[]{-55.,-55.,-55.},3001);
        FingerprintEngine.Snapshot s1=e.snapshot(3001);
        assertTrue(s1.available);
        assertEquals("Ba khoảng cách 1 m không thể khớp phòng 4 m: giữ nguyên vị trí",s0.x,s1.x,0);
        assertEquals(s0.y,s1.y,0);
    }
    @Test public void measuredDistancesFallbackNearestWhenPositionMissingIncludingZero() {
        FingerprintEngine.Snapshot s=new FingerprintEngine.Snapshot();
        s.available=false;
        s.distance[0]=3.0;s.distance[1]=1.0;s.distance[2]=2.0;
        assertEquals(1,s.nearestByDistance());
        assertEquals(-1,s.nearest());
        s.distance[2]=0.0;
        assertEquals("Khoảng cách 0.00 m phải được chọn là gần nhất",2,s.nearestByDistance());
    }
    @Test public void noisyRssiWindowMovesLessThanCleanWindow() {
        FingerprintEngine clean=new FingerprintEngine();
        samples(clean,PHOTO_A,1000);
        FingerprintEngine.Snapshot c0=clean.snapshot(1000);
        samples(clean,PHOTO_B,2000);
        double cleanStep=Math.hypot(clean.snapshot(2000).x-c0.x,clean.snapshot(2000).y-c0.y);

        FingerprintEngine noisy=new FingerprintEngine();
        samples(noisy,PHOTO_A,1000);
        FingerprintEngine.Snapshot n0=noisy.snapshot(1000);
        int[] wide={-90,-88,-80,-72,-53,-53,-40,-32,-30,-28};
        for (int j=0;j<wide.length;j++) noisy.add(MobileContractTest.frame(1,100,0,1),wide[j],1992+j);
        for (int id=2;id<=3;id++) for (int j=0;j<3;j++)
            noisy.add(MobileContractTest.frame(id,100,0,1),PHOTO_B[id-1].intValue(),1999+j);
        FingerprintEngine.Snapshot n1=noisy.snapshot(2001);
        double noisyStep=Math.hypot(n1.x-n0.x,n1.y-n0.y);
        assertTrue("Cửa sổ nhiễu phải dịch ít hơn hẳn cửa sổ sạch (clean="+cleanStep+", noisy="+noisyStep+")",
            noisyStep<cleanStep*0.5);
    }
    @Test public void farRssiDistanceIsCappedToMapScale() {
        FingerprintEngine e=new FingerprintEngine();e.configure(true,new double[]{-55,-55,-55},2.0);
        samples(e,new Double[]{-65.,-68.,-90.},1000);
        FingerprintEngine.Snapshot s=e.snapshot(1000);
        assertEquals("Khoảng cách RSSI xa phải bị chặn ở 1.25×đường chéo bản đồ",
            1.25*Math.sqrt(32),s.distance[2],1e-9);
    }
    private static void noisySamples(FingerprintEngine e,Double[] medians,long end) {
        for (int id=1;id<=3;id++) {
            int m=medians[id-1].intValue();
            int[] vals={m-30,m-30,m-1,m+1,m+30,m+30};
            for (int j=0;j<vals.length;j++) e.add(MobileContractTest.frame(id,100,0,1),vals[j],end-5+j);
        }
    }
    @Test public void noisySameDirectionDriftIsNeverBoosted() {
        FingerprintEngine e=new FingerprintEngine();e.configure(true,new double[]{-55,-55,-55},2.0);
        samples(e,new Double[]{-65.,-68.,-58.},1000);
        FingerprintEngine.Snapshot prev=e.snapshot(1000);
        Double[][] wins={{-67.,-68.,-58.},{-69.,-68.,-58.},{-71.,-68.,-58.}};
        for (int k=0;k<wins.length;k++) {
            long end=2000+k*1000L;
            noisySamples(e,wins[k],end);
            FingerprintEngine.Snapshot s=e.snapshot(end+1);
            double step=Math.hypot(s.x-prev.x,s.y-prev.y);
            assertTrue("Drift cùng chiều trong cửa sổ ồn không được boost (step="+step+", k="+k+")",step<=.21);
            prev=s;
        }
    }
}
