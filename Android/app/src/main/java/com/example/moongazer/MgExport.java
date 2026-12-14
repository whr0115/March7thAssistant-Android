package com.example.moongazer;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 导出 UIGF：真的写出一个文件（v29 同款修复）。
 *
 * 网页里 Blob + a[download].click() 在 WebView 中不会落盘，只触发 DownloadListener；
 * 万一走了系统下载栈，DOWNLOAD_COMPLETE 又会被 DownloadReceiver 当成待导入数据接回去，
 * 形成自产自销。所以由原生壳走 MediaStore.Downloads 写到「下载 / 星历」，
 * 低版本或写入失败时交给 ExportFallbackActivity 用 ACTION_CREATE_DOCUMENT 兜底。
 */
public final class MgExport {
    public static final String EXPORT_PREFIX = "星历-";
    public static final String SELF_EXPORT_FLAG = "mg_self_export";
    public static final String EXTRA_TEXT = "mg_export_text";
    public static final String EXTRA_NAME = "mg_export_name";

    private MgExport() {}

    public static String safeName(String name) {
        String s = (name == null ? "" : name.trim()).replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
        if (s.length() > 90) s = s.substring(0, 90);
        if (s.isEmpty()) s = "UIGF.json";
        if (!s.toLowerCase().endsWith(".json")) s += ".json";
        return s.startsWith(EXPORT_PREFIX) ? s : EXPORT_PREFIX + s;
    }

    public static boolean isSelfExport(Intent intent) {
        return intent != null && intent.getBooleanExtra(SELF_EXPORT_FLAG, false);
    }

    public static void save(Context context, String text, String name) {
        if (text == null || text.isEmpty()) {
            android.widget.Toast.makeText(context, "没有可导出的内容", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final String fn = safeName(name);
        MgLog.i(context, "EXPORT", "开始导出 " + fn + " 字节=" + text.length());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && writeMediaStore(context, fn, text)) {
            android.widget.Toast.makeText(context, "已导出：下载 / 星历 / " + fn, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        // MediaStore 写不了（低版本 / 失败）：起一个透明 Activity 用 SAF 让用户自己挑位置
        try {
            Intent i = new Intent(context, ExportFallbackActivity.class)
                    .putExtra(EXTRA_TEXT, text)
                    .putExtra(EXTRA_NAME, fn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
        } catch (Throwable t) {
            MgLog.e(context, "EXPORT", "SAF 也起不来：" + t);
            android.widget.Toast.makeText(context, "导出失败：" + t, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private static boolean writeMediaStore(Context context, String fn, String body) {
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fn);
            cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/星历");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            ContentResolver cr = context.getContentResolver();
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("MediaStore 返回空 Uri");
            try (OutputStream os = cr.openOutputStream(uri)) {
                if (os == null) throw new Exception("打不开输出流");
                os.write(body.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            cv.clear();
            cv.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
            MgLog.i(context, "EXPORT", "已写入 下载/星历/" + fn);
            notifyExport(context, uri, fn);
            return true;
        } catch (Throwable t) {
            MgLog.w(context, "EXPORT", "MediaStore 失败，改 SAF：" + t);
            return false;
        }
    }

    /** 通知直接指向文件本身，并打上自导出标记，避免又被本 App 的 ACTION_VIEW 接住。 */
    private static void notifyExport(Context context, Uri uri, String fn) {
        try {
            Inbox.createChannel(context);
            Intent open = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/json");
            open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            open.putExtra(SELF_EXPORT_FLAG, true);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, 1002, open, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, Inbox.CHANNEL)
                    : new Notification.Builder(context);
            Notification n = b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("UIGF 已导出")
                    .setContentText(fn + " · 点开查看文件")
                    .setAutoCancel(true).setContentIntent(pi).build();
            ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE)).notify(1002, n);
        } catch (Throwable t) {
            MgLog.w(context, "EXPORT", "通知失败（不影响文件）：" + t);
        }
    }
}
