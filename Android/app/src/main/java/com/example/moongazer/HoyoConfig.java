package com.example.moongazer;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 米游社战绩接口的可变参数。
 *
 * 这些值随米游社客户端版本变化 —— 这正是 HoYoGet 停更后失效的地方：
 * 接口没被"专门封杀"，是 salt / app_version / DS 签名 / 设备指纹不再匹配。
 * 所以这里刻意不写死任何 salt：由使用者从自己信任的来源填入，失效时改一处即可，
 * 不必重新编译 APK。参数为空时同步入口会明确提示，不会假装请求成功。
 */
final class HoyoConfig {
    private static final String PREF = "hoyo-config";

    static final String URL_ROLES_BASE =
            "https://api-takumi.mihoyo.com/binding/api/getUserGameRolesByCookie";
    /** 通过 SToken 换 Auth Key B（auth_appid=webview_gacha），原神可用 */
    static final String URL_GEN_AUTHKEY =
            "https://api-takumi.miyoushe.com/binding/api/genAuthKey";
    /** 米游社一键同步支持的游戏；星铁官方接口只有汇总，见 HoyoRecordSync */
    static final String[][] MYS_GAMES = {
        {"hk4e_cn", "原神"}, {"hkrpg_cn", "星穹铁道"}, {"nap_cn", "绝区零"}
    };
    static final String URL_GACHA_RECORD =
            "https://api-takumi-record.mihoyo.com/event/game_record_zzz/api/zzz/gacha_record";
    static final String LOGIN_URL =
            "https://user.mihoyo.com/#/login";

    // UIGF 文档：gacha_record / genAuthKey 用 LK2 salt + DS1
    static final int CLIENT_TYPE = 5;       // x-rpc-client_type
    static final String GAME_BIZ = "nap_cn";
    // 绝区零官方 API 的六个频道；UIGF v4.2 标准只列了前四个
    static final String[] GACHA_TYPES = {"1", "2", "3", "5", "102", "103"};

    // ---- ADB / Shizuku 取数与自动填参 ----
    static final String MYS_PACKAGE = "com.mihoyo.hyperion";   // 米游社
    /** 按 game_biz 选官方抽卡记录端点；authkey 由 logcat 抓到的链接里带 */
    static final String[][] GACHA_ENDPOINTS = {
        {"hk4e_cn",  "https://public-operation-hk4e.mihoyo.com/gacha_info/api/getGachaLog"},
        {"hkrpg_cn", "https://api-takumi.mihoyo.com/common/gacha_record/api/getGachaLog"},
        {"nap_cn",   "https://public-operation-nap.mihoyo.com/common/gacha_record/api/getGachaLog"}
    };
    /** 各游戏分页轮询的卡池；绝区零官方 API 用 2001/3001/5001 这类 real_gacha_type */
    static final String[][] ADB_POOLS = {
        {"hk4e_cn",  "100,200,301,302,400,500"},
        {"hkrpg_cn", "1,2,11,12"},
        {"nap_cn",   "1,2,3,5,102,103"}
    };

    private HoyoConfig() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static String salt(Context c) { return p(c).getString("salt", "").trim(); }
    static String appVersion(Context c) { return p(c).getString("app_version", "").trim(); }
    static String deviceFp(Context c) { return p(c).getString("device_fp", "").trim(); }
    /** 登录态 Cookie 串：stoken / ltuid / ltoken / cookie_token 等，原样作为 Cookie 头发送 */
    static String cookie(Context c) { return p(c).getString("cookie", "").trim(); }

    static void save(Context c, String salt, String appVersion, String deviceFp, String cookie) {
        p(c).edit()
                .putString("salt", salt == null ? "" : salt.trim())
                .putString("app_version", appVersion == null ? "" : appVersion.trim())
                .putString("device_fp", deviceFp == null ? "" : deviceFp.trim())
                .putString("cookie", cookie == null ? "" : cookie.trim())
                .apply();
    }

    /** 常见 Android/Java 类名片段：32 位随机 salt 不会含这些可读单词 */
    private static final String[] CLASS_WORDS = {
        "Impl", "Configuration", "Content", "Activity", "Manager", "Provider",
        "Service", "Fragment", "Application", "Context", "Listener", "Adapter",
        "Callback", "Builder", "Factory", "Helper", "Utils", "Client", "Handler",
        "Receiver", "Receive", "Preference", "Resource", "Drawable", "Inflater",
        "Compat", "Delegate", "Observer", "Registry", "Controller", "Repository",
        "ViewModel", "Lifecycle", "Intent", "Bundle", "Parcel", "Thread", "Task"
    };

    /**
     * 32 位随机盐的形态判据。
     * 之前「必须含数字」既排除了真盐（有的 32 位盐全是字母），
     * 又放进了 7ReceiveContentConfigurationImpl 这种类名 —— 那不是 salt。
     */
    static boolean looksLikeSalt(String s) {
        if (s == null || s.length() != 32 || !s.matches("[A-Za-z0-9]{32}")) return false;
        boolean upper = false, lower = false;
        int switches = 0, runLower = 0, maxRunLower = 0;
        char prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean cu = c >= 'A' && c <= 'Z', cl = c >= 'a' && c <= 'z';
            if (cu) { upper = true; runLower = 0; }
            else if (cl) { lower = true; runLower++; maxRunLower = Math.max(maxRunLower, runLower); }
            else if (c >= '0' && c <= '9') runLower = 0;   // 数字打断连续小写
            else return false;
            if (i > 0) {
                boolean pu = prev >= 'A' && prev <= 'Z', pl = prev >= 'a' && prev <= 'z';
                if ((cu && pl) || (cl && pu)) switches++;
            }
            prev = c;
        }
        if (!upper || !lower) return false;
        if (maxRunLower >= 5) return false;      // 类名里常有 5+ 连续小写
        if (switches < 6) return false;          // 真盐大小写交替频繁
        for (String w : CLASS_WORDS) if (s.contains(w)) return false;
        return !s.matches("[0-9a-fA-F]+");       // 纯 hex 多半是哈希
    }

    /** 缺哪些必填项就列出来，供 UI 直接显示 */
    static String missing(Context c) {
        StringBuilder sb = new StringBuilder();
        if (!HoyoCookie.hasLoginToken(cookie(c)))
            sb.append("· 米游社登录态 Cookie（点「🌐 登录米游社（整页）」登录后读取）\n");
        if (!looksLikeSalt(salt(c))) sb.append("· DS 签名 salt（32 位大小写随机串，类名不是 salt）\n");
        if (appVersion(c).isEmpty()) sb.append("· x-rpc-app_version（要与 salt 同版本）\n");
        if (deviceFp(c).isEmpty()) sb.append("· x-rpc-device_fp 设备指纹\n");
        return sb.toString();
    }
}
