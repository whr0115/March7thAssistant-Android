package com.example.moongazer;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 米游社战绩接口 → UIGF v4 nap 分区。
 *
 * 链路：登录态 Cookie → 查 nap_cn 角色(uid/region) → 逐频道分页拉 gacha_record
 *      → 映射成 UIGF 标准字段 → 组装 JSON → 交回 Inbox（复用已有的分片渲染通道）。
 *
 * 全程只请求米哈游官方域名，Cookie 只留在 App 私有 SharedPreferences 里，不上传任何第三方。
 * DS 是米游社接口的一代动态签名：t,r,MD5("salt="+salt+"&t="+t+"&r="+r)。
 */
final class HoyoRecordSync {

    interface Callback {
        void onProgress(String msg);
        void onDone(String uigfJson);
        void onError(String msg);
    }

    private final Context ctx;
    private final String salt, appVersion, deviceFp, cookie;
    private final Callback cb;
    private final String gameBiz;

    HoyoRecordSync(Context c, Callback callback) { this(c, "nap_cn", callback); }

    HoyoRecordSync(Context c, String gameBiz, Callback callback) {
        ctx = c; cb = callback; this.gameBiz = gameBiz;
        salt = HoyoConfig.salt(c);
        appVersion = HoyoConfig.appVersion(c);
        deviceFp = HoyoConfig.deviceFp(c);
        cookie = HoyoCookie.effective(HoyoConfig.cookie(c));
    }

    private void progress(String s) { cb.onProgress(s); }

