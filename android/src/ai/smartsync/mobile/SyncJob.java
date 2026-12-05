package ai.smartsync.mobile;
import android.app.job.*;
import android.content.*;
public final class SyncJob extends JobService {
 static void schedule(Context c){JobInfo job=new JobInfo.Builder(100,new ComponentName(c,SyncJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15*60*1000).setPersisted(true).build();c.getSystemService(JobScheduler.class).schedule(job);}
 public boolean onStartJob(JobParameters p){Engine.IO.submit(()->{try{Engine.syncAll(this);}catch(Exception e){Engine.status=e.getMessage();}jobFinished(p,false);});return true;}
 public boolean onStopJob(JobParameters p){return true;}
}
