package top.m7a.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.security.MessageDigest

class RecordDs2Test {
    private fun md5(text: String) = MessageDigest.getInstance("MD5")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun queryIsSortedByKeyAndPreservedVerbatim() {
        assertEquals("role_id=343016974&server=cn_gf01", sortedQuery("server=cn_gf01&role_id=343016974"))
        assertEquals("", sortedQuery(null))
        assertEquals("a=1&b=2", sortedQuery("b=2&a=1"))
    }

    @Test
    fun ds2UsesTimeRandomBodyAndSortedQuery() {
        val salt = RECORD_DS2_SALT
        val query = "role_id=343016974&server=cn_gf01"
        val value = ds2(salt, query)
        val (t, r, check) = value.split(",")
        assertTrue(t.toLong() > 0)
        assertTrue(r.toInt() in 100000..642367)
        assertEquals(md5("salt=$salt&t=$t&r=$r&b=&q=$query"), check)
    }

    @Test
    fun ds2SignsThePostBodyForGenshin() {
        val body = """{"character_ids":[],"role_id":"343016974","server":"cn_gf01"}"""
        val (t, r, check) = ds2(RECORD_DS2_SALT, "", body).split(",")
        assertEquals(md5("salt=${RECORD_DS2_SALT}&t=$t&r=$r&b=$body&q="), check)
    }

    @Test
    fun endpointsMatchOfficialMethodPathAndParameters() {
        // 原神是 POST /character（单数），旧版用 GET /characters 会 404
        assertEquals("POST", RecordGame.GENSHIN.method)
        assertTrue(RecordGame.GENSHIN.detailUrl.endsWith("/game_record/app/genshin/api/character"))
        assertFalse(RecordGame.GENSHIN.detailUrl.endsWith("/characters"))
        assertEquals(RecordDs.DS2, RecordGame.GENSHIN.ds)

        val (genshinUrl, genshinBody) = recordRequest(RecordGame.GENSHIN, "343016974", "cn_gf01")
        assertEquals(RecordGame.GENSHIN.detailUrl, genshinUrl)
        assertEquals("""{"character_ids":[],"role_id":"343016974","server":"cn_gf01"}""", genshinBody)

        // 崩铁是 GET，参数 role_id / server
        assertEquals("GET", RecordGame.STARRAIL.method)
        assertEquals(RecordDs.DS2, RecordGame.STARRAIL.ds)
        val (hsrUrl, hsrBody) = recordRequest(RecordGame.STARRAIL, "171888293", "prod_gf_cn")
        assertTrue(hsrUrl.endsWith("?role_id=171888293&server=prod_gf_cn"))
        assertEquals("", hsrBody)

        // 绝区零走养成计算器活动接口，参数 uid / region，且不需要 DS
        assertEquals("GET", RecordGame.ZZZ.method)
        assertEquals(RecordDs.NONE, RecordGame.ZZZ.ds)
        assertTrue(RecordGame.ZZZ.detailUrl.endsWith("/event/nap_cultivate_tool/user/avatar_basic_list"))
        val (zzzUrl, _) = recordRequest(RecordGame.ZZZ, "48090787", "prod_gf_cn")
        assertTrue(zzzUrl.endsWith("?uid=48090787&region=prod_gf_cn"))
    }

    @Test
    fun dsModeIsChosenPerEndpoint() {
        val screen = java.io.File("src/main/kotlin/top/m7a/ui/RecordScreen.kt").readText()
        assertTrue(screen.contains("RecordDs.DS1 -> ds(salt)"))
        assertTrue(screen.contains("RecordDs.DS2 -> ds2(recordSalt, sortedQuery(URI(url).rawQuery), body)"))
        assertTrue(screen.contains("RecordDs.NONE -> null"))
        assertTrue(screen.contains("if (method == \"POST\")"))
        assertTrue("主盐没内置", screen.contains("xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs"))
        assertTrue("备用盐没内置", screen.contains("t0qEgfub6cvueAPgR5m9aQWWVciEer7v"))
    }

    @Test
    fun zzzNestedAvatarListBecomesCards() {
        val root = JSONObject("""{"data":{"list":[
            {"unlocked":true,"avatar":{"id":1171,"level":60,"name_mi18n":"星见雅","rarity":"S","hollow_icon_path":"https://x/y.png"}},
            {"unlocked":false,"avatar":{"id":1011,"level":1,"name_mi18n":"不该出现","rarity":"A"}}
        ]}}""")
        val cards = parseAvatars(root)
        assertEquals(1, cards.size)
        assertEquals("星见雅", cards[0].name)
        assertEquals(5, cards[0].rarity)
        assertEquals("60", cards[0].level)
        assertEquals("https://x/y.png", cards[0].icon)
    }

    @Test
    fun rarityAcceptsBothNumericAndLetterGrades() {
        assertEquals(5, rarityOf(JSONObject("""{"rarity":"S"}""")))
        assertEquals(4, rarityOf(JSONObject("""{"rarity":"A"}""")))
        assertEquals(3, rarityOf(JSONObject("""{"rarity":"B"}""")))
        assertEquals(4, rarityOf(JSONObject("""{"rarity":4}""")))
        assertEquals(0, rarityOf(JSONObject("{}")))
    }

    @Test
    fun retcodesBecomeActionableHints() {
        assertTrue(recordRetcodeMessage(-10001, "invalid request").contains("DS 签名被拒"))
        assertTrue(recordRetcodeMessage(10035, "请求未完成").contains("风控"))
        assertTrue(recordRetcodeMessage(10035, "请求未完成").contains("米游社 App"))
        assertTrue(recordRetcodeMessage(1034, "").contains("验证码"))
        assertTrue(recordRetcodeMessage(10001, "Please login").contains("登录态已失效"))
        assertTrue(recordRetcodeMessage(1008, "用户信息不匹配").contains("1008"))
    }

