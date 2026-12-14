package com.example.moongazer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ADB / Shizuku 取数：logcat 抓到游戏自己生成的 authkey 链接 → 调官方 getGachaLog 拉全量明细。
 *
 * 不需要米游社 Cookie、不需要 DS 签名、不需要 salt —— 这正是 HoYoGet 的 ADB 路线：
 * 崩铁没有"原生获取"，但 ADB 路线对米家全部游戏（含 B 服/国际服）都适用。
 *
 * authkey 是游戏生成的只读临时凭据（约 24 小时），只能读抽卡记录，不能改任何游戏数据；
 * 这里不读游戏私有目录、不注入进程、不改游戏文件。
 */
final class HoyoGachaFetch {

    interface Callback {
        void onProgress(String msg);
        /** 需要用户去游戏里打开一次历史记录页，以便日志里出现 authkey 链接 */
        void onNeedOpenGame(Runnable resume);
        void onDone(String uigfJson, String summary);
        void onError(String msg);
    }

    private final Callback cb;
    private String link = "", gameBiz = "", endpoint = "", region = "", lang = "zh-cn";
    private String authkey = "", authkeyVer = "1", signType = "2";
    private String uid = "";
    private final JSONArray all = new JSONArray();
    private final Set<String> seenIds = new LinkedHashSet<>();

    HoyoGachaFetch(Callback cb) { this.cb = cb; }

    void run() {
        if (!ShizukuShell.installed() || !ShizukuShell.granted()) {
            cb.onError(ShizukuShell.state()); return;
        }
        new Thread(this::work, "mg-adb-fetch").start();
    }

    private void p(String s) { cb.onProgress(s); }

    private void work() {
        try {
            p("清空日志缓冲…");
            shell("logcat", "-c");
            cb.onNeedOpenGame(this::afterOpenGame);
        } catch (Throwable t) {
            cb.onError("启动取数失败：" + msg(t));
        }
    }

    private void afterOpenGame() {
        new Thread(() -> {
            try {
                p("从日志里找抽卡链接…");
                String log = shell("logcat", "-d", "-m", "200", "-e", "authkey=");
                link = findLink(log);
                if (link.isEmpty()) {
                    // 有些客户端把链接写在 OnGetWebViewPageFinish 行里且不含 authkey 明文
                    String alt = shell("logcat", "-d", "-m", "50", "-e", "OnGetWebViewPageFinish");
                    link = findLink(alt);
                }
                if (link.isEmpty()) {
                    cb.onError("日志里没找到抽卡链接。请先在游戏里打开「祈愿/跃迁/调频历史」并翻一页，再点继续。");
                    return;
                }
                parseLink(link);
                if (endpoint.isEmpty()) {
                    cb.onError("链接里的 game_biz=" + gameBiz + " 不在已知国服列表，暂不支持（国际服端点不同）。");
                    return;
                }
                p("识别到 " + gameBiz + "，开始分页拉记录…");
                fetchAll();
                String json = HoyoRecordSync.buildUigf(gameBiz, uid, all);
                cb.onDone(json, "ADB 取数完成：" + gameBiz + " · " + all.length() + " 条（已去重）");
            } catch (Throwable t) {
                cb.onError("取数失败：" + msg(t));
            }
        }, "mg-adb-fetch-2").start();
    }

    /** 同步执行 shell（已在后台线程） */
    private String shell(String... cmd) {
        final Object lock = new Object();
        final String[] box = new String[1];
        final String[] err = new String[1];
        ShizukuShell.run(new ShizukuShell.Result() {
            @Override public void onOk(String out) { synchronized (lock) { box[0] = out; lock.notifyAll(); } }
            @Override public void onFail(String m) { synchronized (lock) { err[0] = m; lock.notifyAll(); } }
        }, cmd);
        synchronized (lock) {
            if (box[0] == null && err[0] == null) {
                try { lock.wait(25000); } catch (InterruptedException ignored) {}
            }
        }
        if (box[0] == null) throw new RuntimeException(err[0] == null ? "shell 超时" : err[0]);
        return box[0];
    }

    static String findLink(String log) {
        if (log == null || log.isEmpty()) return "";
        Matcher m = Pattern.compile("https://[^\\s\"'<>\\]]+authkey=[^\\s\"'<>\\]]+").matcher(log);
        String best = "";
        while (m.find()) {
            String s = m.group();
            if (s.length() > best.length()) best = s;   // authkey 很长，取最完整的一条
        }
        return best.replaceAll("[),.;]+$", "");
    }

