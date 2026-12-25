import CoreImage
import CoreImage.CIFilterBuiltins

/// Ảnh QR của chuỗi VietQR (EMVCo, ASCII), một điểm ảnh mỗi mô-đun: màn phóng to không nội suy và tự chừa vùng trắng.
/// Mức sửa lỗi M như mã VietQR của các ngân hàng. Chuỗi không mã hóa được (không phải ASCII, quá dài) → `nil` (Figma C23).
/// Cùng ca kiểm thử với `vietQrMatrix` bên Android.
func vietQrImage(_ payload: String) -> CGImage? {
    guard let data = payload.data(using: .ascii) else { return nil }
    let filter = CIFilter.qrCodeGenerator()
    filter.message = data
    filter.correctionLevel = "M"
    guard let output = filter.outputImage else { return nil }
    return CIContext().createCGImage(output, from: output.extent)
}
