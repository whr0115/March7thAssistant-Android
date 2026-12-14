package com.example.moongazer;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 系统 DownloadManager 下载完成的瞬间把文件接住：
 * 直接读成文本 → 写进 App 私有 pending → 网页切回来就自动渲染。
 *
 * 注意边界：只有「走系统下载栈」的下载会发这个广播。
 * Chrome 有自己的下载实现时不保证触发，所以 ACTION_VIEW / ACTION_SEND
 * 的 intent-filter 才是主路径，这里属于「能自动就自动」的增强。
 */
public class DownloadReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
        if (id < 0) return;

        try {
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;

            String name = "uigf.json";
            Uri uri = null;

            DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
            try (Cursor c = dm.query(q)) {
                if (c != null && c.moveToFirst()) {
                    int ti = c.getColumnIndex(DownloadManager.COLUMN_TITLE);
                    if (ti >= 0) {
                        String t = c.getString(ti);
                        if (t != null && !t.isEmpty()) name = t;
                    }
                }
            }

            // 本 App 自己导出的文件不要接回来，否则「导出」变成自己吃自己
            if (name.startsWith(MgExport.EXPORT_PREFIX)) return;

            if (Build.VERSION.SDK_INT >= 24) {
                uri = dm.getUriForDownloadedFile(id);
            } else {
                // 老设备退回本地路径
                DownloadManager.Query q2 = new DownloadManager.Query().setFilterById(id);
                try (Cursor c = dm.query(q2)) {
                    if (c != null && c.moveToFirst()) {
                        int li = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_FILENAME);
                        if (li >= 0) {
                            String path = c.getString(li);
                            if (path != null) uri = Uri.parse("file://" + path);
                        }
                    }
                }
            }
            if (uri == null) return;

            String text = read(ctx.getContentResolver(), uri);
            if (!Inbox.looksLikeUigf(text)) return;   // 不是祈愿记录就别打扰用户

            Inbox.createChannel(ctx);
            Inbox.write(ctx, text);
            Inbox.notify(ctx, name);
        } catch (Exception ignored) {
            // 读不到就交给 intent-filter 那条路，绝不让广播崩掉 App
        }
    }

    private static String read(ContentResolver cr, Uri uri) throws Exception {
        try (InputStream in = cr.openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new Exception("无法打开下载文件");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
