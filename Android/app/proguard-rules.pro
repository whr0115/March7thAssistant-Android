# app_process 按类名启动 AppServer，设备端也在 APK 之外执行系统调用。
-keep class org.march7th.deviceservice.** { *; }

# Shizuku API 13 进程入口与远端管道使用 SDK 自带的 Binder 协议。
-keep interface moe.shizuku.server.IShizukuService { *; }
-keep class moe.shizuku.server.IShizukuService$* { *; }
-keep interface moe.shizuku.server.IRemoteProcess { *; }
-keep class moe.shizuku.server.IRemoteProcess$* { *; }

# Python 通过 Chaquopy 按成员名调用。
-keepclassmembers class top.m7a.TaskController$TaskRun {
    public boolean isCancelled();
    public boolean confirmPaidQueue(int);
    public boolean wasInBackgroundRecently();
    public void ocrStarting();
    public void ocrReady(long);
    public void log(long, java.lang.String, java.lang.String, java.lang.String, boolean);
    public void reportSummary(java.lang.String);
    public void reportStep(java.lang.String, java.lang.String, java.lang.String);
    public void reportProgress(java.lang.String);
    public int openDevice();
    public void deviceDisconnected(java.lang.String);
    public void audioRecoveryPending(boolean);
    public void previewReady(int);
    public void displayReady(int);
    public void gameEvent(java.lang.String, int);
    public void cloudState(java.lang.String, java.lang.String);
    public void startupInputUnresponsive();
    public void startupDisplayDegraded(java.lang.String);
    public void gameReady(long);
    public void panelChanged(boolean);
    public void cleaning();
}

# 本机无线调试：libadb.so 的 JNI_OnLoad 按类名注册 native 方法，release 混淆后
# FindClass("top/m7a/adb/PairingContext") 会找不到，必须保留名字。
-keep class top.m7a.adb.PairingContext { *; }
-keep class top.m7a.adb.AdbPairingClient { *; }
-keep class top.m7a.adb.AdbKey { *; }
-keep class top.m7a.adb.AdbMessage { *; }

# 望月祈愿簿：WebView 按 JS 接口名 MgBridge 调回原生，按 Python 桥名调回社区签到。
-keepclassmembers class com.example.moongazer.MoongazerActivity$Bridge {
    public *;
}
-keep class com.example.moongazer.** { *; }
-keepclassmembers class top.m7a.MiyousheRunner$Bridge {
    public *;
}
# 抽卡查询 Tab 的本地网页同样按 MgBridge 调回原生。
-keepclassmembers class top.m7a.ui.WishBridge {
    public *;
}
