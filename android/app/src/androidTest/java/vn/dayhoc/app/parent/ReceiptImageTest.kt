package vn.dayhoc.app.parent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #46b: ảnh biên lai luôn nén lại JPEG, bỏ EXIF (GPS, máy, giờ chụp) nhưng vẫn giữ hướng xoay. */
class ReceiptImageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun anh_bien_lai_bo_EXIF_va_ap_huong_xoay() {
        // JPEG 40×20 có GPS, hãng máy, giờ chụp, xoay 90° (ảnh hiển thị đứng 20×40).
        val file = File(context.cacheDir, "receipt-test.jpg")
        file.outputStream().use { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "21/1,1/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_MAKE, "TestMaker")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:01 09:00:00")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        assertEquals("TestMaker", ExifInterface(file.path).getAttribute(ExifInterface.TAG_MAKE))

        val out = readReceipt(context, Uri.fromFile(file))

        assertEquals("image/jpeg", out.mimeType)
        assertEquals("bien-lai.jpg", out.fileName) // file:// không có DISPLAY_NAME
        val exif = ExifInterface(ByteArrayInputStream(out.bytes))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        val bitmap = BitmapFactory.decodeByteArray(out.bytes, 0, out.bytes.size)
        assertEquals(20, bitmap.width)
        assertEquals(40, bitmap.height)
        file.delete()
    }
}
