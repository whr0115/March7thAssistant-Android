package com.example.moongazer;

import android.content.Context;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.security.MessageDigest;

/**
 * 通过 Shizuku 的 shell 身份，把同步页上原本要手填的参数自动取出来。
 *
 * 对应截图里那三项：
 *   DS 签名 salt          ← 米游社 base.apk 的 dex 常量池里扫候选，再用真实请求验证
 *   x-rpc-app_version    ← dumpsys package 的 versionName（与 APK 同版本）
 *   x-rpc-device_fp      ← WebView 登录态里的 DEVICEFP（截图里本来就有）
 * 另外登录态 Cookie 也一并从 CookieManager 读，不再需要复制粘贴。
 *
 * 这些值是米游社客户端的版本相关常量，会随版本变；做成"每次自动探测 + 实测验证 +
 * 缓存到本机"，就是为了不再由用户去网上翻现成参数、也不用重编译 APK。
 */
final class HoyoAutoConfig {

    interface Callback {
        void onProgress(String msg);
        void onDone(String summary, String salt, String version, String fp, String cookie);
        void onError(String msg);
    }

    private final Context ctx;
    private final Callback cb;
    private String version = "", fp = "", cookie = "", apkPath = "";
    private final List<String> candidates = new ArrayList<>();

    HoyoAutoConfig(Context c, Callback callback) { ctx = c; cb = callback; }

    private void p(String s) { MgLog.i(ctx, "AUTO", s); cb.onProgress(s); }

    void run() {
        MgLog.i(ctx, "AUTO", "=== 点「② 自动获取参数」 === Shizuku=" + ShizukuShell.state());
        if (!ShizukuShell.installed()) { MgLog.e(ctx, "AUTO", "未安装：" + ShizukuShell.state()); cb.onError(ShizukuShell.state()); return; }
        if (!ShizukuShell.granted()) { MgLog.e(ctx, "AUTO", "未授权：" + ShizukuShell.state()); cb.onError(ShizukuShell.state()); return; }
        new Thread(this::work, "mg-auto-config").start();
    }

    private void work() {
        String step = "读取登录态";
        MgLog.i(ctx, "AUTO", "工作线程启动");
        final List<String> problems = new ArrayList<>();
        try {
            readCookieAndFp();

            step = "读取米游社客户端版本";
            p("读取米游社客户端版本…");
            ShizukuShell.ResultHolder vh = new ShizukuShell.ResultHolder();
            MgLog.i(ctx, "AUTO", "执行 dumpsys package " + HoyoConfig.MYS_PACKAGE);
            syncRun(vh, "dumpsys", "package", HoyoConfig.MYS_PACKAGE);
            MgLog.i(ctx, "AUTO", "dumpsys 结果 err=" + vh.err + " 输出长度="
                    + (vh.out == null ? -1 : vh.out.length()));
            version = pickVersion(vh.out);
            MgLog.i(ctx, "AUTO", "解析到 versionName=" + (version.isEmpty() ? "空" : version));
            if (vh.err != null) problems.add("version：" + vh.err);
            else if (version.isEmpty()) problems.add("version：dumpsys 里没有 versionName（米游社可能未安装）");

            step = "定位米游社安装包";
            p("定位米游社安装包…");
            ShizukuShell.ResultHolder ph = new ShizukuShell.ResultHolder();
            MgLog.i(ctx, "AUTO", "执行 pm path " + HoyoConfig.MYS_PACKAGE);
            syncRun(ph, "pm", "path", HoyoConfig.MYS_PACKAGE);
            MgLog.i(ctx, "AUTO", "pm path 结果 err=" + ph.err + " 输出=[" 
                    + (ph.out == null ? "" : ph.out.trim().replace('\n', ' ')) + "]");
            apkPath = pickApkPath(ph.out);
            MgLog.i(ctx, "AUTO", "选定 APK 路径=" + (apkPath.isEmpty() ? "空" : apkPath));
            if (ph.err != null) problems.add("pm path：" + ph.err);
            if (apkPath.isEmpty()) {
                finish("没找到米游社 APK，扫不了 salt。"
                        + "确认手机上装了米游社 App；或直接用「📡 抓抽卡链接取全量记录」，那条不需要 salt。", problems);
                return;
            }

            step = "扫描安装包内的 DS 签名常量";
            p("扫描安装包内的 DS 签名常量（不落临时文件）…");
            candidates.addAll(scanApk(apkPath));
            MgLog.i(ctx, "AUTO", "扫到 " + candidates.size() + " 个形态合格候选"
                    + (candidates.isEmpty() ? "" : "，首个前4位=" + candidates.get(0).substring(0, 4) + "…"));
            if (candidates.isEmpty()) {
                finish("安装包里没扫到 32 位候选 salt（客户端可能加固或改了存放方式）。"
                        + "不想折腾参数就用「📡 抓抽卡链接取全量记录」。", problems);
                return;
            }

            // 实测统一放到 finish()：扫 APK 这半分钟里用户常才登录完，
            // 只有落盘前那一瞬的 (cookie, app_version, device_fp) 才是同一套上下文。
            finish("", problems);
        } catch (Throwable t) {
            String m = t.getMessage() == null ? t.toString() : t.getMessage();
            MgLog.e(ctx, "AUTO", "异常 step=" + step + " " + m);
            if (m.length() > 220) m = m.substring(0, 220);
            cb.onError("自动获取失败（" + step + "）：" + m
                    + "\n\n排查：Shizuku 是否已启动并授权、米游社 App 是否已装、开发者选项「USB 调试（安全设置）」是否开启。"
                    + "\n不想折腾参数：直接用「📡 抓抽卡链接取全量记录」，三游戏都不需要 salt / Cookie / 指纹。");
        }
    }

