package com.example.moongazer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 原生壳
 *
 * 主界面是打包进 assets 的本地 PWA（file:///android_asset/moongazer/index.html）。
 * 关键点：这是「咱自己的 WebView + 咱自己的进程」，所以能拿到浏览器拿不到的东西：
 *   1) ACTION_VIEW / ACTION_SEND 直接收下 .json 文件 Uri
 *   2) DOWNLOAD_COMPLETE 广播在系统下载完成瞬间接住文件
 *   3) 内嵌打开取数页时 hook blob 下载，直接把 JSON 文本回传、根本不落文件
 * 拿到文本后写 pending.json，再由网页侧分片取走并渲染，全程不经过「选择文件」。
 */
public class MoongazerActivity extends Activity {

    private static final String LOCAL_URL = "file:///android_asset/moongazer/index.html";
    private static final String FXQ_HOST = "feixiaoqiu.com";
    private static final String FXQ_URL = "https://feixiaoqiu.com";
    private static final String PREF = "mg";
    private static final String KEY_LAUNCHED = "launched";   // 是否曾启动过
    private static final String KEY_HAS_DATA = "has_data";   // 是否已导入过记录
    private static final int FILE_REQ = 1001;
    private static final int CHUNK = 60000;

    private WebView web;
    private boolean webReady = false;
    private boolean internalMode = false;
    private ValueCallback<Uri[]> filePathCallback;
    private android.app.AlertDialog launchDialog;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** 拦下对方页面的 blob 下载，把 JSON 文本直接回传给原生壳 */
    private static final String HOOK_JS = """
            (function () {
              if (window.__MG_HOOKED__) return;
              window.__MG_HOOKED__ = true;
              var lastBlob = null;
              var origCreate = URL.createObjectURL;
              URL.createObjectURL = function (obj) {
                try { if (obj instanceof Blob) lastBlob = obj; } catch (e) {}
                return origCreate.apply(this, arguments);
              };
              var origClick = HTMLAnchorElement.prototype.click;
              HTMLAnchorElement.prototype.click = function () {
                try {
                  var dl = this.getAttribute('download') || '';
                  var href = this.getAttribute('href') || '';
                  var isJson = dl.toLowerCase().indexOf('.json') >= 0 ||
                               href.toLowerCase().indexOf('.json') >= 0;
                  var isBlob = href.indexOf('blob:') === 0;
                  if ((dl && isJson) || (dl && isBlob)) {
                    var b = lastBlob;
                    if (b) {
                      var fr = new FileReader();
                      fr.onload = function () {
                        var s = String(fr.result || '');
                        if (s.charAt(0) !== '{' && s.charAt(0) !== '[') return;
                        var CH = 60000;
                        var total = Math.ceil(s.length / CH) || 1;
                        for (var i = 0; i < total; i++) {
                          window.MgBridge.pushChunk(i, total, s.slice(i * CH, (i + 1) * CH));
                        }
                        window.MgBridge.pushDone(dl || 'uigf.json');
                      };
                      fr.readAsText(b, 'utf-8');
                      return; // ← 打断：不让浏览器把文件落到下载目录
                    }
                  }
                } catch (e) {}
                return origClick.apply(this, arguments);
              };
            })();
            """;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createChannel();
        buildWebView();
        handleIntent(getIntent());

        SharedPreferences p = getSharedPreferences(PREF, MODE_PRIVATE);
        boolean launched = p.getBoolean(KEY_LAUNCHED, false);
        boolean hasData = p.getBoolean(KEY_HAS_DATA, false);
        boolean hasIncoming = Inbox.size(this) > 0;   // 通知 / 分享 / 广播递来的文件
        p.edit().putBoolean(KEY_LAUNCHED, true).apply();

