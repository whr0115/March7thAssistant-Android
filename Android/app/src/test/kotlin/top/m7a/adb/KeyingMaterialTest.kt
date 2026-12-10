package top.m7a.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class KeyingMaterialTest {

    private val socket = Any()

    @Test
    fun fourArgSignatureWithIntLength() {
        val params = arrayOf<Class<*>>(
            Any::class.java, String::class.java, ByteArray::class.java, Int::class.java,
        )
        val context = byteArrayOf(1, 2, 3)
        val args = keyingMaterialArgs(params, socket, "adb-label\u0000", context, 64)!!
        assertSame(socket, args[0])
        assertEquals("adb-label\u0000", args[1])
        assertSame(context, args[2])
        assertEquals(64, args[3])
    }

    @Test
    fun threeArgSignatureWithoutContext() {
        val params = arrayOf<Class<*>>(Any::class.java, String::class.java, Int::class.java)
        val args = keyingMaterialArgs(params, socket, "label", null, 64)!!
        assertEquals(3, args.size)
        assertEquals("label", args[1])
        assertEquals(64, args[2])
    }

    @Test
    fun longLengthIsBoxedAsLong() {
        val params = arrayOf<Class<*>>(
            Any::class.java, String::class.java, ByteArray::class.java, Long::class.java,
        )
        val args = keyingMaterialArgs(params, socket, "label", null, 64)!!
        assertEquals(64L, args[3])
    }

    @Test
    fun nullContextIsAllowed() {
        val params = arrayOf<Class<*>>(
            Any::class.java, String::class.java, ByteArray::class.java, Int::class.java,
        )
        val args = keyingMaterialArgs(params, socket, "label", null, 64)!!
        assertNull(args[2])
    }

    @Test
    fun boxedIntegerAndLongAreAccepted() {
        val params = arrayOf<Class<*>>(
            Any::class.java, String::class.java, Int::class.javaObjectType,
        )
        assertEquals(64, keyingMaterialArgs(params, socket, "label", null, 64)!![2])
    }

    @Test
    fun missingLabelOrLengthIsRejected() {
        assertNull(keyingMaterialArgs(arrayOf(Any::class.java, ByteArray::class.java), socket, "x", null, 64))
        assertNull(keyingMaterialArgs(arrayOf(Any::class.java, String::class.java), socket, "x", null, 64))
    }

    @Test
    fun incompatibleFirstParameterIsRejected() {
        val params = arrayOf<Class<*>>(
            String::class.java, String::class.java, Int::class.java,
        )
        assertNull(keyingMaterialArgs(params, socket, "label", null, 64))
    }
}
