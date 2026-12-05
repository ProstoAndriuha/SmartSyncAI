package ai.smartsync.mobile;

import android.app.*;
import android.content.*;
import android.os.*;
import java.util.concurrent.*;

public final class SyncService extends Service {
 ScheduledExecutorService timer;
 static final String CHANNEL="sync";
 static void channel(Context c){c.getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,"Sincronizare",NotificationManager.IMPORTANCE_LOW));}
 static Notification notification(Context c,String text){channel(c);PendingIntent open=PendingIntent.getActivity(c,0,new Intent(c,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
  return new Notification.Builder(c,CHANNEL).setSmallIcon(ai.smartsync.mobile.R.drawable.icon).setContentTitle("SmartSync AI").setContentText(text).setContentIntent(open).setOngoing(true).build();}
 public void onCreate(){super.onCreate();startForeground(12,notification(this,"Sincronizare activă"));timer=Executors.newSingleThreadScheduledExecutor();timer.scheduleWithFixedDelay(()->{
  try{Engine.syncAll(this);}catch(Exception e){Engine.status=e.getMessage();}
  getSystemService(NotificationManager.class).notify(12,notification(this,Engine.status));
  sendBroadcast(new Intent("ai.smartsync.mobile.STATUS").setPackage(getPackageName()));
 },0,2,TimeUnit.SECONDS);SyncJob.schedule(this);}
 public int onStartCommand(Intent i,int flags,int id){return START_NOT_STICKY;}
 public void onTimeout(int startId,int fgsType){stopSelf();}
 public void onDestroy(){if(timer!=null)timer.shutdownNow();super.onDestroy();}
 public IBinder onBind(Intent i){return null;}
}
