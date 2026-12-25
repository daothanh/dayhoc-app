package vn.dayhoc.app.core.billing

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Ma trận mô-đun QR của chuỗi VietQR (EMVCo, ASCII), mỗi ô một mô-đun, kèm vùng trắng 4 ô theo chuẩn để app ngân hàng quét được.
 * Không đặt CHARACTER_SET: thêm ECI làm một số app ngân hàng không đọc được; chuỗi VietQR chỉ có ASCII.
 * Mức sửa lỗi M như mã VietQR của các ngân hàng. Chuỗi không mã hóa được (quá dài) → `null` (Figma C23).
 */
fun vietQrMatrix(payload: String): BitMatrix? = try {
    QRCodeWriter().encode(
        payload,
        BarcodeFormat.QR_CODE,
        0,
        0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4),
    )
} catch (e: WriterException) {
    null
} catch (e: IllegalArgumentException) {
    null
}