    private void finish(String note, List<String> problems) {
        // 扫 APK 要 30 秒以上，登录常在这期间才完成；落盘前再读一次，
        // 否则会把「登录前的空 fp / 空 cookie」写回配置，战绩接口随后一律报登录失效。
        readCookieAndFp();
        // 关键：salt 实测必须在登录态 / 指纹 / 版本都到齐之后，且用同一时刻的值。
        // 以前在扫描结束就实测（那时 Cookie 还是空的），把首个候选 IZPg… 当"已填"落盘，
        // 版本号却是真实客户端版本，三者不同源，请求就不像米游社 → 触发风控。
        String verified = null;
        if (!candidates.isEmpty() && HoyoCookie.hasLoginToken(cookie)) {
            p("登录态就绪，实测候选 salt…");
            verified = verifySalt();
            MgLog.i(ctx, "AUTO", "落盘前实测=" + (verified == null ? "无候选通过" : "通过"));
            if (verified != null) { candidates.clear(); candidates.add(verified); }
            else candidates.clear();
            note = verified != null
                    ? "已用当前登录态、当前 device_fp 与 app_version 实测通过 salt ✅"
                    : "候选 salt 全部实测未通过，已清空（不会拿类名或未验证候选当盐）。"
                    + "确认米游社已登录、版本与 salt 对应；或直接走「📡 抓抽卡链接取全量记录」。";
        } else if (!candidates.isEmpty()) {
            candidates.clear();
            note = "还没读到米游社登录态，本次不写入未实测的 salt。先点「🌐 登录米游社（整页）」→"
                    + "「读取登录态并关闭」，再点一次「② 自动获取参数」实测并落盘。";
        }
        String saved = HoyoConfig.salt(ctx);
        String salt = fallbackSalt(saved, verified);
        if (version.isEmpty()) version = HoyoConfig.appVersion(ctx);
        if (fp.isEmpty()) fp = HoyoConfig.deviceFp(ctx);
        if (!HoyoCookie.hasLoginToken(cookie)) cookie = HoyoConfig.cookie(ctx);
        HoyoConfig.save(ctx, salt, version, fp, cookie);
        MgLog.i(ctx, "AUTO", "落盘：salt形态=" + HoyoConfig.looksLikeSalt(salt)
                + " ver=" + version + " fp=" + (fp.isEmpty() ? "空" : "有")
                + " cookieKeys=[" + MgLog.cookieKeys(cookie) + "] " + HoyoCookie.describe(cookie));
        String miss = HoyoConfig.missing(ctx);
        String summary = "自动填好了：app_version=" + (version.isEmpty() ? "未取到" : version)
                + " · device_fp=" + (fp.isEmpty() ? "未取到" : fp)
                + " · salt=" + (salt.isEmpty() ? "未取到" : "已填")
                + "\n" + note;
        if (!problems.isEmpty()) summary += "\n\n各步提示：\n· " + String.join("\n· ", problems);
        if (!miss.isEmpty()) summary += "\n\n仍缺：\n" + miss.trim();
        cb.onDone(summary, salt, version, fp, cookie);
    }

