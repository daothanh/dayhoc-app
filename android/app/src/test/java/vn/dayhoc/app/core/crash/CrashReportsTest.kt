package vn.dayhoc.app.core.crash

import java.io.PrintWriter
import java.io.StringWriter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

class CrashReportsTest {
    private fun printed(e: Throwable) = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    @Test
    fun `bỏ thông điệp ở mọi tầng, giữ tên lỗi và stack`() {
        val root = NumberFormatException("For input string: \"0912345678\"")
        val e = IllegalStateException("Học sinh Nguyễn Minh Anh", root).apply { addSuppressed(Exception("a@example.com")) }

        val out = withoutMessages(e)

        val text = printed(out)
        listOf("0912345678", "Minh Anh", "a@example.com").forEach { assertFalse(it, it in text) }
        assertEquals("java.lang.IllegalStateException", out.message)
        assertEquals("java.lang.NumberFormatException", out.cause?.message)
        assertArrayEquals(e.stackTrace, out.stackTrace)
        assertArrayEquals(root.stackTrace, out.cause?.stackTrace)
    }

    @Test
    fun `chuỗi nguyên nhân vòng không lặp vô hạn`() {
        val a = Exception("a")
        val b = Exception("b", a)
        a.initCause(b)

        assertEquals(8, generateSequence(withoutMessages(a)) { it.cause }.count())
    }

    @Test
    fun `ApiError Http không in chi tiết của server`() {
        val e = ApiError.Http("STUDENT_POSSIBLE_DUPLICATE", 409, details = JsonObject(mapOf("name" to JsonPrimitive("Nguyễn Minh Anh"))))

        assertFalse("Minh Anh" in RuntimeException(e).message!!)
    }
}
