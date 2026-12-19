package vn.iot26.indoor;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.DashPathEffect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class MainActivity extends Activity {
    private static final long UPLOAD_PERIOD_MS=2000;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final FingerprintEngine engine=new FingerprintEngine();
    private final TextView[] cards=new TextView[3];
    private final Button[] powerButtons=new Button[3];
    private Button pathLossButton;
    private TextView scanStatus,coordinates,cloudStatus,nearestLabel;
    private EditText gasUrl,uploadToken,scannerName;
    private LinearLayout settings;
    private MapView map;
    private SharedPreferences prefs;
    private CloudUploader uploader;
    private BluetoothLeScanner scanner;
    private boolean scanning,room;
    private final double[] power=new double[3];
    private double pathLoss=FingerprintEngine.DEFAULT_PATH_LOSS;
    private float[][] anchors;
    private long nextUpload,scanStarted;
    private boolean softwareFilter;
    private String message="Bật Bluetooth và bấm Bắt đầu quét";
    private int received;
    private final String session=UUID.randomUUID().toString();
    private int eventCounter;
    private int dp(float n) { return (int)(n*getResources().getDisplayMetrics().density+.5f); }
    private TextView label(String value,int size,LinearLayout parent) {
        TextView view=new TextView(this);view.setText(value);view.setTextSize(size);view.setTextColor(Color.rgb(230,237,247));
        view.setPadding(0,dp(6),0,dp(6));parent.addView(view);return view;
    }
    private EditText field(String hint,String value,LinearLayout parent,boolean secret) {
        EditText view=new EditText(this);view.setHint(hint);view.setText(value);view.setTextSize(14);view.setSingleLine(true);
        view.setInputType(secret?InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        parent.addView(view,new LinearLayout.LayoutParams(-1,-2));return view;
    }
    private Button button(String title,LinearLayout parent,View.OnClickListener action) {
        Button view=new Button(this);view.setText(title);view.setOnClickListener(action);parent.addView(view);return view;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences("mobile",MODE_PRIVATE);
        if(!prefs.contains("scanner_id")) prefs.edit().putString("scanner_id","phone_"+UUID.randomUUID().toString().replace("-","").substring(0,12)).apply();
        uploader=new CloudUploader(getApplicationContext());
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(16),dp(16),dp(16),dp(24));
        content.setBackgroundColor(Color.rgb(11,18,32));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(content);setContentView(scroll);
        if(Build.VERSION.SDK_INT>=30) scroll.setOnApplyWindowInsetsListener((v,insets)-> {
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;
        });
        label("IoT26 · Định vị BLE",25,content);
        room=prefs.getBoolean("room",true);
        anchors=room?FingerprintEngine.ROOM:FingerprintEngine.KIT;
        for(int i=0;i<3;i++) power[i]=prefs.getFloat("power"+i,(float)FingerprintEngine.DEFAULT_POWER_1M);
        pathLoss=prefs.getFloat("path_loss",(float)FingerprintEngine.DEFAULT_PATH_LOSS);
        engine.configure(room,power,pathLoss);
        label(room?"v1.4 · Phòng 4 × 4 m":"v1.4 · Bàn 3 × 1 m",14,content);
        button(room?"Chuyển sang bàn 3 × 1 m":"Chuyển sang phòng 4 × 4 m",content,v->{
            stopScan("Đổi bản đồ",true);
            prefs.edit().putBoolean("room",!room).apply();recreate();
        });
        scanStatus=label("",14,content);
        LinearLayout controls=new LinearLayout(this);content.addView(controls);
        button("Bắt đầu quét",controls,v->startScan());button("Dừng",controls,v->stopScan("Đã dừng quét",true));
        coordinates=label("Chưa xác định vị trí",20,content);coordinates.setTextColor(Color.rgb(56,189,248));
        nearestLabel=label("",17,content);
        nearestLabel.setTextColor(Color.rgb(255,200,85));
        map=new MapView();content.addView(map,new LinearLayout.LayoutParams(-1,dp(room?355:205)));
        label(String.format(Locale.US,"Khoảng cách giữa các kit (m) · 1–2 %.2f · 1–3 %.2f · 2–3 %.2f",
            FingerprintEngine.baselines(room)[0],FingerprintEngine.baselines(room)[1],FingerprintEngine.baselines(room)[2]),13,content);
        label(room?"Cập nhật vị trí mỗi 1 giây · Gửi GAS mỗi 2 giây · Gốc (0;0) ở dưới trái"
            :"Toàn mặt bàn 3 × 1 m · Cập nhật vị trí mỗi 1 giây · Gửi GAS mỗi 2 giây",12,content);
        for(int i=0;i<3;i++) {
            cards[i]=label("",16,content);cards[i].setPadding(dp(12),dp(10),dp(12),dp(10));
            GradientDrawable background=new GradientDrawable();background.setColor(Color.rgb(18,28,47));background.setCornerRadius(dp(10));background.setStroke(dp(1),Color.rgb(43,60,86));
            cards[i].setBackground(background);
            LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)cards[i].getLayoutParams();lp.bottomMargin=dp(10);cards[i].setLayoutParams(lp);
        }
        label("Hiệu chuẩn từng kit (tuỳ chọn) · Đứng cách anten 1 m, quét 5 giây rồi bấm kit tương ứng. Để sửa góc thứ 4 theo phòng thật, đứng sát Kit 2 rồi bấm Hiệu chuẩn mốc xa.",13,content);
        for(int i=0;i<3;i++) {
            final int id=i;
            powerButtons[i]=button(getString(R.string.power_label,i+1,power[i]),content,v->{
                FingerprintEngine.Snapshot s=engine.current(SystemClock.elapsedRealtime());
                if(!scanning || s.counts[id]<3) {message="Cần ít nhất 3 mẫu của kit này";render();return;}
                power[id]=s.rssi[id];
                prefs.edit().putFloat("power"+id,(float)power[id]).apply();
                ((Button)v).setText(getString(R.string.power_label,id+1,power[id]));
                engine.configure(room,power,pathLoss);
                message="Đã lưu mốc 1 m cho Kit "+(id+1);render();
            });
        }
        pathLossButton=button(getString(R.string.path_loss_label,pathLoss),content,v->{
            FingerprintEngine.Snapshot s=engine.current(SystemClock.elapsedRealtime());
            if(!scanning || s.counts[0]<3) {message="Đứng sát Kit 2 và chờ ít nhất 3 mẫu của Kit 1";render();return;}
            pathLoss=FingerprintEngine.estimatePathLossAtKit2(s.rssi[0],power[0],room);
            prefs.edit().putFloat("path_loss",(float)pathLoss).apply();
            pathLossButton.setText(getString(R.string.path_loss_label,pathLoss));
            engine.configure(room,power,pathLoss);
            message=String.format(Locale.US,"Đã lưu hệ số suy hao n = %.2f",pathLoss);render();
        });
        button("Đặt lại mặc định (−55 dBm, n = 2.0)",content,v->{
            for(int i=0;i<3;i++) {
                power[i]=FingerprintEngine.DEFAULT_POWER_1M;
                powerButtons[i].setText(getString(R.string.power_label,i+1,power[i]));
            }
            pathLoss=FingerprintEngine.DEFAULT_PATH_LOSS;
            pathLossButton.setText(getString(R.string.path_loss_label,pathLoss));
            prefs.edit().remove("power0").remove("power1").remove("power2").remove("path_loss").apply();
            engine.configure(room,power,pathLoss);
            message="Đã đặt lại hiệu chuẩn mặc định";render();
        });
        cloudStatus=label("",13,content);
        button("Cấu hình gửi GAS",content,v->settings.setVisibility(settings.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        settings=new LinearLayout(this);settings.setOrientation(LinearLayout.VERTICAL);content.addView(settings);
        label("URL Web App GAS (kết thúc /exec)",13,settings);
        gasUrl=field("https://script.google.com/macros/s/.../exec",prefs.getString("gas_url",""),settings,false);
        label("Mã gửi MOBILE_UPLOAD_TOKEN (không phải khóa Supabase)",13,settings);
        uploadToken=field("Mã gửi từ Script Properties",prefs.getString("upload_token",""),settings,true);
        label("Mã điện thoại / bộ quét",13,settings);
        scannerName=field("phone_01",prefs.getString("scanner_id",""),settings,false);
        button("Lưu & gửi dữ liệu đang chờ",settings,v-> {
            try {
                String url=GasEndpoint.normalize(gasUrl.getText().toString());String token=uploadToken.getText().toString().trim();
                String id=scannerName.getText().toString().trim();
                if(token.length()<24) throw new IllegalArgumentException("Mã gửi cần ít nhất 24 ký tự");
                if(!id.matches("[A-Za-z0-9_.:-]{1,80}")) throw new IllegalArgumentException("Mã điện thoại: chữ, số, _ . : -; tối đa 80 ký tự");
                if(scanning) stopScan("Đã lưu cấu hình; bấm quét lại",true);
                prefs.edit().putString("gas_url",url).putString("upload_token",token).putString("scanner_id",id).apply();
                gasUrl.setText(url);message="Đã lưu cấu hình gửi GAS";uploader.sendNow();settings.setVisibility(View.GONE);render();
            } catch(Exception e) { message=e.getMessage();render(); }
        });
        settings.setVisibility(prefs.getString("gas_url","").isEmpty()?View.VISIBLE:View.GONE);
        label("Giữ ứng dụng mở khi quét. Vị trí cập nhật mỗi 1 giây, gửi GAS khoảng 2 giây/lần; mất mạng sẽ lưu để gửi bù.\n"
            +"Độ ẩm là mức tương đối với raw khô=3102, ướt=2250. Đưa điện thoại sát kit sẽ tiến về 0.00 m.",12,content);
        handler.post(tick);render();
    }
    private String[] permissions() {
        ArrayList<String> list=new ArrayList<>();list.add(Manifest.permission.ACCESS_COARSE_LOCATION);list.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if(Build.VERSION.SDK_INT>=31) { list.add(Manifest.permission.BLUETOOTH_SCAN);list.add(Manifest.permission.BLUETOOTH_CONNECT); }
        return list.toArray(new String[0]);
    }
    private void startScan() {
        if(scanning) return;
        for(String p:permissions()) if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED) { requestPermissions(permissions(),100);return; }
        try {
            BluetoothManager manager=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
            if(adapter==null || !adapter.isEnabled()) { message="Hãy bật Bluetooth rồi quét lại";render();return; }
            scanner=adapter.getBluetoothLeScanner();if(scanner==null) throw new IllegalStateException("Không lấy được BLE scanner");
            engine.reset();received=0;scanning=true;scanStarted=SystemClock.elapsedRealtime();softwareFilter=false;nextUpload=scanStarted+UPLOAD_PERIOD_MS;
            ScanFilter filter=new ScanFilter.Builder().setManufacturerData(0x02ff,new byte[]{3},new byte[]{(byte)255}).build();
            scanner.startScan(Collections.singletonList(filter),new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setReportDelay(0).build(),callback);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            message="Đang quét I26_01 / I26_02 / I26_03";
        } catch(RuntimeException e) { stopScan("Không quét được: "+e.getClass().getSimpleName(),false); }
        render();
    }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] grants) {
        super.onRequestPermissionsResult(code,names,grants);
        if(code!=100) return;
        for(String p:permissions()) if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED) { message="Cần cho phép Thiết bị ở gần và Vị trí chính xác để định vị BLE";render();return; }
        startScan();
    }
    private final ScanCallback callback=new ScanCallback() {
        @Override public void onScanResult(int type,ScanResult result) { runOnUiThread(()->receive(result)); }
        @Override public void onBatchScanResults(List<ScanResult> results) { runOnUiThread(()-> { for(ScanResult r:results) receive(r); }); }
        @Override public void onScanFailed(int code) { runOnUiThread(()->stopScan("BLE scan lỗi "+code,true)); }
    };
    private void receive(ScanResult result) {
        if(!scanning) return;
        ScanRecord record=result.getScanRecord();if(record==null) return;
        BeaconFrame frame=BeaconFrame.parse(record.getManufacturerSpecificData(0x02ff));if(frame==null || frame.version!=3) return;
        // Identify by validated manufacturer payload even if the local name is absent after restart.
        long now=SystemClock.elapsedRealtime(),observed=result.getTimestampNanos()/1000000;
        if(observed<scanStarted || observed>now || now-observed>5000) return;
        engine.add(frame,result.getRssi(),observed);received++;
    }
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            long now=SystemClock.elapsedRealtime();
            if(scanning) {
                FingerprintEngine.Snapshot s=engine.snapshot(now);
                if(now>=nextUpload) {
                    queue(s);nextUpload=now+UPLOAD_PERIOD_MS;
                    if(!softwareFilter && now-scanStarted>=15000) {
                        for(long age:s.sensorAgeMs) if(age>=15000) {
                            // Retry once without controller filtering. receive() still requires
                            // company 0x02FF and a valid v3 frame. Keep the other kits' history.
                            softwareFilter=true;
                            try {
                                scanner.stopScan(callback);
                                scanner.startScan(Collections.emptyList(),new ScanSettings.Builder()
                                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback);
                                message="Quét lại BLE · kiểm tra nguồn kit nếu vẫn thiếu";
                            } catch(SecurityException revoked) {stopScan("Cần cấp lại quyền Bluetooth",true);}
                            catch(RuntimeException failure) {stopScan("Bật Bluetooth và quét lại",true);}
                            break;
                        }
                    } else if(softwareFilter && s.available) message="Đã nhận đủ ba kit";
                }
            }
            render();handler.postDelayed(this,1000);
        }
    };
    private void queue(FingerprintEngine.Snapshot snapshot) {
        try {
            uploader.enqueue(MobileEvent.create(snapshot,prefs.getString("scanner_id","phone_01"),session+":"+(++eventCounter),System.currentTimeMillis()));
            uploader.sendNow();
        } catch(Exception e) { message="Không tạo được gói gửi GAS"; }
    }
    private void stopScan(String reason,boolean notifyCloud) {
        boolean wasScanning=scanning;scanning=false;
        if(scanner!=null) {
            try {
                if(Build.VERSION.SDK_INT<31 || checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)==PackageManager.PERMISSION_GRANTED) scanner.stopScan(callback);
            } catch(SecurityException ignored) { /* Permission can be revoked while scanning. */ }
              catch(RuntimeException ignored) { /* Adapter may have been disabled. */ }
            scanner=null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        engine.reset();message=reason;
        if(wasScanning && notifyCloud) { FingerprintEngine.Snapshot s=engine.snapshot(SystemClock.elapsedRealtime());s.reason=reason;queue(s); }
        render();
    }
    private void render() {
        if(scanStatus==null) return;
        FingerprintEngine.Snapshot s=engine.current(SystemClock.elapsedRealtime());
        scanStatus.setText(getString(R.string.scan_status,message,received));
        if (s.outOfRange) {
            coordinates.setTextColor(Color.rgb(251,113,133));
            coordinates.setText("NGOÀI PHẠM VI 3 KIT");
            nearestLabel.setTextColor(Color.rgb(251,191,36));
            nearestLabel.setText(s.reason!=null?s.reason:"Đưa điện thoại trở lại vùng 3 kit");
        } else if (s.available) {
            coordinates.setTextColor(Color.rgb(56,189,248));
            coordinates.setText(String.format(Locale.US,"(%.2f; %.2f) m · %s",s.x,s.y,s.zone()));
            if (s.nearKit>=0) {
                nearestLabel.setTextColor(Color.rgb(255,200,85));
                nearestLabel.setText(String.format(Locale.US,"Gần nhất → Kit %d · cách điện thoại ≈ %.2f m",s.nearKit+1,s.range(s.nearKit)));
            } else {
                nearestLabel.setTextColor(Color.rgb(163,180,207));
                nearestLabel.setText(String.format(Locale.US,"Trong phạm vi 3 kit · ở giữa bản đồ (mũi tên hiện khi ≤ %.2f m)",
                        room?FingerprintEngine.ROOM_ARROW_ON_M:FingerprintEngine.DESK_ARROW_ON_M));
            }
        } else {
            coordinates.setTextColor(Color.rgb(56,189,248));
            coordinates.setText(s.reason);
            int rssiNear=s.nearestByDistance();
            nearestLabel.setTextColor(Color.rgb(255,200,85));
            nearestLabel.setText(rssiNear<0?"":String.format(Locale.US,"Chưa đủ 3 kit → gần nhất theo RSSI: Kit %d · ≈ %.2f m",rssiNear+1,s.distance[rssiNear]));
        }
        String[] names={"I26_01 · BH1750","I26_02 · MAX31855K","I26_03 · LM393"};
        for(int i=0;i<3;i++) {
            BeaconFrame f=s.frames[i];String value="Chờ / mất tín hiệu";
            if(f!=null) {
                if((f.flags&1)==0) value="Cảm biến lỗi / tắt";
                else if(i==0) value=f.value+" lx";
                else if(i==1) value=String.format(Locale.US,"%.2f °C · CJ %.2f °C",f.value/100.0,((short)f.auxiliary)/100.0);
                else value=String.format(Locale.US,"%.1f %% tương đối\nADC %d/4095 · %d mV · DO %d",FingerprintEngine.soilPercent(f.value),f.value,f.auxiliary,(f.flags>>1)&1);
            }
            String radio=s.rssi[i]==null?"Không có RSSI · kiểm tra nguồn và BLE:OK":String.format(Locale.US,"RSSI %.1f dBm · %d mẫu/%d s · d RSSI≈%.2f m",s.rssi[i],s.counts[i],s.windowMs/1000,s.distance[i]);
            cards[i].setText(getString(R.string.sensor_card,names[i],value,radio));
        }
        cloudStatus.setText(getString(R.string.cloud_status,uploader.status,uploader.pending(),prefs.getString("scanner_id","")));
        map.snapshot=s;map.invalidate();
    }
    @Override protected void onPause() { super.onPause();stopScan("Tạm dừng khi rời app; bấm Bắt đầu quét để tiếp tục",true); }
    @Override protected void onDestroy() { handler.removeCallbacks(tick);uploader.close();super.onDestroy(); }
    private final class MapView extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DashPathEffect dashes=new DashPathEffect(new float[]{dp(4),dp(4)},0);
        private final float[][] points=anchors;
        private FingerprintEngine.Snapshot snapshot;
        MapView() { super(MainActivity.this);setContentDescription(room?"Bản đồ phòng 4 × 4 m": "Bản đồ bàn 3 x 1 mét, vị trí điện thoại và ba kit"); }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);float w=room?4:3,h=room?4:1;
            float top=dp(35),scale=Math.min((getWidth()-2f*dp(25))/w,(getHeight()-dp(70))/h);
            float pad=(getWidth()-w*scale)/2;
            if(scale<=0) return;float bottom=top+h*scale;
            boolean outRange=snapshot!=null && snapshot.outOfRange;
            p.setColor(Color.rgb(18,28,47));p.setStyle(Paint.Style.FILL);c.drawRect(pad,top,pad+w*scale,bottom,p);
            p.setColor(outRange?Color.rgb(251,113,133):Color.rgb(110,135,160));p.setStrokeWidth(dp(outRange?2:1));p.setStyle(Paint.Style.STROKE);c.drawRect(pad,top,pad+w*scale,bottom,p);
            p.setPathEffect(dashes);p.setColor(Color.rgb(110,135,160));p.setStrokeWidth(dp(1));c.drawLine(pad+w*.5f*scale,top,pad+w*.5f*scale,bottom,p);p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);p.setTextSize(dp(11));
            for(int i=0;i<3;i++) {
                p.setColor(snapshot!=null && snapshot.frames[i]!=null?Color.rgb(52,211,153):Color.GRAY);
                float x=pad+points[i][0]*scale,y=bottom-points[i][1]*scale;c.drawCircle(x,y,dp(5),p);
                p.setTextAlign(i==1?Paint.Align.RIGHT:Paint.Align.LEFT);c.drawText("Kit "+(i+1),x,y+(i==2?-dp(10):dp(20)),p);
            }
            p.setTextAlign(Paint.Align.LEFT);
            if(outRange) {
                p.setColor(Color.rgb(251,113,133));p.setTextSize(dp(15));p.setTextAlign(Paint.Align.CENTER);
                c.drawText("NGOÀI PHẠM VI 3 KIT",pad+w*.5f*scale,top+h*.5f*scale+dp(5),p);
                p.setTextAlign(Paint.Align.LEFT);
            } else if(snapshot!=null && snapshot.available) {
                float x=pad+(float)snapshot.x*scale,y=bottom-(float)snapshot.y*scale;
                int id=snapshot.nearKit;
                if(id>=0) {
                    float dx=pad+points[id][0]*scale-x,dy=bottom-points[id][1]*scale-y;
                    float end=(float)Math.hypot(dx,dy)-dp(7);
                    if(end>dp(12)) {
                        c.save();
                        c.translate(x,y);
                        c.rotate((float)Math.toDegrees(Math.atan2(dy,dx)));
                        p.setStrokeWidth(dp(2));p.setColor(Color.rgb(255,200,85));
                        c.drawLine(0,0,end,0,p);
                        c.drawLine(end,0,end-dp(7),dp(4),p);
                        c.drawLine(end,0,end-dp(7),-dp(4),p);
                        c.restore();
                        float mx=x+dx*.55f,my=y+dy*.55f;
                        p.setColor(Color.rgb(255,224,148));p.setTextSize(dp(12));
                        p.setTextAlign(Paint.Align.CENTER);
                        c.drawText(String.format(Locale.US,"≈ %.2f m",snapshot.range(id)),mx,my-dp(8),p);
                        p.setTextAlign(Paint.Align.LEFT);
                    } else {
                        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(2));p.setColor(Color.rgb(255,200,85));
                        c.drawCircle(x,y,dp(11),p);
                        p.setStyle(Paint.Style.FILL);
                    }
                }
                p.setColor(Color.rgb(56,189,248));c.drawCircle(x,y,dp(7),p);
            }
        }
    }
}
