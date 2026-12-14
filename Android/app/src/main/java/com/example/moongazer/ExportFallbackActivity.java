package com.example.moongazer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Build;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** MediaStore 写不了时用 ACTION_CREATE_DOCUMENT 让用户自己挑位置，写完立即收工。 */
public class ExportFallbackActivity extends Activity {
    private static final int REQ = 1002;
    private String text = "", name = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        text = in == null ? "" : (in.getStringExtra(MgExport.EXTRA_TEXT) == null ? "" : in.getStringExtra(MgExport.EXTRA_TEXT));
        name = in == null ? "" : (in.getStringExtra(MgExport.EXTRA_NAME) == null ? "" : in.getStringExtra(MgExport.EXTRA_NAME));
        if (text.isEmpty()) { finish(); return; }
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, name);
            startActivityForResult(i, REQ);
        } catch (Throwable t) {
            MgLog.e(this, "EXPORT", "SAF 也起不来：" + t);
            android.widget.Toast.makeText(this, "导出失败：" + t, android.widget.Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ && res == RESULT_OK && data != null && data.getData() != null) {
            try (OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                if (os == null) throw new Exception("打不开输出流");
                os.write(text.getBytes(StandardCharsets.UTF_8));
                os.flush();
                MgLog.i(this, "EXPORT", "SAF 已写入 " + name);
                android.widget.Toast.makeText(this, "已导出：" + name, android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                MgLog.e(this, "EXPORT", "SAF 写入失败：" + t);
                android.widget.Toast.makeText(this, "导出失败：" + t, android.widget.Toast.LENGTH_LONG).show();
            }
        }
        finish();
    }
}
