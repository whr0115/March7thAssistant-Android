package top.m7a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapTapCloudClientTest {
    @Test
    fun tapTapIsAThirdPartyCloudClientWithoutMihoyoWalletSettings() {
        val client = GameClient.TAPTAP
        assertEquals("taptap", client.id)
        assertEquals("com.taptap", client.packageName)
        assertTrue(client.cloud)
        assertTrue(client.available)
        assertEquals("cn", client.server)
        // 星云币 / 免费时长 / 移动数据开关只属于官方云·星穹铁道。
        assertFalse(client.mihoyoCloud)
        assertEquals(1, GameClient.entries.count { it.mihoyoCloud })
        assertEquals(GameClient.CLOUD, GameClient.entries.single { it.mihoyoCloud })
    }

    @Test
    fun tapTapIsTheOnlyAdditionalCloudClient() {
        assertEquals(setOf(GameClient.CLOUD, GameClient.TAPTAP), GameClient.entries.filter { it.cloud }.toSet())
    }
}
