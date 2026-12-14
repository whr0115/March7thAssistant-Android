package com.example.moongazer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/** APK 私有「收件箱」：下载文件先落这里，网页再分片取走，避免大字符串跨进程传输。 */
final class Inbox {
    static final String PENDING = "pending.json";
    static final String CHANNEL = "mg-inbox";

    private Inbox() {}

    private static File file(Context c) { return new File(c.getFilesDir(), PENDING); }

    static void write(Context c, String text) {
        try (FileOutputStream f = new FileOutputStream(file(c));
             OutputStreamWriter w = new OutputStreamWriter(f, StandardCharsets.UTF_8)) {
            w.write(text == null ? "" : text);
        } catch (Exception ignored) {}
    }

    static String read(Context c) {
        // 不用 java.nio.file.Files：minSdk 23 上该类不可用
        try (InputStream in = new FileInputStream(file(c));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    static int size(Context c) { return read(c).length(); }

    static void clear(Context c) { try { file(c).delete(); } catch (Exception ignored) {} }

    static boolean looksLikeUigf(String t) {
        if (t == null) return false;
        String s = t.trim();
        if (s.isEmpty() || (s.charAt(0) != '{' && s.charAt(0) != '[')) return false;
        return s.contains("\"list\"") || s.contains("\"hk4e\"") || s.contains("\"hkrpg\"")
                || s.contains("\"nap\"") || s.contains("gacha_type")
                || s.contains("uigf_version") || s.contains("srgf_version");
    }

    static void createChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "祈愿记录已接住",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("导出的 UIGF JSON 已接收");
            nm.createNotificationChannel(ch);
        }
    }

    static void notify(Context c, String name) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            Intent open = new Intent(c, MoongazerActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(c, 0, open, flags);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CHANNEL)
                    : new Notification.Builder(c);
            Notification n = b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("祈愿记录已接住")
                    .setContentText((name == null ? "UIGF JSON" : name) + " · 点开直接看统计")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build();
            nm.notify(1001, n);
        } catch (Exception ignored) {
            // Android 13+ 未授权通知权限时静默跳过，不影响接文件
        }
    }
}