    /** 没登录态就别动旧配置；有登录态但候选全没实测通过，就把不靠谱的 salt 清掉。 */
    private String fallbackSalt(String saved, String verified) {
        if (!candidates.isEmpty()) return candidates.get(0);
        if (verified != null) return verified;
        if (HoyoCookie.hasLoginToken(cookie)) return "";
        return HoyoConfig.looksLikeSalt(saved) ? saved : "";
    }

    /** 从 WebView 登录态里拿 Cookie 全串，并抽 DEVICEFP 当 x-rpc-device_fp */
    private void readCookieAndFp() {
        String fresh = HoyoCookie.read();
        // 刚在整页里登录完、还没点「读取登录态」也能直接用
        cookie = HoyoCookie.hasLoginToken(fresh) ? fresh : HoyoConfig.cookie(ctx);
        fp = HoyoCookie.deviceFp(cookie);
        if (fp.isEmpty()) fp = HoyoConfig.deviceFp(ctx);
        p(HoyoCookie.hasLoginToken(cookie)
                ? ("登录态：" + HoyoCookie.describe(cookie) + (fp.isEmpty() ? "，但没有 DEVICEFP" : "，device_fp 已取到"))
                : "没读到登录态（" + HoyoCookie.describe(cookie) + "），只自动填版本与 salt");
    }

    private static boolean hasLoginCookie(String c) { return HoyoCookie.hasLoginToken(c); }

    /** 同步跑一条 shell 命令（已在后台线程里） */
    private static void syncRun(ShizukuShell.ResultHolder h, String... cmd) {
        final Object lock = new Object();
        ShizukuShell.run(new ShizukuShell.Result() {
            @Override public void onOk(String out) { synchronized (lock) { h.out = out; h.err = null; lock.notifyAll(); } }
            @Override public void onFail(String m) { synchronized (lock) { h.out = ""; h.err = m; lock.notifyAll(); } }
        }, cmd);
        synchronized (lock) {
            if (h.out == null && h.err == null) {
                try { lock.wait(25000); } catch (InterruptedException ignored) {}
            }
            if (h.out == null && h.err == null) h.err = "shell 超时（25 秒无输出）";
        }
    }

    /** 借 shell 以流的方式读 APK，边读边解压 dex 扫候选；不落临时文件、不整体缓存 */
    private List<String> scanApk(String path) throws Exception {
        final Process proc = ShizukuShell.openProcess("cat", path);
        try {
            return saltCandidates(new BufferedInputStream(proc.getInputStream(), 65536));
        } finally {
            try { proc.destroy(); } catch (Throwable ignored) {}
        }
    }

    static String pickVersion(String dump) {
        if (dump == null) return "";
        Matcher m = Pattern.compile("versionName=([^\\s]+)").matcher(dump);
        return m.find() ? m.group(1) : "";
    }

    static String pickApkPath(String out) {
        if (out == null) return "";
        String fallback = "";
        for (String line : out.split("\\r?\\n")) {
            String s = line.trim().replaceFirst("^package:", "");
            if (!s.endsWith(".apk")) continue;
            if (s.endsWith("base.apk")) return s;      // dex 通常在 base.apk
            if (fallback.isEmpty()) fallback = s;      // split apk 也别空手而归
        }
        return fallback;
    }

