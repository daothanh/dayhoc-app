package vn.dayhoc.app.core.format

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/** Số tiền hiện "200.000" khi gõ; giá trị vẫn là chữ số trơn. */
object ThousandsTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val out = raw.reversed().chunked(3).joinToString(".").reversed()
        // Số dấu chấm đứng trước vị trí i của chuỗi gốc = số nhóm 3 đã trọn bên trái.
        val dotsBefore = { i: Int -> if (raw.isEmpty()) 0 else (raw.length - 1) / 3 - (raw.length - i) / 3 }
        return TransformedText(
            AnnotatedString(out),
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = offset + dotsBefore(offset).coerceAtLeast(0)
                override fun transformedToOriginal(offset: Int) = out.take(offset).count { it != '.' }
            },
        )
    }
}
