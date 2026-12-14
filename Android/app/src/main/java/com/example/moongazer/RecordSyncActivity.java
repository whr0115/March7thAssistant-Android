package com.example.moongazer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import rikka.shizuku.Shizuku;

/**
 * 绝区零战绩同步页：登录米游社 → 读登录态 → 调战绩接口 → 写 Inbox → 回主页面渲染。
 *
 * 不碰密码框内容、不把 Cookie 发到任何非米哈游域名；Cookie 只存本 App 私有配置。
 */
public class RecordSyncActivity extends Activity {

    private WebView loginWeb;
    private android.app.Dialog loginDialog;
    private TextView status;
    private EditText etCookie, etSalt, etVersion, etFp;
    private Button btnSync, btnAuto, btnAdb, btnGrant;
    private TextView shizukuState;
    private boolean done = false;
    private String selectedGame = "nap_cn";
    private final Button[] gameBtns = new Button[3];
    private static final int REQ_SHIZUKU = 2001;
    private final Shizuku.OnRequestPermissionResultListener permListener = (code, result) ->
            runOnUiThread(this::refreshShizuku);

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("取数与同步");
        setContentView(buildUi());
        MgLog.i(this, "ACT", "取数与同步页打开；Shizuku=" + ShizukuShell.state());
        try { Shizuku.addRequestPermissionResultListener(permListener); } catch (Throwable ignored) {}
        refreshShizuku();
        refreshGameButtons();
    }

    private void refreshGameButtons() {
        String[] biz = {"hk4e_cn", "hkrpg_cn", "nap_cn"};
        for (int i = 0; i < gameBtns.length; i++) {
            if (gameBtns[i] == null) continue;
            boolean on = biz[i].equals(selectedGame);
            gameBtns[i].setBackgroundColor(on ? 0xFF8EA6FF : 0xFF222736);
            gameBtns[i].setTextColor(on ? 0xFF101526 : 0xFFEEF1F8);
        }
    }

    @Override protected void onDestroy() {
        MgLog.i(this, "ACT", "取数与同步页关闭");
        try { Shizuku.removeRequestPermissionResultListener(permListener); } catch (Throwable ignored) {}
        try { if (loginDialog != null && loginDialog.isShowing()) loginDialog.dismiss(); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    private void refreshShizuku() {
        if (shizukuState == null) return;
        String st = ShizukuShell.state();
        shizukuState.setText(st);
        shizukuState.setTextColor(st.contains("✅") ? 0xFF6FD6A8 : 0xFFF5C96B);
        if (btnGrant != null) btnGrant.setEnabled(ShizukuShell.installed() && !ShizukuShell.granted());
        if (btnAuto != null) btnAuto.setEnabled(ShizukuShell.granted());
        if (btnAdb != null) btnAdb.setEnabled(ShizukuShell.granted());
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView label(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private EditText field(String hint, boolean multiline) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setTextSize(12);
        e.setInputType(InputType.TYPE_CLASS_TEXT |
                (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        e.setBackgroundColor(0xFF222736);
        e.setTextColor(0xFFEEF1F8);
        e.setHintTextColor(0xFF6F7893);
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (multiline) { e.setMinLines(2); e.setMaxLines(4); }
        return e;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(13);
        b.setBackgroundColor(primary ? 0xFF8EA6FF : 0xFF222736);
        b.setTextColor(primary ? 0xFF101526 : 0xFFEEF1F8);
        return b;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private View buildUi() {
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(0xFF0F1117);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(28));
        sc.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(label("📡 米游社一键同步 · 诊断", 17, 0xFFEEF1F8));
        TextView tip = label(
                "ADB / Shizuku 权限就绪后，登录米游社 → 读取登录态 → ① 申请授权 → ② 自动获取参数 → 开始同步。"
                + "每个按钮都写日志：点了哪个、shell 退出码、Cookie 里有哪些 key、"
                + "扫到几个 salt 候选、每个候选的 retcode、最终落盘了什么。\n\n" +
                "已登录就不会再打开登录页（之前会跳到官网「下载APP」宣传页，压根没有登录表单）。"
                + "v2 登录态（cookie_token_v2 / ltoken_v2 等）现在会自动补标准别名给老接口用；"
                + "绝区零可直接开始同步，只有原神仍需要 stoken。\n\n" +
                "一次失败点「📋 诊断日志」→「复制全部」发出来即可。日志只存本机、自动脱敏、不上传。",

                11.5f, 0xFFA3ACC2);
        root.addView(tip);

        Button btnLog = button("📋 诊断日志（查看 / 复制 / 清空）", true);
        btnLog.setOnClickListener(v -> showLogDialog());
        root.addView(btnLog);

        // 登录页改成整屏对话框：之前固定 280dp 塞在 ScrollView 里，
        // 验证码输入框和登录按钮被裁在可视区外，看起来像"被挡住"。
        Button btnLogin = button("🌐 登录米游社（整页）", true);
        btnLogin.setOnClickListener(v -> openLoginDialog());
        root.addView(btnLogin);

        Button btnRead = button("🔑 读取当前登录态 Cookie", false);
        btnRead.setOnClickListener(v -> readCookie());
        root.addView(btnRead);

        root.addView(label("ADB / Shizuku", 13, 0xFFEEF1F8));
        shizukuState = label("检测中…", 11.5f, 0xFFF5C96B);
        root.addView(shizukuState);
        LinearLayout srow = new LinearLayout(this);
        srow.setOrientation(LinearLayout.HORIZONTAL);
        btnGrant = button("① 申请 Shizuku 授权", false);
        btnAuto = button("② 自动获取参数", true);
        srow.addView(btnGrant, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        srow.addView(btnAuto, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(srow);
        root.addView(label(
                "装好 Shizuku 并用无线调试启动后点①授权；②会自动从米游社客户端取 app_version、" +
                "从登录态取 device_fp、从安装包扫 DS salt，并实测验证，不用手填。",
                11, 0xFFA3ACC2));

        status = label("就绪", 12, 0xFF6FD6A8);
        root.addView(status);

        root.addView(label("米游社一键同步 · 选游戏", 13, 0xFFEEF1F8));
        LinearLayout grow = new LinearLayout(this);
        grow.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"原神", "星穹铁道", "绝区零"};
        for (int i = 0; i < HoyoConfig.MYS_GAMES.length; i++) {
            Button gb = button(names[i], false);
            final String biz = HoyoConfig.MYS_GAMES[i][0];
            gb.setOnClickListener(v -> {
                selectedGame = biz;
                refreshGameButtons();
                setStatus("已选 " + names[java.util.Arrays.asList(
                        new String[]{"hk4e_cn", "hkrpg_cn", "nap_cn"}).indexOf(biz)], 0xFFA3ACC2);
            });
            gameBtns[i] = gb;
            grow.addView(gb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(grow);
        root.addView(label(
                "原神：stoken 换 authkey → 官方 getGachaLog 拉全量明细；"
                + "绝区零：米游社战绩接口拉六频道明细；"
                + "星穹铁道：官方接口只给五星/垫抽/池统计汇总，无每抽明细，请用记录站或 ADB 取数。"
                + "不会 ADB 的人继续用内嵌记录站即可，三条路并存。",
                11, 0xFFA3ACC2));

        root.addView(label("登录态 Cookie", 12, 0xFFA3ACC2));
        etCookie = field("stoken=...; ltuid=...; ltoken=...", true);
        root.addView(etCookie);

        root.addView(label("DS 签名 salt（当前米游社版本）", 12, 0xFFA3ACC2));
        etSalt = field("LK2 salt", false);
        root.addView(etSalt);

        root.addView(label("x-rpc-app_version（需与 salt 同版本）", 12, 0xFFA3ACC2));
        etVersion = field("例如 2.xx.x", false);
        root.addView(etVersion);

        root.addView(label("x-rpc-device_fp", 12, 0xFFA3ACC2));
        etFp = field("设备指纹", false);
        root.addView(etFp);

        // 回填已保存的配置
        etCookie.setText(HoyoConfig.cookie(this));
        etSalt.setText(HoyoConfig.salt(this));
        etVersion.setText(HoyoConfig.appVersion(this));
        etFp.setText(HoyoConfig.deviceFp(this));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button btnSave = button("保存参数", false);
        btnSync = button("开始同步", true);
        row.addView(btnSave, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnSync, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        btnSave.setOnClickListener(v -> {
            MgLog.i(this, "CFG", "点击「保存参数」");
            saveConfig();
            toast("参数已保存到本机");
        });
        btnSync.setOnClickListener(v -> {
            MgLog.i(this, "SYNC", "点击「开始同步」game=" + selectedGame);
            saveConfig();
            String ck = HoyoCookie.hasLoginToken(HoyoConfig.cookie(this))
                    ? HoyoConfig.cookie(this) : HoyoCookie.read();
            if (!HoyoCookie.hasLoginToken(ck)) {
                setStatus("还没登录态：先点「🌐 登录米游社（整页）」，登录后点「🔑 读取当前登录态 Cookie」", 0xFFFF8C8C);
                toast("先登录米游社再同步");
                return;
            }
            // 刚登录完直接点同步也别丢：把最新 Cookie 落进配置
            etCookie.setText(ck);
            // 只有原神走 genAuthKey，才硬性要 stoken。
            // 绝区零战绩接口用 v2 Web 登录态（已归一化别名）即可，之前一刀切把绝区零也拦了。
            if ("hk4e_cn".equals(selectedGame) && !HoyoCookie.hasStoken(ck)) {
                MgLog.w(this, "SYNC", "原神需 stoken 但只拿到 v2 登录态；keys=[" + MgLog.cookieKeys(ck) + "]");
                setStatus("原神一键同步要 stoken，而米游社 Web 登录页只发 v2 登录态，再登几次也拿不到。"
                        + "原神请点「📡 抓抽卡链接取全量记录」，或改选绝区零试战绩接口。", 0xFFFF8C8C);
                toast("原神缺 stoken，请改走 ADB 取数");
                return;
            }
            if (!HoyoCookie.hasStoken(ck)) {
                MgLog.i(this, "SYNC", "用 v2 登录态（已归一化别名）尝试 " + selectedGame
                        + "；keys=[" + MgLog.cookieKeys(ck) + "]");
                setStatus("用 v2 Web 登录态尝试（已补标准别名），每个接口 retcode 都会记进诊断日志。", 0xFFF5C96B);
            }
            MgLog.i(this, "SYNC", "开始同步 game=" + selectedGame + " keys=[" + MgLog.cookieKeys(ck) + "]");
            setStatus("准备同步…", 0xFFF5C96B);
            btnSync.setEnabled(false);
            new HoyoRecordSync(this, selectedGame, new HoyoRecordSync.Callback() {
                @Override public void onProgress(String m) { MgLog.i(RecordSyncActivity.this, "SYNC", m); runOnUiThread(() -> setStatus(m, 0xFFF5C96B)); }
                @Override public void onDone(String json) { MgLog.i(RecordSyncActivity.this, "SYNC", "同步完成，字节=" + json.length()); runOnUiThread(() -> finishWith(json)); }
                @Override public void onError(String m) {
                    MgLog.e(RecordSyncActivity.this, "SYNC", "同步失败：" + m);
                    runOnUiThread(() -> {
                        setStatus("同步失败：" + m, 0xFFFF8C8C);
                        btnSync.setEnabled(true);
                    });
                }
            }).run();
        });
        btnGrant.setOnClickListener(v -> {
            MgLog.i(this, "SHIZUKU", "点击「① 申请 Shizuku 授权」；当前=" + ShizukuShell.state());
            if (!ShizukuShell.installed()) { toast(ShizukuShell.state()); return; }
            ShizukuShell.request(REQ_SHIZUKU);
            setStatus("已发起授权，请在弹窗里允许", 0xFFF5C96B);
        });
        btnAuto.setOnClickListener(v -> {
            if (!ShizukuShell.granted()) { toast(ShizukuShell.state()); return; }
            btnAuto.setEnabled(false);
            setStatus("正在自动获取参数…", 0xFFF5C96B);
            new HoyoAutoConfig(this, new HoyoAutoConfig.Callback() {
                @Override public void onProgress(String m) { MgLog.i(RecordSyncActivity.this, "AUTO", m); runOnUiThread(() -> setStatus(m, 0xFFF5C96B)); }
                @Override public void onDone(String summary, String salt, String ver, String fp, String ck) {
                    MgLog.i(RecordSyncActivity.this, "AUTO", "完成 salt形态=" + HoyoConfig.looksLikeSalt(salt)
                            + " ver=" + ver + " fp=" + (fp.isEmpty() ? "空" : "有") + " cookieKeys=[" + MgLog.cookieKeys(ck) + "]");
                    runOnUiThread(() -> {
                        etSalt.setText(salt); etVersion.setText(ver);
                        etFp.setText(fp); etCookie.setText(ck);
                        setStatus(summary, 0xFF6FD6A8);
                        btnAuto.setEnabled(true);
                        toast("参数已自动填好");
                    });
                }
                @Override public void onError(String m) {
                    MgLog.e(RecordSyncActivity.this, "AUTO", "失败：" + m);
                    runOnUiThread(() -> { setStatus("自动获取失败：" + m, 0xFFFF8C8C); btnAuto.setEnabled(true); });
                }
            }).run();
        });

        root.addView(label("ADB 取数（推荐给崩铁，不用填上面任何参数）", 13, 0xFFEEF1F8));
        btnAdb = button("📡 抓抽卡链接取全量记录", true);
        root.addView(btnAdb);
        root.addView(label(
                "借 Shizuku 跑 logcat 抓游戏自己生成的 authkey 链接，再调官方 getGachaLog 拉全量明细。" +
                "不需要米游社 Cookie / DS 参数，适用原神、星穹铁道、绝区零。" +
                "取数前会提示你去游戏里打开一次「祈愿 / 跃迁 / 调频历史」页。",
                11, 0xFFA3ACC2));
        btnAdb.setOnClickListener(v -> startAdbFetch());

        return sc;
    }

    /** ADB 取数主流程，首屏与底部两个入口共用 */
    private void startAdbFetch() {
        if (!ShizukuShell.granted()) { toast(ShizukuShell.state()); return; }
        if (btnAdb != null) btnAdb.setEnabled(false);
        MgLog.i(this, "ADB", "点击「抓抽卡链接取全量记录」；Shizuku=" + ShizukuShell.state());
        new HoyoGachaFetch(new HoyoGachaFetch.Callback() {
            @Override public void onProgress(String m) { MgLog.i(RecordSyncActivity.this, "ADB", m); runOnUiThread(() -> setStatus(m, 0xFFF5C96B)); }
            @Override public void onNeedOpenGame(Runnable resume) {
                MgLog.i(RecordSyncActivity.this, "ADB", "提示用户去游戏打开历史记录页");
                runOnUiThread(() -> new AlertDialog.Builder(RecordSyncActivity.this)
                        .setTitle("去游戏里打开历史记录")
                        .setMessage("先切到游戏，打开「祈愿 / 跃迁 / 调频」的历史记录页并翻一页，让日志里出现抽卡链接；然后回到这里点「已打开，继续」。")
                        .setCancelable(false)
                        .setPositiveButton("已打开，继续", (d, w) -> resume.run())
                        .setNegativeButton("取消", (d, w) -> {
                            if (btnAdb != null) btnAdb.setEnabled(true);
                            setStatus("已取消取数", 0xFFA3ACC2);
                        })
                        .show());
            }
            @Override public void onDone(String json, String summary) {
                MgLog.i(RecordSyncActivity.this, "ADB", "完成 " + summary + " 字节=" + json.length());
                runOnUiThread(() -> { setStatus(summary, 0xFF6FD6A8); finishWith(json); });
            }
            @Override public void onError(String m) {
                MgLog.e(RecordSyncActivity.this, "ADB", "失败：" + m);
                runOnUiThread(() -> {
                    setStatus("ADB 取数失败：" + m + "（点「📋 诊断日志」可复制详情）", 0xFFFF8C8C);
                    if (btnAdb != null) btnAdb.setEnabled(true);
                });
            }
        }).run();
    }

    /** 本机诊断日志：可复制出来发我看，绝不上传 */
    private void showLogDialog() {
        String text = MgLog.read(this);
        TextView tv = new TextView(this);
        tv.setText(text); tv.setTextSize(10.5f);
        tv.setTextColor(0xFFEEF1F8);
        tv.setBackgroundColor(0xFF171A23);
        tv.setPadding(dp(10), dp(10), dp(10), dp(10));
        tv.setTextIsSelectable(true);
        ScrollView box = new ScrollView(this);
        box.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("诊断日志（只存本机）")
                .setView(box)
                .setPositiveButton("复制全部", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("mg-log", text));
                    toast("已复制，可粘贴发出来");
                })
                .setNeutralButton("清空", (d, w) -> { MgLog.clear(this); toast("日志已清空"); })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 已有登录态就别再打开落地页：www.miyoushe.com 是「下载APP v2.120.0」宣传页，压根没有登录表单 */
    private void openLoginDialog() {
        if (loginDialog != null && loginDialog.isShowing()) return;
        String existing = HoyoCookie.read();
        if (HoyoCookie.hasLoginToken(existing)) {
            MgLog.i(this, "LOGIN", "已有登录态，不重开登录页；keys=[" + MgLog.cookieKeys(existing) + "]");
            new AlertDialog.Builder(this)
                    .setTitle("已登录，别再登了")
                    .setMessage("当前 Cookie 已有 " + HoyoCookie.describe(existing)
                            + "。\n\n之前点「登录米游社」打开的是 www.miyoushe.com 官网下载页（图里那个「下载APP v2.120.0」），"
                            + "不是登录页，所以点进去当然登不上。\n\n"
                            + "现在可直接点「开始同步」用 v2 登录态试；参数不对点「② 自动获取参数」。"
                            + "重复登录只会触发风控。")
                    .setPositiveButton("仍要重新登录", (d, w) -> openLoginPage(HoyoConfig.LOGIN_URL))
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }
        openLoginPage(HoyoConfig.LOGIN_URL);
    }

    /** 整屏登录：WebView 占满剩余高度，页面自己能滚，不会被下面的控件裁掉 */
    @SuppressLint("SetJavaScriptEnabled")
    private void openLoginPage(String target) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFF0F1117);

        TextView title = label("米游社登录 · 完成后点底部读取登录态", 14, 0xFFEEF1F8);
        title.setPadding(dp(14), dp(12), dp(14), dp(8));
        box.addView(title);

        if (loginWeb == null) {
            loginWeb = new WebView(this);
        }
        WebSettings s = loginWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 默认 WebView UA 带 wv，米游社登录页容易只渲染半屏；用手机 Chrome UA
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        loginWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                MgLog.i(RecordSyncActivity.this, "LOGIN", "跳转 → " + url);
                return false;
            }
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                MgLog.i(RecordSyncActivity.this, "LOGIN", "开始加载 " + url);
            }
            @Override public void onPageFinished(WebView v, String url) {
                HoyoCookie.flush();
                String c = HoyoCookie.read();
                MgLog.i(RecordSyncActivity.this, "LOGIN", "加载完成 " + url
                        + " | Cookie keys=[" + MgLog.cookieKeys(c) + "] | " + HoyoCookie.describe(c));
                if (HoyoCookie.hasLoginToken(c)) setStatus("已检测到登录态（" + HoyoCookie.describe(c)
                        + "），点底部「读取登录态并关闭」", 0xFF6FD6A8);
            }
            @Override public void onReceivedError(WebView v, int code, String desc, String url) {
                MgLog.e(RecordSyncActivity.this, "LOGIN", "加载失败 code=" + code + " " + desc + " @ " + url);
            }
            @Override public void onReceivedHttpError(WebView v, android.webkit.WebResourceRequest req,
                                                      android.webkit.WebResourceResponse resp) {
                MgLog.w(RecordSyncActivity.this, "LOGIN", "HTTP " + resp.getStatusCode()
                        + " " + (req.getUrl() == null ? "" : req.getUrl().toString()));
            }
        });
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptThirdPartyCookies(loginWeb, true);
        box.addView(loginWeb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));   // weight 撑满剩余高度

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(10));
        Button bRead = button("🔑 读取登录态并关闭", true);
        bRead.setOnClickListener(v -> {
            MgLog.i(RecordSyncActivity.this, "LOGIN", "点击「读取登录态并关闭」");
            HoyoCookie.flush();
            readCookie();
            if (loginDialog != null) loginDialog.dismiss();
        });
        Button bClose = button("关闭", false);
        bClose.setOnClickListener(v -> { if (loginDialog != null) loginDialog.dismiss(); });
        row.addView(bRead, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f));
        row.addView(bClose, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(row);

        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        d.setOnDismissListener(x -> {
            // 不 destroy、不置空：保留登录会话，下次打开直接复用
            if (loginWeb != null && loginWeb.getParent() instanceof ViewGroup)
                ((ViewGroup) loginWeb.getParent()).removeView(loginWeb);
        });
        loginDialog = d;
        d.show();
        String ck = HoyoCookie.read();
        MgLog.i(this, "LOGIN", "打开整页登录；Cookie keys=[" + MgLog.cookieKeys(ck)
                + "] " + HoyoCookie.describe(ck) + " → " + target);
        loginWeb.loadUrl(target);
    }

    private void saveConfig() {
        HoyoConfig.save(this, etSalt.getText().toString(), etVersion.getText().toString(),
                etFp.getText().toString(), etCookie.getText().toString());
    }

    private void readCookie() {
        String cookie = HoyoCookie.read();
        MgLog.i(this, "COOKIE", "读取结果 keys=[" + MgLog.cookieKeys(cookie) + "] "
                + HoyoCookie.describe(cookie) + " 长度=" + cookie.length());
        if (!HoyoCookie.hasLoginToken(cookie)) {
            // 别把只有 _ga / _gid 的统计 Cookie 存进配置，否则后面一律报"没登录"
            setStatus("没读到登录态：" + HoyoCookie.describe(cookie)
                    + "。确认在整页里真的点完登录/验证，再点本按钮", 0xFFFF8C8C);
            toast("登录态没写进来，请在整页里完成登录");
            return;
        }
        etCookie.setText(cookie);
        // DEVICEFP 每次登录都会换，旧值留着会让养成计算器接口直接判登录失效。
        String fp = HoyoCookie.deviceFp(cookie);
        if (!fp.isEmpty() && !fp.equals(etFp.getText().toString().trim())) {
            etFp.setText(fp);
            MgLog.i(this, "COOKIE", "已从登录态更新 device_fp（DEVICEFP 发生变化）");
        }
        saveConfig();
        setStatus("登录态已存到本机：" + HoyoCookie.describe(cookie)
                + (fp.isEmpty() ? "（这份 Cookie 没有 DEVICEFP）" : " · device_fp 已同步")
                + "；建议再点一次「自动获取参数」实测 salt", 0xFF6FD6A8);
        toast("登录态已读取并存到本机，关掉整页也不会丢");
    }

    private void finishWith(String uigfJson) {
        if (done) return;
        done = true;
        // 复用已接好的收件箱通道：主页面 onResume / onPageFinished 会自动分片拉回并渲染
        Inbox.createChannel(this);
        Inbox.write(this, uigfJson);
        Inbox.notify(this, "绝区零战绩同步");
        toast("绝区零记录已接住，正在渲染");
        Intent i = new Intent(this, MoongazerActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    private void setStatus(String s, int color) {
        status.setText(s); status.setTextColor(color);
        MgLog.i(this, "STATUS", s);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onBackPressed() {
        if (loginDialog != null && loginDialog.isShowing()) {
            if (loginWeb != null && loginWeb.canGoBack()) { loginWeb.goBack(); return; }
            loginDialog.dismiss(); return;
        }
        super.onBackPressed();
    }
}
