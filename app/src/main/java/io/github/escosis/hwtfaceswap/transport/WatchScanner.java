package io.github.escosis.hwtfaceswap.transport;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import java.util.*;

/** 用户主动触发的有界经典蓝牙与 BLE 扫描，同时列出已配对设备；不修改配对关系。 */
public final class WatchScanner {
    /** likelyWatch 仅为名称判断，决定默认分组。 */
    public static final class Item {public final String address,name;public final boolean bonded,bleOnly,likelyWatch;public final Integer rssi;
        Item(String a,String n,boolean b,boolean le,Integer r,boolean watch){address=a;name=n;bonded=b;bleOnly=le;rssi=r;likelyWatch=watch;}}
    public interface Listener {void onItems(List<Item> items);void onStopped(String reason);}
    private final Context context;private final BluetoothAdapter adapter;private final Handler main=new Handler(Looper.getMainLooper());private final LinkedHashMap<String,Item> items=new LinkedHashMap<>();
    /** 单次扫描保留的设备上限。 */
    static final int MAX_ITEMS=200;
    private Listener listener;private boolean active,registered;private long serial;
    public WatchScanner(Context c){context=c.getApplicationContext();BluetoothManager m=(BluetoothManager)context.getSystemService(Context.BLUETOOTH_SERVICE);adapter=m==null?null:m.getAdapter();}
    public static String[] permissions(){return Build.VERSION.SDK_INT>=31?new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION};}
    public boolean hasPermissions(){for(String p:permissions())if(context.checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED)return false;return true;}
    public BluetoothAdapter adapter(){return adapter;}
    @SuppressLint("MissingPermission") public void start(Listener callback){stop();listener=callback;if(!hasPermissions()){callback.onStopped("BLUETOOTH_PERMISSION_REQUIRED");return;}if(adapter==null||!adapter.isEnabled()){callback.onStopped("BLUETOOTH_DISABLED");return;}active=true;long token=++serial;items.clear();
        try{for(BluetoothDevice d:adapter.getBondedDevices())add(d,null,null);IntentFilter f=new IntentFilter();f.addAction(BluetoothDevice.ACTION_FOUND);f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,f,Context.RECEIVER_EXPORTED);else context.registerReceiver(receiver,f);registered=true;adapter.startDiscovery();BluetoothLeScanner le=adapter.getBluetoothLeScanner();if(le!=null)le.startScan(Collections.emptyList(),new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan);main.postDelayed(()->{if(active&&serial==token){stop();callback.onStopped("扫描完成");}},12000L);}catch(SecurityException e){stop();callback.onStopped("BLUETOOTH_PERMISSION_REQUIRED");}catch(RuntimeException e){stop();callback.onStopped("SCAN_FAILED");}}

    /** 名称是否像手表；只用于分组，不丢弃设备。 */
    static boolean looksLikeWatch(String name){
        if(name==null)return false;
        String low=name.toLowerCase(Locale.ROOT);
        return low.contains("huawei")||low.contains("honor")||low.contains("watch")||
                low.contains("band")||low.contains("gt")||low.contains("fit")||low.contains("movement")||
                low.contains("ultimate")||low.contains("华为")||low.contains("荣耀");
    }
    static String displayName(String cachedName,String discoveredName){
        String name=cachedName==null||cachedName.trim().isEmpty()?discoveredName:cachedName;
        return name==null?null:name.trim();
    }
    @SuppressLint("MissingPermission") private void add(BluetoothDevice d,String discoveredName,Integer rssi){
        if(!active||d==null)return;
        try{
            String discovered=displayName(d.getName(),discoveredName);
            String name=discovered==null?"未命名设备":discovered;
            // 配对状态与名称判断相互独立。
            String address=d.getAddress();
            if(items.size()>=MAX_ITEMS&&!items.containsKey(address))return;
            items.put(address,new Item(address,name.length()>80?name.substring(0,80):name,
                    d.getBondState()==BluetoothDevice.BOND_BONDED,d.getType()==BluetoothDevice.DEVICE_TYPE_LE,rssi,
                    looksLikeWatch(discovered)));
            if(listener!=null)listener.onItems(Collections.unmodifiableList(new ArrayList<>(items.values())));
        }catch(SecurityException ignored){}
    }
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){
            if(!active||!BluetoothDevice.ACTION_FOUND.equals(i.getAction()))return;
            BluetoothDevice d=Build.VERSION.SDK_INT>=33?i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice.class):i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            short r=i.getShortExtra(BluetoothDevice.EXTRA_RSSI,Short.MIN_VALUE);
            add(d,i.getStringExtra(BluetoothDevice.EXTRA_NAME),r==Short.MIN_VALUE?null:(int)r);
        }
    };
    private final ScanCallback scan=new ScanCallback(){
        public void onScanResult(int type,ScanResult result){main.post(()->{
            ScanRecord record=result.getScanRecord();
            add(result.getDevice(),record==null?null:record.getDeviceName(),result.getRssi());
        });}
        public void onScanFailed(int error){if(listener!=null)main.post(()->listener.onStopped("BLE_SCAN_ERROR_"+error));}
    };
    @SuppressLint("MissingPermission") public void stop(){active=false;serial++;if(registered){try{context.unregisterReceiver(receiver);}catch(IllegalArgumentException ignored){}registered=false;}if(adapter!=null)try{adapter.cancelDiscovery();BluetoothLeScanner le=adapter.getBluetoothLeScanner();if(le!=null)le.stopScan(scan);}catch(SecurityException ignored){}catch(RuntimeException ignored){}}
}
