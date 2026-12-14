package com.example.moongazer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/**
 * 借 Shizuku 的 shell 身份执行只读命令。
 *
 * Shizuku 不是「申请一个权限就完事」：它是用 ADB / root 起一个带特权的服务进程，
 * App 通过 binder 借它的身份跑命令。这里只跑 pm / dumpsys / logcat / cat，
 * 不改系统设置、不写游戏目录、不注入游戏进程。
 */
final class ShizukuShell {

    interface Result { void onOk(String out); void onFail(String msg); }
    interface BinaryResult { void onOk(byte[] data); void onFail(String msg); }

    /** 把异步回调结果同步取回用（仅在后台线程里调用） */
    static final class ResultHolder {
        String out;
        String err;
    }

    private ShizukuShell() {}

    static boolean installed() {
        try { return Shizuku.pingBinder(); }
        catch (Throwable t) { return false; }
    }

    static boolean granted() {
        try { return Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED; }
        catch (Throwable t) { return false; }
    }

    static void request(int code) {
        try { Shizuku.requestPermission(code); }
        catch (Throwable ignored) {}
    }

    static String state() {
        if (!installed()) return "Shizuku 服务未启动（需装 Shizuku 并用无线调试/ADB 启动）";
        if (!granted()) return "Shizuku 已启动，但还没给本应用授权";
        return "Shizuku 已就绪 ✅";
    }

    /** 文本命令，超时 20 秒 */
    static void run(final Result cb, final String... cmd) {
        new Thread(() -> {
            try {
                Process p = top.m7a.MoongazerShizuku.openShell(cmd);
                String out = readAll(p.getInputStream());
                String err = readAll(p.getErrorStream());
                boolean done = false;
                try { done = p.waitFor(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                int exit = -1;
                try { exit = p.exitValue(); } catch (IllegalThreadStateException ignored) {}
                try { p.destroy(); } catch (Throwable ignored) {}
                if (!done || exit == -1) { cb.onFail("shell 超时（20 秒未退出）"); return; }
                // 关键：用退出码判定，不能用「有没有输出」。
                // logcat -c / pm / 部分 dumpsys 成功时 stdout 就是空的，
                // 旧写法把它们一律判成「命令无输出」，ADB 取数第一步就挂了。
                if (exit == 0) cb.onOk(out);
                else cb.onFail("命令退出码=" + exit + (err.isEmpty() ? "" : "：" + err.trim()));
            } catch (Throwable t) {
                cb.onFail("shell 执行失败：" + shortMsg(t));
            }
        }, "mg-shizuku-text").start();
    }

    /** 二进制命令（读 APK 用），超时 60 秒 */
    static void runBinary(final BinaryResult cb, final String... cmd) {
        new Thread(() -> {
            try {
                Process p = top.m7a.MoongazerShizuku.openShell(cmd);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                InputStream in = p.getInputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                try { p.waitFor(60, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                try { p.destroy(); } catch (Throwable ignored) {}
                byte[] data = bo.toByteArray();
                if (data.length > 0) cb.onOk(data);
                else cb.onFail("没读到文件字节");
            } catch (Throwable t) {
                cb.onFail("shell 读取失败：" + shortMsg(t));
            }
        }, "mg-shizuku-bin").start();
    }

    private static String readAll(InputStream in) {
        StringBuilder sb = new StringBuilder();
        try {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) sb.append(new String(b, 0, n, "UTF-8"));
        } catch (Exception ignored) {}
        return sb.toString();
    }

    /**
     * 拿一条 shell 命令的字节流，供调用方流式消费。
     * 读整个米游社 APK（上百 MB）不能一次性塞进 byte[]，会 OOM / 超时；
     * 用流边读边解压 dex，内存恒定在几 MB。调用方在后台线程使用，用完 destroy 进程。
     */
    static Process openProcess(final String... cmd) {
        try { return top.m7a.MoongazerShizuku.openShell(cmd); }
        catch (Throwable t) { throw new RuntimeException("shell 启动失败：" + shortMsg(t)); }
    }

    private static String shortMsg(Throwable t) {
        String s = t.getMessage() == null ? t.toString() : t.getMessage();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