        // 从三月七小助手的「米游社」页进来：直接看祈愿簿，不弹启动选择、不自动跳记录站。
        boolean fromHost = "wish".equals(getIntent().getStringExtra("m7a_open_mode"));
        if (fromHost) {
            web.loadUrl(LOCAL_URL);
        } else if (savedInstanceState != null || hasIncoming) {
            // 重建或从外部带文件进来：优先回主页面把数据画出来，不打扰
            web.loadUrl(LOCAL_URL);
        } else if (!launched && !hasData) {
            // 全新安装首次启动：直接进内嵌取数页，接住导出后自动返回渲染
            openInternalHome();
        } else {
            // 第二次及以后：先弹窗问一句，由用户选「直接查看」还是去取数
            showLaunchChoice();
        }
    }

    private void openInternalHome() {
        internalMode = true;
        webReady = false;
        web.loadUrl(FXQ_URL);
    }

    /** 再次启动时询问去向；文案只用别称，原名放在网页的「赞助与致谢」里 */
    private void showLaunchChoice() {
        launchDialog = new android.app.AlertDialog.Builder(this,
                android.app.AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("🌙 这次想做什么？")
                .setMessage("这次想做什么？")
                .setCancelable(true)
                .setPositiveButton("直接查看", (d, w) -> web.loadUrl(LOCAL_URL))
                .setNegativeButton("去取记录", (d, w) -> openInternalHome())
                .setOnCancelListener(d -> web.loadUrl(LOCAL_URL))
                .show();
        // 弹窗背后先垫上主页面，避免白屏
        web.loadUrl(LOCAL_URL);
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void buildWebView() {
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // localStorage / IndexedDB 兜底要用
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }
        web.setBackgroundColor(0xFF0F1117);

        web.addJavascriptInterface(new Bridge(), "MgBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                boolean local = url != null && url.contains("/android_asset/moongazer/");
                webReady = local;
                internalMode = !local;
                if (internalMode && url != null && url.contains(FXQ_HOST)) {
                    // 注入到取数页：拦下导出动作
                    view.evaluateJavascript(HOOK_JS, null);
                }
                if (local) {
                    // 网页就绪后，把排队中的 JSON 主动推进去
                    main.postDelayed(() -> drainToWeb(), 220);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                    android.webkit.WebResourceRequest req) {
                if (Build.VERSION.SDK_INT >= 24 && req != null && req.getUrl() != null) {
                    return shouldOverrideUrlLoading(view, req.getUrl().toString());
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // 主页面里的外链一律交给系统浏览器（含米游社/扫码等外部流程）
                if (url != null && url.startsWith("file:///android_asset/")) return false;
                if (url != null && url.startsWith("https://hitokoto.cn?uuid=")) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
                    return true;   // 顶栏句子出处：按一言服务方要求保留跳转
                }
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    if (webReady) return true;  // 主页面不放行外链，取数只在内嵌页里走
                    return false;               // 内嵌模式下允许页面自身跳转
                }
                return false;
            }

            @Override
            public void onReceivedError(WebView view, android.webkit.WebResourceRequest req,
                                        android.webkit.WebResourceError err) {
                // 取数页主文档加载失败（断网等）时别卡在空白页，直接回主页面
                if (Build.VERSION.SDK_INT >= 23 && req != null && req.isForMainFrame() && internalMode) {
                    toast("取数页加载失败，已回到祈愿簿");
                    backToLocal();
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            // 取数页若需要上传扫码截图，WebView 得自己接住文件选择
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                                            FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "选择文件"), FILE_REQ);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        web.setDownloadListener((url, ua, disposition, mime, size) -> {
            // hook 没拦住时（例如服务端直出 JSON）给个明确引导，不假装成功。
            // 主页面自己的导出已经改走 exportFile 桥，不该再走到这里。
            MgLog.w(MoongazerActivity.this, "EXPORT", "DownloadListener 触发 url=" + url
                    + " internalMode=" + internalMode);
            toast(internalMode
                    ? "导出走的是直链下载，请用下载通知或「分享 → 星历」接住"
                    : "请用页面里的「导出 UIGF」按钮，它会直接写出文件");
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != FILE_REQ || filePathCallback == null) return;
        Uri[] result = null;
        if (res == RESULT_OK && data != null && data.getData() != null) {
            result = new Uri[]{data.getData()};
        }
        filePathCallback.onReceiveValue(result);
        filePathCallback = null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        // 正在取数页时收到系统递来的文件：立刻回主页面渲染
        if (internalMode && pendingSize() > 0) backToLocal();
        else if (pendingSize() > 0) main.postDelayed(this::drainToWeb, 260);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webReady && pendingSize() > 0) main.postDelayed(this::drainToWeb, 180);
    }

    @Override
    public void onBackPressed() {
        if (internalMode) { backToLocal(); return; }
        super.onBackPressed();
    }

    /* ---------------- intent：文件从系统直接递进来 ---------------- */

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (MgExport.isSelfExport(intent)) {
            MgLog.i(this, "EXPORT", "忽略自己导出文件的打开意图");
            return;
        }
        Uri uri = null;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri == null) {
                String t = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (looksLikeUigf(t)) accept(t, "分享文本");
            }
        }
        if (uri != null) {
            try {
                String text = readUri(uri);
                if (looksLikeUigf(text)) {
                    accept(text, fileNameOf(uri));
                } else {
                    toast("收到文件，但内容不像 UIGF JSON，已忽略");
                }
            } catch (Exception e) {
                toast("读取文件失败：" + e.getMessage());
            }
        }
    }

    private String readUri(Uri uri) throws Exception {
        ContentResolver cr = getContentResolver();
        try (InputStream in = cr.openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new Exception("无法打开 Uri");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private String fileNameOf(Uri uri) {
        String s = uri.getLastPathSegment();
        return s == null ? "uigf.json" : s;
    }

    private static boolean looksLikeUigf(String t) { return Inbox.looksLikeUigf(t); }

    /** 把文本存进 App 私有 pending 文件，随后推进网页 */
    public void accept(String text, String name) {
        if (launchDialog != null && launchDialog.isShowing()) launchDialog.dismiss();
        writePending(text);
        SharedPreferences p = getSharedPreferences(PREF, MODE_PRIVATE);
        p.edit().putString("last_file", name == null ? "uigf.json" : name).apply();
        notifyInbox(name);
        main.postDelayed(this::drainToWeb, 260);
    }

    private void writePending(String text) { Inbox.write(this, text); }
    private String readPending() { return Inbox.read(this); }
    private int pendingSize() { return Inbox.size(this); }
    private void clearPending() { Inbox.clear(this); }

    private void drainToWeb() {
        if (!webReady) return;
        if (pendingSize() <= 0) return;
        if (internalMode) backToLocal();
        web.evaluateJavascript("window.__MG_DRAIN__ && window.__MG_DRAIN__()", null);
    }

    private void backToLocal() {
        internalMode = false;
        web.loadUrl(LOCAL_URL);
    }

    /* ---------------- 通知 ---------------- */

    private void createChannel() { Inbox.createChannel(this); }

    private void notifyInbox(String name) { Inbox.notify(this, name); }

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    /* ---------------- 网页 ↔ 原生 桥 ---------------- */

    private class Bridge {

        /**
         * 唯一的取数入口：在 APK 自己的 WebView 里打开取数页。
         * 仅放行非小酋，避免外部页面借桥乱跳；冷启动也走这个方法。
         */
        @JavascriptInterface
        public void openInternal(String url) {
            if (url == null || !url.contains(FXQ_HOST)) return;
            main.post(MoongazerActivity.this::openInternalHome);
        }

        /** 绝区零：米游社战绩接口同步页（只在 APK 内可用） */
        @JavascriptInterface
        public void openRecordSync() {
            main.post(() -> startActivity(
                    new Intent(MoongazerActivity.this, RecordSyncActivity.class)));
        }

        /** 内嵌页拦到 blob 下载后分片回传（只在内嵌模式接受，防伪造） */
        @JavascriptInterface
        public void pushChunk(int index, int total, String chunk) {
            if (!internalMode || total <= 0 || total > 2000 || index < 0 || index >= total) return;
            synchronized (this) {
                if (parts == null || parts.length != total) { parts = new String[total]; got = 0; }
                if (parts[index] == null) { parts[index] = chunk == null ? "" : chunk; got++; }
            }
        }

        @JavascriptInterface
        public void pushDone(String name) {
            if (!internalMode) return;
            String joined;
            synchronized (this) {
                if (parts == null) return;
                StringBuilder sb = new StringBuilder();
                for (String p : parts) if (p != null) sb.append(p);
                joined = sb.toString();
                parts = null; got = 0;
            }
            if (!looksLikeUigf(joined)) { toast("拦到文件，但不是 UIGF JSON"); return; }
            final String text = joined;
            main.post(() -> {
                if (launchDialog != null && launchDialog.isShowing()) launchDialog.dismiss();
                writePending(text);
                notifyInbox(name);
                // 接住渲染的同时也留一份真文件，别让「导出」变成自产自销
                MgExport.save(MoongazerActivity.this, text, "接住-" + (name == null ? "uigf.json" : name));
                backToLocal();   // 回到主页面，onPageFinished 会自动 drain 并渲染
                toast("已接住并渲染，另存了一份到 下载/星历");
            });
        }

        /** 网页「导出 UIGF」：走原生写出真文件，不再用 blob 假下载 */
        @JavascriptInterface
        public void exportFile(String text, String name) {
            MgLog.i(MoongazerActivity.this, "EXPORT", "网页调用 exportFile name=" + name
                    + " 字节=" + (text == null ? 0 : text.length()));
            main.post(() -> MgExport.save(MoongazerActivity.this, text, name));
        }

        private String[] parts;
        private int got;

        /** 网页侧分片取走 pending 内容（避开大字符串跨进程传输上限） */
        @JavascriptInterface
        public int pendingSize() { return MoongazerActivity.this.pendingSize(); }

        @JavascriptInterface
        public String pendingChunk(int off, int len) {
            String s = readPending();
            if (off < 0 || off >= s.length()) return "";
            int end = Math.min(s.length(), off + Math.max(1, len));
            return s.substring(off, end);
        }

        @JavascriptInterface
        public void clearPending() { MoongazerActivity.this.clearPending(); }

        /** 网页成功导入记录后回调，用于记住「已经有数据可看」 */
        @JavascriptInterface
        public void onDataReady() {
            getSharedPreferences(PREF, MODE_PRIVATE)
                    .edit().putBoolean(KEY_HAS_DATA, true).apply();
        }

        /**
         * 顶栏一言：由原生侧请求公益语句接口，再回传网页。
         * file:// 页面跨域拿不到 JSON，用桥更稳；只保留含中文的句子，最多试 4 次。
         * 没网时网页保留离线兜底句，不弹错、不影响离线使用。
         */
        @JavascriptInterface
        public void hitokoto() {
            new Thread(() -> {
                String url = "https://v1.hitokoto.cn/?encode=json&charset=utf-8&max_length=30"
                        + "&c=a&c=b&c=c&c=d&c=e&c=f&c=g&c=h&c=i&c=k&c=l";
                try {
                    for (int i = 0; i < 4; i++) {
                        java.net.HttpURLConnection c =
                                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                        c.setRequestMethod("GET");
                        c.setConnectTimeout(8000); c.setReadTimeout(10000);
                        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
                        try {
                            java.io.BufferedReader r = new java.io.BufferedReader(
                                    new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                            StringBuilder sb = new StringBuilder(); String l;
                            while ((l = r.readLine()) != null) sb.append(l);
                            r.close();
                            org.json.JSONObject o = new org.json.JSONObject(sb.toString());
                            String text = o.optString("hitokoto", "").trim();
                            if (!text.isEmpty() && text.matches("(?s).*[\u4e00-\u9fff].*")) {
                                String js = "window.__hitokoto(" + o.toString() + ")";
                                main.post(() -> web.evaluateJavascript(js, null));
                                return;
                            }
                        } finally { c.disconnect(); }
                        Thread.sleep(250);
                    }
                } catch (Exception ignored) {}
            }, "mg-hitokoto").start();
        }

        @JavascriptInterface
        public void toast(String s) { MoongazerActivity.this.toast(s); }
    }
}
