package top.m7a

import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessPairingCodeTest {
    @Test
    fun readsCodeFromAnyRemoteInputSlot() {
        assertEquals("541844", normalizePairingCode(null, null, "541844"))
        assertEquals("541844", normalizePairingCode(null, "541844", null))
        assertEquals("541844", normalizePairingCode("541844", null, null))
    }

    @Test
    fun stripsSpacesAndLineBreaks() {
        assertEquals("541844", normalizePairingCode("541 844\n"))
        assertEquals("541844", normalizePairingCode(" 541844 "))
    }

    @Test
    fun rejectsAnythingThatIsNotSixDigits() {
        assertEquals("", normalizePairingCode(null, "", "   "))
        assertEquals("", normalizePairingCode("12345", "abc", null))
        assertEquals("", normalizePairingCode("把码填在下面", null, null))
    }
}