    private static String qp(String url, String key) {
        Matcher m = Pattern.compile("[?&]" + Pattern.quote(key) + "=([^&#\\s]*)").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    private void parseLink(String url) {
        gameBiz = qp(url, "game_biz");
        authkey = qp(url, "authkey");           // 保留原始 URL 编码，别 decode 再拼
        region = qp(url, "region");
        String l = qp(url, "lang");
        if (!l.isEmpty()) lang = l;
        String av = qp(url, "authkey_ver"), st = qp(url, "sign_type");
        if (!av.isEmpty()) authkeyVer = av;
        if (!st.isEmpty()) signType = st;
        for (String[] e : HoyoConfig.GACHA_ENDPOINTS) {
            if (gameBiz.startsWith(e[0].replace("_cn", "")) || gameBiz.equals(e[0])) {
                endpoint = e[1]; break;
            }
        }
        if (region.isEmpty()) {
            if (gameBiz.contains("hk4e")) region = "cn_gf01";
            else if (gameBiz.contains("hkrpg")) region = "prod_gf_cn";
            else if (gameBiz.contains("nap")) region = "prod_gf_cn";
        }
    }

    /** 官方 API 的 nap gacha_type 是 4 位（2001 等），UIGF 用 1/2/3/5 */
    private String apiType(String uigfType) {
        if (!"nap_cn".equals(gameBiz)) return uigfType;
        switch (uigfType) {
            case "1": return "1001";
            case "2": return "2001";
            case "3": return "3001";
            case "5": return "5001";
            default: return uigfType;
        }
    }

    private static String uigfType(String apiType) {
        switch (apiType) {
            case "1001": return "1";
            case "2001": return "2";
            case "3001": return "3";
            case "5001": return "5";
            default: return apiType;
        }
    }

    private void fetchAll() throws Exception {
        String pools = "";
        for (String[] x : HoyoConfig.ADB_POOLS) if (x[0].equals(gameBiz)) pools = x[1];
        if (pools.isEmpty()) { cb.onError("没有 " + gameBiz + " 的卡池表"); return; }
        String[] types = pools.split(",");
        for (int i = 0; i < types.length; i++) {
            String t = types[i];
            p("频道 " + t + "（" + (i + 1) + "/" + types.length + "）…");
            fetchPool(t);
            Thread.sleep(300);
        }
    }

    private void fetchPool(String uigfT) throws Exception {
        String apiT = apiType(uigfT);
        String endId = "0";
        for (int page = 1; page <= 250; page++) {
            String url = endpoint
                    + "?authkey=" + authkey
                    + "&authkey_ver=" + authkeyVer + "&sign_type=" + signType
                    + "&lang=" + lang + "&game_biz=" + gameBiz + "&region=" + region
                    + "&gacha_type=" + apiT + "&page=" + page + "&size=20&end_id=" + endId;
            String body = http(url);
            JSONObject o = new JSONObject(body);
            int ret = o.optInt("retcode", -999);
            if (ret != 0) throw new Exception("API retcode=" + ret + "：" + o.optString("message", "无说明"));
            JSONObject data = o.optJSONObject("data");
            if (data == null) break;
            JSONArray list = data.optJSONArray("list");
            if (list == null || list.length() == 0) break;
            String lastId = "";
            for (int j = 0; j < list.length(); j++) {
                JSONObject r = list.getJSONObject(j);
                lastId = r.optString("id", "");
                if (lastId.isEmpty() || !seenIds.add(lastId)) continue;
                JSONObject n = new JSONObject();
                // 用轮询的频道兜底：有的接口返回项不带 gacha_type
                n.put("gacha_type", uigfType(r.optString("gacha_type", apiT)));
                n.put("item_id", r.optString("item_id", ""));
                n.put("time", r.optString("time", ""));
                n.put("id", lastId);
                n.put("name", r.optString("name", r.optString("item_name", "")));
                n.put("item_type", r.optString("item_type", ""));
                n.put("rank_type", r.optString("rank_type", r.optString("rarity", "")));
                n.put("count", "1");
                if (uid.isEmpty()) uid = r.optString("uid", "");
                all.put(n);
            }
            if (lastId.isEmpty() || lastId.equals(endId) || list.length() < 20) break;
            endId = lastId;
        }
    }

    private static String http(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(15000); c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = r.readLine()) != null) sb.append(l);
            r.close();
            return sb.toString();
        } finally { c.disconnect(); }
    }

    private static String msg(Throwable t) {
        String s = t.getMessage() == null ? t.toString() : t.getMessage();
        return s.length() > 220 ? s.substring(0, 220) : s;
    }
}