    /**
     * 从 APK 里解压 classes*.dex，流式扫 [A-Za-z0-9]{32} 候选。
     * APK 中 dex 是 deflate 压缩的，直接扫原始字节什么都扫不到，必须先解压。
     * 不解析 dex 结构，只做形态启发式（HoyoConfig.looksLikeSalt），再用真实请求定夺。
     */
    static List<String> saltCandidates(InputStream raw) throws Exception {
        Set<String> out = new LinkedHashSet<>();
        ZipInputStream zis = new ZipInputStream(raw);
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String n = e.getName();
                if (n.startsWith("classes") && n.endsWith(".dex")) scanStream(zis, out);
                zis.closeEntry();
                if (out.size() >= 80) break;
            }
        } finally { try { zis.close(); } catch (Exception ignored) {} }
        List<String> list = new ArrayList<>(out);
        list.sort((a, b) -> Integer.compare(score(b), score(a)));
        return list.subList(0, Math.min(40, list.size()));
    }

    /** 兼容字节数组入口（本地自测用） */
    static List<String> saltCandidates(byte[] apk) throws Exception {
        return saltCandidates(new ByteArrayInputStream(apk));
    }

    private static void scanStream(InputStream in, Set<String> out) throws Exception {
        StringBuilder run = new StringBuilder();
        byte[] b = new byte[65536];
        int k;
        while ((k = in.read(b)) > 0) {
            for (int i = 0; i < k; i++) {
                int c = b[i] & 0xff;
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
                if (ok) {
                    if (run.length() <= 40) run.append((char) c);
                    else run.setLength(41);       // 超长串标记，避免误判成 32
                } else {
                    if (run.length() == 32) {
                        String v = run.toString();
                        if (HoyoConfig.looksLikeSalt(v)) out.add(v);
                    }
                    run.setLength(0);
                }
                if (out.size() >= 80) return;
            }
        }
    }

    private static String md5Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"));
            StringBuilder h = new StringBuilder();
            for (byte b : d) h.append(String.format("%02x", b & 0xff));
            return h.toString();
        } catch (Exception e) { return ""; }
    }

    private static int score(String s) {
        // 含数字的略靠前（部分版本 salt 带数字），但形态判据已挡掉类名/哈希
        return s.matches(".*[0-9].*") ? 1 : 0;
    }

    /** 用候选 salt 打一次角色查询，retcode=0 即签名正确 */
    private String verifySalt() {
        if (!HoyoCookie.hasLoginToken(cookie)) {
            MgLog.w(ctx, "AUTO", "跳过实测：无登录 token（keys=[" + MgLog.cookieKeys(cookie) + "]）");
            return null;   // 没登录态，实测无意义
        }
        MgLog.i(ctx, "AUTO", "开始实测，Cookie keys=[" + MgLog.cookieKeys(cookie) + "] " + HoyoCookie.describe(cookie));
        for (int i = 0; i < Math.min(candidates.size(), 12); i++) {
            String s = candidates.get(i);
            try {
                String body = probe(HoyoConfig.URL_ROLES_BASE + "?game_biz=nap_cn", s);
                JSONObject o = new JSONObject(body);
                int ret = o.optInt("retcode", -999);
                MgLog.i(ctx, "AUTO", "候选#" + (i + 1) + " 前4位=" + s.substring(0, 4)
                        + "… retcode=" + ret + " msg=" + o.optString("message", ""));
                if (ret == 0 || ret == 1016) return s;   // 1016=签名已过，只是没绑角色
                if (ret == -10001 || ret == 10001) {
                    MgLog.w(ctx, "AUTO", "登录态问题，换 salt 无用，停止实测"); return null;
                }
            } catch (Exception e) {
                MgLog.w(ctx, "AUTO", "候选#" + (i + 1) + " 请求异常 " + e);
            }
            try { Thread.sleep(250); } catch (InterruptedException ignored) {}
        }
        return null;
    }

    private String probe(String url, String salt) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(10000); c.setReadTimeout(12000);
        c.setRequestProperty("Cookie", HoyoCookie.effective(cookie));
        c.setRequestProperty("x-rpc-app_version", version);
        c.setRequestProperty("x-rpc-client_type", String.valueOf(HoyoConfig.CLIENT_TYPE));
        // 实测 salt 也必须用同一套设备上下文：DEVICEFP 与由它派生的 device_id 一起发，
        // 否则实测过了、真正打战绩接口时却因指纹不一致重新触发风控。
        if (!fp.isEmpty()) {
            c.setRequestProperty("x-rpc-device_fp", fp);
            c.setRequestProperty("x-rpc-device_id", md5Hex(fp));
        }
        c.setRequestProperty("x-rpc-language", "zh-cn");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("X-Requested-With", HoyoConfig.MYS_PACKAGE);
        long t = System.currentTimeMillis() / 1000;
        c.setRequestProperty("DS", HoyoRecordSync.ds(salt, t, String.valueOf(100000 + (t * 31) % 100000)));
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 "
                + "Chrome/120 Mobile Safari/537.36 miHoYoBBS/" + version);
        c.setRequestProperty("Referer", "https://webstatic.mihoyo.com/");
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = r.readLine()) != null) sb.append(l);
            r.close();
            return sb.toString();
        } finally { c.disconnect(); }
    }
}
