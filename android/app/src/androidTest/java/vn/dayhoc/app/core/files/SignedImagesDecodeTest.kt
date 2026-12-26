package vn.dayhoc.app.core.files

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Giải mã bằng ImageDecoder thật. */
class SignedImagesDecodeTest {
    /** PNG đen trắng 1 bit: vài chục KB dù rất nhiều điểm ảnh. */
    private fun png(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        fun chunk(type: String, body: ByteArray) {
            val bytes = type.toByteArray() + body
            data.writeInt(body.size)
            data.write(bytes)
            data.writeInt(CRC32().apply { update(bytes) }.value.toInt())
        }
        data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        chunk("IHDR", ByteArrayOutputStream().also { DataOutputStream(it).run { writeInt(width); writeInt(height); write(byteArrayOf(1, 0, 0, 0, 0)) } }.toByteArray())
        val row = ByteArray(1 + (width + 7) / 8)
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels, Deflater(1)).use { z -> repeat(height) { z.write(row) } }
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test
    fun anh_lon_duoc_thu_nho_giu_ti_le() {
        val bitmap = decodeScaled(png(4000, 2000), 1000)
        assertEquals(1000 to 500, bitmap.width to bitmap.height)
    }

    @Test
    fun qua_nhieu_diem_anh_hoac_tep_hong_thi_la_loi_anh() {
        assertTrue(runCatching { decodeScaled(png(20_000, 20_000), 1000) }.exceptionOrNull() is Exception)
        assertTrue(runCatching { decodeScaled("khong phai anh".toByteArray(), 1000) }.exceptionOrNull() is Exception)
    }
}
