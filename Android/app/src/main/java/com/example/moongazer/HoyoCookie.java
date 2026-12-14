package com.example.moongazer;

import android.webkit.CookieManager;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 米游社登录态统一读取口。
 *
 * 之前 RecordSyncActivity 和 HoyoAutoConfig 各写一份 hosts / token 判定，
 * 结果登录页拿到的 Cookie 在「读取登录态」里认、在「自动获取参数」里不认。
 * 这里收敛成一处：先 flush 让 WebView 的会话 Cookie 落盘，再跨常见域名取全串去重。
 */
final class HoyoCookie {

    /** 登录可能落在这些域上，缺一个就会出现「明明登录了却说没登录」 */
    private static final String[] HOSTS = {
        "https://user.mihoyo.com",
        "https://api-takumi.mihoyo.com",
        "https://api-takumi-record.mihoyo.com",
        "https://api-takumi.miyoushe.com",
        "https://bbs.mihoyo.com",
        "https://www.miyoushe.com",
        "https://webstatic.mihoyo.com",
        "https://www.mihoyo.com",
        "https://.mihoyo.com"
    };

    /** Web 登录通常给这些；stoken 需要 login_ticket 再换一次，Web 登录页不一定有 */
    private static final String[] TOKENS = {
        "stoken", "ltoken", "cookie_token", "login_ticket", "cookie_token_v2", "ltoken_v2"
    };

    private HoyoCookie() {}

    /** flush 是异步的，但内存态已同步；多读一次能挡住「刚登录完立刻点读取」的空窗 */
    static void flush() {
        try { CookieManager.getInstance().flush(); } catch (Throwable ignored) {}
    }

    static String read() {
        flush();
        CookieManager cm = CookieManager.getInstance();
        Set<String> seen = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (String h : HOSTS) {
            String c;
            try { c = cm.getCookie(h); } catch (Throwable ignored) { continue; }
            if (c == null) continue;
            for (String part : c.split(";")) {
                String kv = part.trim();
                if (kv.isEmpty()) continue;
                String key = kv.split("=")[0];
                if (seen.add(key)) sb.append(kv).append("; ");
            }
        }
        return sb.toString().trim();
    }

    /**
     * v2 登录态归一化：米游社现在的 Web 登录发的是 cookie_token_v2 / ltoken_v2 /
     * ltmid_v2 / account_id_v2 这一套，而 getUserGameRolesByCookie 等老接口认的是
     * cookie_token / ltoken / ltuid / account_id。
     * 这里追加标准别名（不删原名），让两种接口都能吃同一份 Cookie。
     */
    static String effective(String cookie) {
        if (cookie == null || cookie.isEmpty()) return "";
        java.util.LinkedHashMap<String, String> kv = new java.util.LinkedHashMap<>();
        for (String part : cookie.split(";")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            int i = s.indexOf('=');
            if (i > 0) kv.putIfAbsent(s.substring(0, i), s.substring(i + 1));
        }
        alias(kv, "cookie_token_v2", "cookie_token");
        alias(kv, "ltoken_v2", "ltoken");
        alias(kv, "ltmid_v2", "ltuid");
        alias(kv, "account_mid_v2", "ltuid");
        alias(kv, "account_id_v2", "account_id");
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : kv.entrySet())
            sb.append(e.getKey()).append('=').append(e.getValue()).append("; ");
        return sb.toString().trim();
    }

    private static void alias(java.util.LinkedHashMap<String, String> kv, String from, String to) {
        String v = kv.get(from);
        if (v != null && !v.isEmpty() && !kv.containsKey(to)) kv.put(to, v);
    }

    static String deviceFp(String cookie) {
        if (cookie == null) return "";
        for (String part : cookie.split(";")) {
            String kv = part.trim();
            if (kv.toLowerCase().startsWith("devicefp=")) return kv.substring(kv.indexOf('=') + 1);
        }
        return "";
    }

    /** 是不是「真的登录过」，而不是只有 _ga / _gid 这类统计 Cookie */
    static boolean hasLoginToken(String cookie) {
        if (cookie == null || cookie.isEmpty()) return false;
        String s = cookie.toLowerCase();
        for (String t : TOKENS) if (s.contains(t + "=")) return true;
        return false;
    }

    static boolean hasStoken(String cookie) {
        return cookie != null && cookie.toLowerCase().contains("stoken=");
    }

    /** 给 UI 看的诊断串，别让用户只看到「没登录」三个字 */
    static String describe(String cookie) {
        if (cookie == null || cookie.isEmpty()) return "Cookie 完全是空的";
        if (!hasLoginToken(cookie)) return "只读到统计类 Cookie，登录没真正写进来";
        return hasStoken(cookie) ? "含 stoken，登录态完整" : "有 Web 登录态，但没有 stoken";
    }
}
