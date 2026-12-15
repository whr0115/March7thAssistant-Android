package com.example.moongazer;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 本机诊断日志：只写 App 私有目录，不上传、不联网，用户可以复制出来自己看/发给我。
 *
 * 目的：以前每一步只在状态栏闪一下，失败后什么线索都不留，只能靠反复登录去试。
 * 现在把「登录页 URL 变化 / Cookie 读到了哪些 key / 自动填参每步 / 接口 retcode /
 * ADB 取数每步」全记下来，一次失败就能定位，不用一遍遍登米游社。
 *
 * 脱敏：Cookie / authkey / stoken 的值一律不写，只记 key 名与布尔状态。
 */
public final class MgLog {
    private static final String FILE = "mg-diagnose.log";
    private static final long MAX = 512 * 1024;   // 超了裁掉前半段
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private MgLog() {}

    private static File f(Context c) { return new File(c.getFilesDir(), FILE); }

    public static void i(Context c, String tag, String msg) { write(c, "I", tag, msg); }
    public static void w(Context c, String tag, String msg) { write(c, "W", tag, msg); }
    public static void e(Context c, String tag, String msg) { write(c, "E", tag, msg); }

    private static synchronized void write(Context c, String lv, String tag, String msg) {
        if (c == null) return;
        try {
            File file = f(c);
            if (file.exists() && file.length() > MAX) trim(file);
            String line = FMT.format(new Date()) + " " + lv + "/" + tag + " " + safe(msg) + "\n";
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(line.getBytes("UTF-8"));
            }
        } catch (Throwable ignored) {}
    }

    /** 二次兜底脱敏：万一调用方不小心把 token 值拼进来 */
    private static String safe(String s) {
        if (s == null) return "";
        String v = s.replaceAll("(?i)(stoken|ltoken|cookie_token|login_ticket|authkey|ltmid|ltuid|account_id)"
                + "\\s*=\\s*[^;\\s,)]+", "$1=***");
        v = v.replaceAll("(?i)(authkey=)[A-Za-z0-9%+/=_-]{8,}", "$1***");
        return v.replace('\n', ' ').replace('\r', ' ');
    }

    private static void trim(File file) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            String all = sb.toString();
            String half = all.substring(all.length() / 2);
            int nl = half.indexOf('\n');
            try (FileOutputStream o = new FileOutputStream(file, false)) {
                o.write(("… 前半段已裁剪 …\n" + (nl >= 0 ? half.substring(nl + 1) : half)).getBytes("UTF-8"));
            }
        }
    }

    static String read(Context c) {
        try {
            File file = f(c);
            if (!file.exists()) return "（暂无日志）";
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
                StringBuilder sb = new StringBuilder(); String l;
                while ((l = r.readLine()) != null) sb.append(l).append('\n');
                return sb.toString();
            }
        } catch (Throwable t) { return "日志读取失败：" + t; }
    }

    static void clear(Context c) {
        try { FileOutputStream o = new FileOutputStream(f(c), false); o.close(); } catch (Throwable ignored) {}
        i(c, "LOG", "日志已清空");
    }

    /** 只记 Cookie 的 key 名，绝不记值 */
    static String cookieKeys(String cookie) {
        if (cookie == null || cookie.isEmpty()) return "空";
        StringBuilder sb = new StringBuilder();
        for (String part : cookie.split(";")) {
            String kv = part.trim();
            if (!kv.isEmpty()) sb.append(kv.split("=")[0]).append(' ');
        }
        return sb.toString().trim();
    }
}