    /** 一代 DS：t,r,check；check = MD5("salt="+salt+"&t="+t+"&r="+r) */
    static String ds(String salt, long t, String r) {
        String raw = "salt=" + salt + "&t=" + t + "&r=" + r;
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(raw.getBytes("UTF-8"));
            StringBuilder h = new StringBuilder();
            for (byte b : d) h.append(String.format("%02x", b & 0xff));
            return t + "," + r + "," + h;
        } catch (Exception e) { throw new RuntimeException("DS 计算失败", e); }
    }

    private String random6(long t) {
        // 米游社二代 DS 常用 [100000,200000)；一代只要求 6 位随机，这里沿用同区间
        return String.valueOf(100000 + (t * 31 + (long)(Math.random() * 100000)) % 100000);
    }

    private String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Cookie", cookie);
        c.setRequestProperty("x-rpc-app_version", appVersion);
        c.setRequestProperty("x-rpc-client_type", String.valueOf(HoyoConfig.CLIENT_TYPE));
        if (!deviceFp.isEmpty()) c.setRequestProperty("x-rpc-device_fp", deviceFp);
        long t = System.currentTimeMillis() / 1000;
        c.setRequestProperty("DS", ds(salt, t, random6(t)));
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        c.setRequestProperty("Referer", "https://webstatic.mihoyo.com/");
        try {
            int code = c.getResponseCode();
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    code >= 400 ? c.getErrorStream() : c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            if (code != 200) throw new Exception("HTTP " + code + "：" + abbrev(sb.toString()));
            return sb.toString();
        } finally { c.disconnect(); }
    }

    private static String abbrev(String s) {
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    private JSONObject dataOf(String body, String where) throws Exception {
        JSONObject o = new JSONObject(body);
        int ret = o.optInt("retcode", -999);
        MgLog.i(ctx, "SYNC", where + " retcode=" + ret + " msg=" + o.optString("message", "")
                + " bodyLen=" + body.length());
        if (ret != 0) {
            throw new Exception(where + " 返回 retcode=" + ret + "：" + o.optString("message", "无说明")
                    + checkHint(ret));
        }
        JSONObject d = o.optJSONObject("data");
        if (d == null) throw new Exception(where + " 没有 data 字段（接口可能已变更）");
        return d;
    }

    private static String checkHint(int ret) {
        if (ret == 1002) return "\n（请求体字段不正确：检查 game_biz / uid / region）";
        if (ret == 1016) return "\n（该游戏账号未绑定到当前 Cookie 对应的米游社账号）";
        if (ret == 10001 || ret == -10001) return "\n（登录态失效，回登录页重新登录一次）";
        if (ret == 1034 || ret == 10041) return "\n（触发风控/设备验证：DS salt、app_version 或 device_fp 与当前版本不匹配）";
        return "";
    }

    /** 查当前 Cookie 下的绝区零国服角色 */
    private JSONObject[] findRole() throws Exception {
        progress("正在查询米游社绑定的绝区零角色…");
        JSONObject d = dataOf(get(HoyoConfig.URL_ROLES_BASE + "?game_biz=" + gameBiz), "角色查询");
        JSONArray list = d.optJSONArray("list");
        if (list == null || list.length() == 0) {
            throw new Exception("这个米游社账号下没有绑定绝区零国服角色");
        }
        // 多角色时先取第一个，并把数量告诉调用方
        JSONObject role = list.getJSONObject(0);
        JSONObject out = new JSONObject();
        out.put("uid", role.optString("game_uid"));
        out.put("region", role.optString("region"));
        out.put("count", list.length());
        return new JSONObject[]{out};
    }

    /** 单频道分页：gacha_item_list + has_more + end_id */
    private JSONArray fetchPool(String uid, String region, String type) throws Exception {
        JSONArray all = new JSONArray();
        String endId = "";
        int page = 0;
        while (page++ < 200) {
            String url = HoyoConfig.URL_GACHA_RECORD
                    + "?uid=" + uid + "&region=" + region + "&gacha_type=" + type
                    + (endId.isEmpty() ? "" : "&end_id=" + endId);
            JSONObject d = dataOf(get(url), "频道 " + type + " 第 " + page + " 页");
            JSONArray items = d.optJSONArray("gacha_item_list");
            if (items == null) break;
            for (int i = 0; i < items.length(); i++) all.put(items.get(i));
            String last = items.length() > 0
                    ? items.getJSONObject(items.length() - 1).optString("id", "") : "";
            if (last.isEmpty() || last.equals(endId)) break;
            endId = last;
            if (!d.optBoolean("has_more", false)) break;
        }
        return all;
    }

    // 战绩接口用 S/A/B，getGachaLog 用 5/4/3，统一成 UIGF rank_type
    private static String rankOf(String rarity) {
        if (rarity == null) return "3";
        switch (rarity.trim().toUpperCase()) {
            case "S": case "5": return "5";
            case "A": case "4": return "4";
            case "B": case "3": return "3";
            default: return "3";
        }
    }

    private static String typeOf(String t) {
        if (t == null) return "";
        if (t.contains("AVATAR")) return "代理人";
        if (t.contains("WEAPON")) return "音擎";
        if (t.contains("BANGBOO")) return "邦布";
        return t;
    }

    /** UIGF 要求 time 为 "YYYY-MM-DD HH:MM:SS" 原样字符串，不转 Date */
    private static String normTime(String s) {
        if (s == null) return "";
        String t = s.trim().replace('T', ' ');
        if (t.length() == 16) t += ":00";
        if (t.length() > 19) t = t.substring(0, 19);
        return t;
    }

    /**
     * 绝区零战绩接口的 date 不是字符串，而是
     * {"year":2026,"month":1,"day":21,"hour":15,"minute":29,"second":44}。
     * 旧版用 optString 拿它，org.json 会把对象转成 JSON 文本，再被 normTime 截成前 19 字符，
     * 界面上那串乱码就是这么来的，而且排序 / 月度 / 保底全废。
     * 字段本身已是 UTC+8 语义，逐位拼接即可，不做时区换算。
     */
    private static String dateOf(JSONObject r) {
        JSONObject d = r.optJSONObject("date");
        if (d != null && d.optInt("year", 0) > 0) {
            return String.format(java.util.Locale.CHINA, "%04d-%02d-%02d %02d:%02d:%02d",
                    d.optInt("year", 0), d.optInt("month", 1), d.optInt("day", 1),
                    d.optInt("hour", 0), d.optInt("minute", 0), d.optInt("second", 0));
        }
        return normTime(r.optString("date", r.optString("time", "")));
    }

    /** 组装 UIGF v4：info.version + nap[].list */
    static String buildUigf(String gameBiz, String uid, JSONArray list) throws Exception {
        JSONObject info = new JSONObject();
        info.put("version", "v4.0");
        info.put("export_timestamp", System.currentTimeMillis() / 1000);
        info.put("export_app", "星历");
        info.put("export_app_version", "1.0.0");

        JSONObject acc = new JSONObject();
        acc.put("uid", uid);
        acc.put("timezone", 8);
        acc.put("lang", "zh-cn");

        JSONArray items = new JSONArray();
        // 按 id 去重，避免分页边界重复
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.getJSONObject(i);
            String id = r.optString("id", "");
            if (id.isEmpty() || !seen.add(id)) continue;
            JSONObject o = new JSONObject();
            o.put("gacha_type", r.optString("gacha_type", ""));
            o.put("item_id", r.optString("item_id", ""));
            o.put("time", dateOf(r));
            o.put("id", id);
            o.put("name", r.optString("item_name", r.optString("name", "")));
            o.put("item_type", typeOf(r.optString("item_type", "")));
            o.put("rank_type", rankOf(r.optString("rarity", r.optString("rank_type", ""))));
            o.put("count", "1");
            items.put(o);
        }
        acc.put("list", items);

        JSONArray arr = new JSONArray();
        arr.put(acc);
        String key = gameBiz.startsWith("nap") ? "nap"
                : gameBiz.startsWith("hkrpg") ? "hkrpg" : "hk4e";
        JSONObject doc = new JSONObject();
        doc.put("info", info);
        doc.put(key, arr);
        return doc.toString();
    }

    void run() {
        MgLog.i(ctx, "SYNC", "=== 开始同步 game=" + gameBiz + " === cookieKeys=["
                + MgLog.cookieKeys(HoyoConfig.cookie(ctx)) + "] salt形态="
                + HoyoConfig.looksLikeSalt(HoyoConfig.salt(ctx))
                + " ver=" + HoyoConfig.appVersion(ctx));
        // 星铁：米游社官方小程序接口只有五星列表 / 垫抽 / 池统计（无每抽明细），
        // 且社区早已确认 stoken 生成的 authkey 对星铁无效，不能假装能一键全量。
        if ("hkrpg_cn".equals(gameBiz)) {
            cb.onError("米游社官方接口对星铁只提供五星、垫抽与池统计汇总，没有每抽明细；"
                    + "stoken 换出的 authkey 也不适用。星铁请用「前往记录站取数」或 ADB 取数。");
            return;
        }
        new Thread(() -> {
            try {
                if ("hk4e_cn".equals(gameBiz)) { runGenshin(); return; }
                String miss = HoyoConfig.missing(ctx);
                MgLog.w(ctx, "SYNC", "参数缺失检查：" + miss.replace("\n", " | "));
                if (!miss.isEmpty()) {
                    cb.onError("还差几项接口参数：\n" + miss
                            + "\n这些值随米游社版本变化，也是 HoYoGet 停更后失效的原因。");
                    return;
                }
                JSONObject role = findRole()[0];
                String uid = role.optString("uid"), region = role.optString("region");
                if (uid.isEmpty() || region.isEmpty()) {
                    cb.onError("角色信息缺 uid / region，接口结构可能已变"); return;
                }
                progress("绝区零 UID " + uid + (role.optInt("count", 1) > 1 ? "（多角色取第一个）" : ""));

                JSONArray all = new JSONArray();
                String[] types = HoyoConfig.GACHA_TYPES;
                for (int i = 0; i < types.length; i++) {
                    progress("同步频道 " + types[i] + "（" + (i + 1) + "/" + types.length + "）…");
                    JSONArray part = fetchPool(uid, region, types[i]);
                    for (int j = 0; j < part.length(); j++) {
                        JSONObject o = part.getJSONObject(j);
                        // 接口按频道查询，返回项不一定自带 gacha_type，补上当前频道
                        if (o.optString("gacha_type", "").isEmpty()) o.put("gacha_type", types[i]);
                        all.put(o);
                    }
                    Thread.sleep(300);   // 别把官方接口打太急
                }
                int withDate = 0, badTime = 0;
                for (int i = 0; i < all.length(); i++) {
                    JSONObject o = all.getJSONObject(i);
                    if (o.optJSONObject("date") != null) withDate++;
                    if (dateOf(o).isEmpty() || dateOf(o).charAt(0) == '{') badTime++;
                }
                MgLog.i(ctx, "SYNC", "共 " + all.length() + " 条；结构化 date=" + withDate
                        + "；仍无法解析时间=" + badTime);
                String json = buildUigf(gameBiz, uid, all);
                cb.onDone(json);
            } catch (Exception e) {
                cb.onError(abbrev(e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }, "hoyo-record-sync").start();
    }
    /** 原神：米游社 SToken → genAuthKey → 官方 getGachaLog 逐池拉全量明细 */
    private void runGenshin() throws Exception {
        String miss = HoyoConfig.missing(ctx);
        if (!miss.isEmpty()) {
            cb.onError("还差几项接口参数：\n" + miss + "\n点「自动获取参数」可免手填。");
            return;
        }
        JSONObject role = findRole()[0];
        String uid = role.optString("uid"), region = role.optString("region");
        if (uid.isEmpty() || region.isEmpty()) {
            cb.onError("角色信息缺 uid / region，接口结构可能已变"); return;
        }
        progress("原神 UID " + uid + "，正在换取抽卡凭据…");
        String authkey = genAuthKey(uid, region);
        if (authkey.isEmpty()) { cb.onError("genAuthKey 没返回 authkey（登录态或 DS 参数可能已失效）"); return; }

        JSONArray all = new JSONArray();
        String[] pools = "100,200,301,302,400,500".split(",");
        for (int i = 0; i < pools.length; i++) {
            progress("同步卡池 " + pools[i] + "（" + (i + 1) + "/" + pools.length + "）…");
            fetchGachaPool(authkey, region, pools[i], all);
            Thread.sleep(300);
        }
        cb.onDone(buildUigf(gameBiz, uid, all));
    }

    /** 通过 SToken 获取 Auth Key B：POST + DS1 + LK2 salt，client_type 5 */
    private String genAuthKey(String uid, String region) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(HoyoConfig.URL_GEN_AUTHKEY).openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        c.setConnectTimeout(15000); c.setReadTimeout(20000);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Cookie", cookie);
        c.setRequestProperty("x-rpc-app_version", appVersion);
        c.setRequestProperty("x-rpc-client_type", String.valueOf(HoyoConfig.CLIENT_TYPE));
        if (!deviceFp.isEmpty()) c.setRequestProperty("x-rpc-device_fp", deviceFp);
        long t = System.currentTimeMillis() / 1000;
        c.setRequestProperty("DS", ds(salt, t, random6(t)));
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 miHoYoBBS/" + appVersion);
        c.setRequestProperty("Referer", "https://webstatic.mihoyo.com/");
        try {
            JSONObject body = new JSONObject();
            body.put("game_biz", "hk4e_cn");
            try { body.put("game_uid", Long.parseLong(uid)); }
            catch (NumberFormatException e) { body.put("game_uid", uid); }
            body.put("region", region);
            body.put("auth_appid", "webview_gacha");
            java.io.OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes("UTF-8")); os.close();
            int code = c.getResponseCode();
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    code >= 400 ? c.getErrorStream() : c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = r.readLine()) != null) sb.append(l);
            r.close();
            JSONObject d = dataOf(sb.toString(), "genAuthKey");
            return d.optString("authkey", "");
        } finally { c.disconnect(); }
    }

    /** 普通 GET：抽卡记录端点不需要 DS / Cookie，避免多余头触发风控 */
    private String plainGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(15000); c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        try {
            int code = c.getResponseCode();
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    code >= 400 ? c.getErrorStream() : c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = r.readLine()) != null) sb.append(l);
            r.close();
            if (code != 200) throw new Exception("HTTP " + code);
            return sb.toString();
        } finally { c.disconnect(); }
    }

    private void fetchGachaPool(String authkey, String region, String type, JSONArray all) throws Exception {
        String endpoint = "https://public-operation-hk4e.mihoyo.com/gacha_info/api/getGachaLog";
        String endId = "0";
        for (int page = 1; page <= 250; page++) {
            String url = endpoint + "?authkey=" + authkey
                    + "&authkey_ver=1&sign_type=2&lang=zh-cn&game_biz=hk4e_cn"
                    + "&region=" + region + "&gacha_type=" + type
                    + "&page=" + page + "&size=20&end_id=" + endId;
            JSONObject o = new JSONObject(plainGet(url));
            int ret = o.optInt("retcode", -999);
            if (ret != 0) throw new Exception("getGachaLog retcode=" + ret + "：" + o.optString("message", "无说明"));
            JSONObject data = o.optJSONObject("data");
            if (data == null) break;
            JSONArray list = data.optJSONArray("list");
            if (list == null || list.length() == 0) break;
            String lastId = "";
            for (int j = 0; j < list.length(); j++) {
                JSONObject r = list.getJSONObject(j);
                lastId = r.optString("id", "");
                JSONObject n = new JSONObject();
                n.put("gacha_type", r.optString("gacha_type", type));
                n.put("item_id", r.optString("item_id", ""));
                n.put("time", dateOf(r));
                n.put("id", lastId);
                n.put("name", r.optString("name", ""));
                n.put("item_type", r.optString("item_type", ""));
                n.put("rank_type", r.optString("rank_type", ""));
                n.put("count", "1");
                all.put(n);
            }
            if (lastId.isEmpty() || lastId.equals(endId) || list.length() < 20) break;
            endId = lastId;
        }
    }

}