    @Test
    fun deviceFpIsRecoveredFromCookieWhenConfigIsEmpty() {
        val cookie = "_MHYUUID=abc; DEVICEFP=38d7f5e9a1b; cookie_token_v2=xyz; ltoken_v2=qq"
        assertEquals("38d7f5e9a1b", deviceFpFromCookie(cookie))
        assertEquals("", deviceFpFromCookie("cookie_token_v2=xyz; ltoken_v2=qq"))
        assertEquals("", deviceFpFromCookie(""))
    }

    @Test
    fun zzzLoginFailurePointsAtActivityPageFingerprint() {
        val hint = recordRetcodeMessage(-100, "登录失效，请重新登录", RecordGame.ZZZ)
        assertTrue(hint.contains("活动页设备指纹"))
        assertTrue(hint.contains("自动获取参数"))
    }

    @Test
    fun genshinParamErrorExplainsMissingStoken() {
        val hint = recordRetcodeMessage(-1, "请求未完成", RecordGame.GENSHIN)
        assertTrue(hint.contains("stoken"))
        assertTrue(hint.contains("抓抽卡链接"))
    }

    @Test
    fun zzzRequestUsesOfficialActivityPageAsReferer() {
        val screen = java.io.File("src/main/kotlin/top/m7a/ui/RecordScreen.kt").readText()
        assertTrue(screen.contains("act.mihoyo.com/zzz/gt/character-builder-h/index.html"))
        assertTrue(screen.contains("deviceFpFromCookie(cookie)"))
    }

    @Test
    fun autoConfigRereadsCookieBeforeSaving() {
        val auto = java.io.File("src/main/java/com/example/moongazer/HoyoAutoConfig.java").readText()
        val idx = auto.indexOf("private void finish(")
        assertTrue(idx > 0)
        assertTrue(auto.indexOf("readCookieAndFp();", idx) < auto.indexOf("HoyoConfig.save", idx))
        val act = java.io.File("src/main/java/com/example/moongazer/RecordSyncActivity.java").readText()
        assertTrue(act.contains("已从登录态更新 device_fp"))
    }

    @Test
    fun verificationEndpointsAndChallengeContext() {
        assertTrue(CREATE_VERIFICATION_URL.endsWith("/game_record/app/card/wapi/createVerification?is_high=true"))
        assertTrue(VERIFY_VERIFICATION_URL.endsWith("/game_record/app/card/wapi/verifyVerification"))
        // 官方头名拼错成 chellange，写对无效
        assertEquals("x-rpc-chellange", CHALLENGE_HEADER)
        assertTrue(isRiskCode(1034) && isRiskCode(10035) && isRiskCode(10041))
        assertFalse(isRiskCode(-10001))
        val act = java.io.File("src/main/kotlin/top/m7a/ui/RecordVerificationActivity.kt").readText()
        assertTrue(act.contains("x-rpc-challenge_path"))
        assertTrue(act.contains("x-rpc-challenge_trace"))
        assertTrue(act.contains("geetest_challenge") && act.contains("geetest_validate") && act.contains("geetest_seccode"))
        assertTrue(act.contains("CHALLENGE_HEADER to token"))
        assertTrue(act.contains("RecordRisk.replay"))
    }

    @Test
    fun riskHintNeverAsksUserToOpenMiyousheApp() {
        val hint = recordRetcodeMessage(10035, "请求未完成")
        assertTrue(hint.contains("程序自己接极验"))
        assertFalse(hint.contains("先在米游社 App"))
    }

    @Test
    fun ds2CredentialsAreVersionMatchedAndNotMixedWithInstalledClient() {
        assertEquals("2.75.1", RECORD_APP_VERSION)
        assertEquals("xV8v4Qu54lUKrEYFZkJhB8cuOh9Asafs", RECORD_DS2_SALT)
        val screen = java.io.File("src/main/kotlin/top/m7a/ui/RecordScreen.kt").readText()
        assertTrue(screen.contains("RECORD_APP_VERSION, fp, candidate, headers"))
        assertTrue(screen.contains("RecordDs.DS1, cookie, salt, installedVersion, fp"))
        assertTrue(screen.contains("RecordRisk.pending = RecordPending"))
        assertTrue(screen.contains("needsVerification = true"))
    }

    @Test
    fun autoConfigVerifiesSaltOnlyAfterLoginStateIsReady() {
        val auto = java.io.File("src/main/java/com/example/moongazer/HoyoAutoConfig.java").readText()
        val finish = auto.indexOf("private void finish(")
        assertTrue(finish > 0)
        assertTrue(auto.indexOf("readCookieAndFp();", finish) < auto.indexOf("verifySalt();", finish))
        assertTrue(auto.indexOf("verifySalt();", finish) < auto.indexOf("HoyoConfig.save", finish))
        assertTrue(auto.contains("落盘前实测="))
        // 实测请求与真实请求同一套设备上下文
        assertTrue(auto.contains("x-rpc-device_id"))
        assertTrue(auto.contains("x-rpc-language"))
    }

    @Test
    fun verificationPageIsBundledAndRegistered() {
        val html = java.io.File("src/main/assets/record_verify.html").readText()
        assertTrue(html.contains("static.geetest.com/static/tools/gt.js"))
        assertTrue(html.contains("M7ABridge.onVerify"))
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains(".ui.RecordVerificationActivity"))
    }
}
