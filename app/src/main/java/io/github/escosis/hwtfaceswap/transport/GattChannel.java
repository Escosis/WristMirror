package io.github.escosis.hwtfaceswap.transport;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** BLE 通道：连接、服务发现和通知订阅分别计时。 */
@SuppressLint("MissingPermission")
public final class GattChannel implements LinkChannel {
    private static final UUID SERVICE=UUID.fromString("0000fe86-0000-1000-8000-00805f9b34fb"),WRITE=UUID.fromString("0000fe01-0000-1000-8000-00805f9b34fb"),NOTIFY=UUID.fromString("0000fe02-0000-1000-8000-00805f9b34fb"),CCCD=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private final Context context;
    private final BluetoothDevice device;
    private final long epoch;
    private final Listener listener;
    private final HandlerThread thread=new HandlerThread("gt7-gatt");
    private final Handler work;
    private final AtomicBoolean closed=new AtomicBoolean();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic write;
    private boolean discovering,ready,busy,noResponse,background,bonded,servicesDone;
    private int discoveryRetry;
    private int payload=20,delay=5,queuedBytes;
    private long writeSerial,phaseSerial;
    private String phase="NEW";
    private final ArrayDeque<byte[]> queue=new ArrayDeque<>();

    public GattChannel(Context c,BluetoothDevice d,long epoch,Listener l){context=c.getApplicationContext();device=d;this.epoch=epoch;listener=l;thread.start();work=new Handler(thread.getLooper());}
    private void event(String name,String details){listener.onTransportEvent(epoch,"GATT_"+name,"phase="+phase+" "+details);}
    private void phase(String value,long timeout){
        phase=value;long serial=++phaseSerial;
        event("STAGE","timeout_ms="+timeout);
        if(timeout>0)work.postDelayed(()->{
            if(closed.get()||ready||phaseSerial!=serial)return;
            if(value.equals("CONNECT")&&!background&&bonded){
                event("FALLBACK","direct_timeout_to_background=true");
                connectOnce(true);return;
            }
            if(value.equals("SERVICES")&&discoveryRetry<2){
                discoveryRetry++;
                event("DISCOVERY_RETRY","attempt="+discoveryRetry);
                phase("SERVICES",10000);
                try{boolean ok=gatt.discoverServices();event("DISCOVERY_REQUEST","retry="+discoveryRetry+" accepted="+ok);}
                catch(RuntimeException e){event("EXCEPTION","exception="+e.getClass().getSimpleName());}
                return;
            }
            event("TIMEOUT","timeout_ms="+timeout);
            fail("GATT_TIMEOUT_"+value);
        },timeout);
    }
    public void connect(){work.post(()->{
        if(closed.get())return;
        try{bonded=device.getBondState()==BluetoothDevice.BOND_BONDED;}catch(SecurityException ignored){bonded=false;}
        connectOnce(false);
    });}
    private void connectOnce(boolean autoConnect){
        if(closed.get())return;
        BluetoothGatt previous=gatt;
        if(previous!=null){gatt=null;try{previous.disconnect();}catch(RuntimeException ignored){}try{previous.close();}catch(RuntimeException ignored){}}
        background=autoConnect;servicesDone=false;
        phase("CONNECT",autoConnect?90000:20000);
        try{
            gatt=device.connectGatt(context,autoConnect,callback,BluetoothDevice.TRANSPORT_LE);
            event("CONNECT_REQUEST","returned_gatt="+(gatt!=null)+" auto_connect="+autoConnect+" transport_le=true bonded="+bonded);
            if(gatt==null){if(!autoConnect&&bonded){connectOnce(true);return;}fail("GATT_CONNECT_UNAVAILABLE");}
        }catch(RuntimeException e){event("EXCEPTION","exception="+e.getClass().getSimpleName());if(!autoConnect&&bonded){connectOnce(true);return;}fail("GATT_CONNECT_FAILED");}
    }
    private void discover(){
        if(closed.get()||discovering||gatt==null)return;
        discovering=true;discoveryRetry=0;phase("SERVICES",3000);
        try{
            boolean ok=gatt.discoverServices();event("DISCOVERY_REQUEST","accepted="+ok);
            if(!ok)fail("GATT_DISCOVER_FAILED");
        }catch(RuntimeException e){event("EXCEPTION","exception="+e.getClass().getSimpleName());fail("GATT_DISCOVER_FAILED");}
    }
    private final BluetoothGattCallback callback=new BluetoothGattCallback(){
        public void onConnectionStateChange(BluetoothGatt current,int status,int state){work.post(()->{
            if(closed.get()||current!=gatt)return;
            event("CONNECTION_STATE","status="+status+" state="+state);
            if(status!=BluetoothGatt.GATT_SUCCESS||state==BluetoothProfile.STATE_DISCONNECTED){
                if(phase.equals("CONNECT")&&background){event("BACKGROUND_RETRY","status="+status+" state="+state);phase("CONNECT",90000);return;}
                fail("GATT_CONNECTION_CLOSED");return;}
            if(state!=BluetoothProfile.STATE_CONNECTED||!phase.equals("CONNECT"))return;
            phase("MTU",0);long serial=phaseSerial;
            try{
                boolean ok=current.requestMtu(247);event("MTU_REQUEST","requested=247 accepted="+ok);
                if(!ok)discover();
                else work.postDelayed(()->{
                    if(!closed.get()&&current==gatt&&phaseSerial==serial&&!discovering){event("MTU_FALLBACK","wait_ms=2500");discover();}
                },2500);
            }catch(RuntimeException e){event("EXCEPTION","exception="+e.getClass().getSimpleName());discover();}
        });}
        public void onMtuChanged(BluetoothGatt current,int mtu,int status){work.post(()->{
            if(closed.get()||current!=gatt)return;
            event("MTU_REPLY","status="+status+" mtu="+mtu);
            if(status==BluetoothGatt.GATT_SUCCESS&&mtu>=23)payload=Math.min(244,mtu-3);
            if(phase.equals("SERVICES")&&discovering&&!servicesDone){discovering=false;event("DISCOVERY_REISSUE","mtu_race_recovery=true");discover();return;}
            discover();
        });}
        public void onServicesDiscovered(BluetoothGatt current,int status){work.post(()->{
            if(closed.get()||current!=gatt||!phase.equals("SERVICES")||servicesDone)return;
            servicesDone=true;
            event("SERVICES_REPLY","status="+status);
            if(status!=BluetoothGatt.GATT_SUCCESS){fail("GATT_SERVICE_ERROR");return;}
            try{
                BluetoothGattService s=current.getService(SERVICE);
                event("SERVICE_CHECK","required_present="+(s!=null));
                if(s==null){fail("HUAWEI_BLE_SERVICE_MISSING");return;}
                write=s.getCharacteristic(WRITE);BluetoothGattCharacteristic notify=s.getCharacteristic(NOTIFY);
                event("CHARACTERISTIC_CHECK","write_present="+(write!=null)+" notify_present="+(notify!=null));
                if(write==null||notify==null){fail("HUAWEI_BLE_CHARACTERISTIC_MISSING");return;}
                int properties=write.getProperties();noResponse=(properties&BluetoothGattCharacteristic.PROPERTY_WRITE)==0;
                event("PROPERTIES","write="+properties+" notify="+notify.getProperties()+" no_response="+noResponse);
                if(noResponse&&(properties&BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)==0){fail("GATT_WRITE_PROPERTY_MISSING");return;}
                BluetoothGattDescriptor d=notify.getDescriptor(CCCD);
                boolean enabled=d!=null&&current.setCharacteristicNotification(notify,true);
                event("NOTIFY_REQUEST","descriptor_present="+(d!=null)+" accepted="+enabled);
                if(!enabled){fail("GATT_CCCD_MISSING");return;}
                phase("CCCD",10000);
                boolean useNotify=(notify.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)!=0;
                byte[] enable=useNotify?BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE:BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
                boolean ok;Integer result=null;
                if(Build.VERSION.SDK_INT>=33){result=current.writeDescriptor(d,enable);ok=result==BluetoothStatusCodes.SUCCESS;}
                else{d.setValue(enable);ok=current.writeDescriptor(d);}
                event("CCCD_REQUEST","mode="+(useNotify?"notify":"indicate")+" accepted="+ok+" status="+result);
                if(!ok)fail("GATT_CCCD_WRITE_FAILED");
            }catch(RuntimeException e){event("EXCEPTION","exception="+e.getClass().getSimpleName());fail("GATT_SERVICE_SETUP_FAILED");}
        });}
        public void onDescriptorWrite(BluetoothGatt current,BluetoothGattDescriptor d,int status){work.post(()->{
            if(closed.get()||current!=gatt||!phase.equals("CCCD")||!CCCD.equals(d.getUuid()))return;
            event("CCCD_REPLY","status="+status);
            if(status!=BluetoothGatt.GATT_SUCCESS){fail("GATT_CCCD_REJECTED");return;}
            ready=true;phase("READY",0);
            String name;try{name=device.getName();}catch(SecurityException e){name=null;}
            listener.onOpen(epoch,name==null?"华为设备":name);pump();
        });}
        public void onCharacteristicChanged(BluetoothGatt current,BluetoothGattCharacteristic characteristic,byte[] value){if(current==gatt&&!closed.get()&&NOTIFY.equals(characteristic.getUuid()))listener.onBytes(epoch,value.clone());}
        @SuppressWarnings("deprecation") public void onCharacteristicChanged(BluetoothGatt current,BluetoothGattCharacteristic characteristic){byte[] value=characteristic.getValue();if(value!=null)onCharacteristicChanged(current,characteristic,value);}
        public void onCharacteristicWrite(BluetoothGatt current,BluetoothGattCharacteristic c,int status){work.post(()->{if(closed.get()||current!=gatt||!WRITE.equals(c.getUuid()))return;if(status!=BluetoothGatt.GATT_SUCCESS){event("WRITE_REPLY","status="+status);fail("GATT_WRITE_REJECTED");return;}if(noResponse||!busy)return;completeWrite();});}
    };
    public void send(List<byte[]> frames,int peerMtu,int intervalMs)throws IOException{if(closed.get())throw new IOException("TRANSPORT_CLOSED");if(frames==null||frames.size()>256)throw new IOException("FRAME_QUEUE_LIMIT");List<byte[]> owned=new ArrayList<>();int bytes=0;for(byte[] b:frames){if(b==null||(bytes+=b.length)>2*1024*1024)throw new IOException("FRAME_QUEUE_LIMIT");owned.add(b.clone());}final int total=bytes;
        work.post(()->{if(closed.get())return;if(queuedBytes+total>4*1024*1024){fail("GATT_QUEUE_LIMIT");return;}int mtu=Math.min(payload,peerMtu>=16?peerMtu:payload);delay=Math.max(5,Math.min(intervalMs,1000));for(byte[] b:owned)for(int p=0;p<b.length;p+=mtu)queue.addLast(Arrays.copyOfRange(b,p,Math.min(b.length,p+mtu)));queuedBytes+=total;pump();});}
    private void pump(){if(closed.get()||!ready||busy||queue.isEmpty())return;byte[] b=queue.peekFirst();busy=true;long token=++writeSerial;int type=noResponse?BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE:BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;boolean ok;
        try{if(Build.VERSION.SDK_INT>=33)ok=gatt.writeCharacteristic(write,b,type)==BluetoothStatusCodes.SUCCESS;else{write.setWriteType(type);write.setValue(b);ok=gatt.writeCharacteristic(write);}}catch(RuntimeException e){ok=false;}if(!ok){fail("GATT_WRITE_START_FAILED");return;}
        if(noResponse)work.postDelayed(()->{if(!closed.get()&&busy&&writeSerial==token)completeWrite();},delay);else work.postDelayed(()->{if(!closed.get()&&busy&&writeSerial==token)fail("GATT_WRITE_TIMEOUT");},5000);
    }
    private void completeWrite(){byte[] b=queue.pollFirst();if(b!=null)queuedBytes-=b.length;busy=false;work.postDelayed(this::pump,delay);}
    private void fail(String code){if(closed.get())return;event("FAILED","code="+code);listener.onFailure(epoch,code);close();}
    public void close(){if(!closed.compareAndSet(false,true))return;work.post(()->{phaseSerial++;event("CLOSED","ready="+ready);queue.clear();queuedBytes=0;BluetoothGatt g=gatt;gatt=null;if(g!=null){try{g.disconnect();}catch(RuntimeException ignored){}g.close();}thread.quitSafely();});}
}
