package io.github.sixzleo.tabfold.projection;

import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import rikka.shizuku.Shizuku;
import android.os.SystemClock;
import java.util.concurrent.*;

/** Lifecycle belongs to the accessibility service, never to its settings Activity. */
final class MobileHelper {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static Context context;
    private static volatile IHelperHost host;
    private static volatile boolean active,prepared,wirelessHost,rootMode;
    private static boolean initialized,binding;
    private static long bindingAt;
    static volatile String message="请先连接手机端助手";
    private static Shizuku.UserServiceArgs arguments;
    private static final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){binding=false;if(prefersWireless())return;host=IHelperHost.Stub.asInterface(binder);wirelessHost=false;message="手机端助手已连接";schedule();}
        public void onServiceDisconnected(ComponentName name){binding=false;if(!wirelessHost){host=null;message="助手连接中断，等待恢复";}}
    };
    static void init(Context c){
        if(initialized)return;initialized=true;context=c.getApplicationContext();
        arguments=new Shizuku.UserServiceArgs(new ComponentName(context,MobileHelperHost.class)).daemon(true).processNameSuffix("glass_helpers").tag("glass_helpers").version(30);
        Shizuku.addBinderReceivedListenerSticky(()->{if(!prefersWireless()){message="Shizuku 已启动";schedule();}});
        Shizuku.addBinderDeadListener(()->{if(!wirelessHost&&!prefersWireless()){host=null;binding=false;message="Shizuku 已停止，请在手机上重新启动";}});
        Shizuku.addRequestPermissionResultListener((code,result)->{if(code==312){message=result==PackageManager.PERMISSION_GRANTED?"已授权，正在连接":"未授予 Shizuku 权限";schedule();}});
        probeRoot();
    }
    static void start(Context c){init(c);prepared=true;active=true;schedule();}
    static boolean ready(){IHelperHost h=host;boolean ok=h!=null&&h.asBinder().isBinderAlive();if(ok)hostAt=0;return ok;}
    static boolean wirelessReady(){return wirelessHost&&ready();}
    static boolean prefersWireless(){return rootMode;}
    static void prepare(Context c){init(c);prepared=true;schedule();}
    static void selectWireless(Context c){
        init(c);context.getSharedPreferences("wireless",0).edit().putBoolean("preferred",true).apply();
        prepared=true;
        IHelperHost old=host;host=null;
        try{if(old!=null)old.stopHelpers();}catch(Exception ignored){}
        main.post(()->{try{if(arguments!=null&&Shizuku.pingBinder())Shizuku.unbindUserService(arguments,connection,true);}catch(Exception ignored){}binding=false;schedule();});
    }
    static void acceptWireless(Context c,IBinder binder){
        init(c);
        main.post(()->{
            if(!prefersWireless())return;
            if(host!=null&&host.asBinder().equals(binder))return;
            host=IHelperHost.Stub.asInterface(binder);wirelessHost=true;prepared=true;
            try{binder.linkToDeath(()->main.post(()->{if(host!=null&&host.asBinder().equals(binder)){host=null;message="助手已断开，等待自动重连";schedule();}}),0);}catch(RemoteException ignored){host=null;}
            message="本机助手已连接";schedule();
        });
    }
    static boolean available(){return active&&host!=null&&host.asBinder().isBinderAlive();}
    static void observeTouch(IBinder connection,java.util.function.Consumer<Boolean> done){
        final IHelperHost current=host;
        worker.execute(()->{boolean okay=false;try{if(active&&current!=null)okay=current.observeTouch(connection,true);}catch(Exception ignored){}
            final boolean result=okay;main.post(()->done.accept(result));});
    }
    private static void schedule(){main.removeCallbacks(tick);main.post(tick);}
    private static final Runnable tick=new Runnable(){public void run(){
        if(!active&&!prepared)return;
        try{
            if(ready()){
                final IHelperHost current=host;
                if(active)worker.execute(()->{if(!active||current!=host)return;int state=-1;try{state=current.ensureRunning();message=state==3?"手机端助手运行中":"助手启动未完成";}catch(Exception e){if(current==host)host=null;binding=false;message="连接中断，正在重连";}
                    final int st=state;
                    main.post(()->{
                        if(st==3){stuckCount=0;lastOkAt=SystemClock.uptimeMillis();return;}
                        if(!AnimationSettings.autoHost){stuckCount=0;return;}
                        if(++stuckCount>=6){stuckCount=0;Diag.log("watchdog: 宿主未就绪，重启宿主");startHost();}
                    });
                });
                else message="助手已连接，下一步开启无障碍";
            }
            else if(rootMode){
                // 宿主暂时不在（折叠/亮灭屏瞬间）不要立刻重启，否则会闪一下
                if(ProjectionService.foldBusy){notReadyTicks=0;}
                else if(++notReadyTicks>=3){notReadyTicks=0;startHost();}
            }
            else if(!Shizuku.pingBinder())message="请先连接本机助手，或启动备用 Shizuku";
            else if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)message="请授权 Shizuku 启动助手";
            else if(host==null){
                if(!binding||SystemClock.uptimeMillis()-bindingAt>20000){
                    // A failed UserService launch can leave a record with no process.
                    // Remove that timed-out record before requesting another launch.
                    if(binding)Shizuku.unbindUserService(arguments,connection,true);
                    binding=true;bindingAt=SystemClock.uptimeMillis();Shizuku.bindUserService(arguments,connection);message="正在启动手机端助手";
                }
            }
        }catch(RuntimeException e){binding=false;message="Shizuku 连接失败，请检查授权";}
        main.postDelayed(this,3000);
    }};
    static void stop(){
        active=false;prepared=false;main.removeCallbacks(tick);final IHelperHost current=host;final boolean wasWireless=wirelessHost;
        worker.execute(()->{if(active)return;try{if(current!=null)current.stopHelpers();}catch(Exception ignored){}
            if(wasWireless)try{if(current!=null)current.destroy();}catch(Exception ignored){}
            main.post(()->{if(active)return;try{if(arguments!=null&&Shizuku.pingBinder())Shizuku.unbindUserService(arguments,connection,true);}catch(RuntimeException ignored){}host=null;binding=false;});
        });
    }
    /** root 直接拉起原版 StandaloneHelper（shell 身份），不需要 Shizuku/无线配对 */
    /** 动画起来后把内屏方向锁定（accelerometer_rotation_inner=0），避免 HyperPlus 转屏把切屏顶掉 */
    static void lockInnerRotation(){
        final Context c=context;
        if(c==null)return;
        long now=SystemClock.uptimeMillis();
        if(now-lastLockAt<30000)return;
        lastLockAt=now;
        try{
            // 先在本进程内读，不需要 su、不起新进程；已经是 0 就直接返回
            int cur=android.provider.Settings.System.getInt(c.getContentResolver(),"accelerometer_rotation_inner",1);
            if(cur==0)return;
            new Thread(()->{
                try{
                    java.lang.Process q=new ProcessBuilder("su","-c","settings put system accelerometer_rotation_inner 0").start();
                    q.waitFor();
                    Diag.log("lockInner: 已锁定（原值 "+cur+"）");
                }catch(Exception e){Diag.log("lockInner ERR "+e);}
            }).start();
        }catch(Exception e){Diag.log("lockInner read ERR "+e);}
    }
    private static volatile long lastLockAt;

    static void startHost(){
        final Context c=context;
        if(c==null)return;
        long now=SystemClock.uptimeMillis();
        if(now-hostAt<15000)return;   // 15 秒内只允许拉起一次，给助手握手留时间
        hostAt=now;
        hostLaunching=true;
        final Runnable restartHook=hostRestarted;
        if(restartHook!=null){try{restartHook.run();}catch(Throwable ignored){}}
        rootMode=true;
        final String apk=c.getApplicationInfo().sourceDir;
        final String q=apk.replace("'","'\\''");
        // 与官方无线链路同一条命令：setsid -f nohup 让助手脱离当前会话，
        // 不能加结尾的 &（su 退出会把子进程一起带走，这正是之前助手起不来的原因）
        // toybox setsid 没有 -f：用 shell 后台 + nohup 让助手脱离 su，
        // setsid 不等待（无 -w），进程被 init 收养，不再算 App 的派生子进程
        final String inner="(CLASSPATH='"+q+"' nohup setsid /system/bin/app_process /system/bin "
                +"io.github.sixzleo.tabfold.projection.StandaloneHelper </dev/null "
                +">>/data/local/tmp/glass-standalone.log 2>&1 &)";
        new Thread(()->{
            Diag.log("startHost: "+inner);
            // 先清掉残留的旧助手，避免多份 host 互相抢切屏
            try{
                java.lang.Process k=new ProcessBuilder("su","-c","pkill -f '[S]tandaloneHelper' ; sleep 0.3").start();
                k.waitFor();
            }catch(Exception ignored){ }
            java.lang.Process p=null;
            try{
                p=new ProcessBuilder("su","2000","-c",inner).redirectErrorStream(true).start();
                java.io.BufferedReader r=new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                String line;while((line=r.readLine())!=null){ }
                p.waitFor();
                Diag.log("startHost exited rc="+p.exitValue());
            }catch(Exception e){
                Diag.log("startHost ERR "+e);
                try{new ProcessBuilder("su","-c",inner).start();}catch(Exception ignored){}
            }finally{
                if(p!=null)p.destroy();
                hostLaunching=false;
            }
        }).start();
    }
    private static volatile boolean hostLaunching;
    private static volatile int stuckCount;
    private static volatile int notReadyTicks;
    private static volatile long lastOkAt;
    /** 宿主被重新拉起时回调，用于同步重新挂载动画 */
    static volatile Runnable hostRestarted;
    /** 折叠时调用：如果很久没有确认宿主运行中，就立刻重启一次（不等看门狗 18 秒） */
    static void ensureHealthy(){
        if(!AnimationSettings.autoHost)return;
        long now=SystemClock.uptimeMillis();
        if(now-lastOkAt<60000)return;
        Diag.log("fold: 宿主长时间未确认运行，主动重启");
        startHost();
    }
    private static volatile long hostAt;

    private static void probeRoot(){
        if(probed)return;probed=true;
        new Thread(()->{
            try{
                java.lang.Process p=new ProcessBuilder("su","-c","id").redirectErrorStream(true).start();
                java.io.BufferedReader r=new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                String line=r.readLine();p.waitFor();
                rootMode=line!=null&&line.contains("uid=0");
                Diag.log("probeRoot="+rootMode+" "+line);
            }catch(Exception e){rootMode=false;Diag.log("probeRoot ERR "+e);}
        }).start();
    }
    private static volatile boolean probed;
    static void authorize(Context c){
        init(c);prepared=true;
        if(wirelessReady()){message="本机助手已连接，无需 Shizuku";return;}
        context.getSharedPreferences("wireless",0).edit().putBoolean("preferred",false).apply();
        try{
            if(Shizuku.pingBinder()){
                if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED)Shizuku.requestPermission(312);
                else {message="Shizuku 已授权";schedule();}
            }else{
                Intent launch=c.getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                if(launch!=null)c.startActivity(launch);else message="请先安装 Shizuku";
            }
        }catch(RuntimeException e){message="请在 Shizuku 中检查本应用授权";}
    }
}
