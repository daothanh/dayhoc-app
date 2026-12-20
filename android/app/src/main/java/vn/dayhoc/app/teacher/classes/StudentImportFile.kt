package vn.dayhoc.app.teacher.classes

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.Serializable
import org.w3c.dom.Element

/** Một dòng đọc từ file (chuỗi thô, server kiểm tra). [row] là số dòng trong file (dòng tiêu đề là 1). */
@Serializable
data class ImportRow(
    val row: Int,
    val fullName: String,
    val dob: String? = null,
    val school: String? = null,
    val schoolClass: String? = null,
    val guardianName: String? = null,
    val guardianPhone: String? = null,
    val note: String? = null,
)

sealed interface ImportFileResult {
    data class Ok(val rows: List<ImportRow>) : ImportFileResult
    /** File không đọc được, CSV không phải UTF-8, quá lớn, không có dòng nào, hoặc quá [MAX_IMPORT_ROWS] dòng. */
    data class Failed(val reason: Reason) : ImportFileResult
    enum class Reason { Unreadable, NotUtf8, TooLarge, Empty, TooMany }
}

const val MAX_IMPORT_ROWS = 1000

/** Dòng ví dụ trong file mẫu (tool/gen_import_template.py). */
private const val TEMPLATE_EXAMPLE_MARK = "(dòng ví dụ"

private enum class Col { Name, Dob, School, SchoolClass, GuardianName, GuardianPhone, Note }

/** Thứ tự cột của file mẫu; file khác mẫu thì nhận theo tiêu đề (bỏ dấu, không phân biệt hoa thường). */
private val TEMPLATE_ORDER = listOf(Col.Name, Col.Dob, Col.School, Col.SchoolClass, Col.GuardianName, Col.GuardianPhone, Col.Note)

private fun colOf(header: String): Col? {
    val h = fold(header)
    return when {
        "sdt" in h || "dien thoai" in h -> Col.GuardianPhone
        "phu huynh" in h -> Col.GuardianName
        "ngay sinh" in h -> Col.Dob
        "truong" in h -> Col.School
        "lop" in h -> Col.SchoolClass
        "ghi chu" in h -> Col.Note
        "ho ten" in h || "ten" in h -> Col.Name
        else -> null
    }
}

/** Đọc file .xlsx (sheet đầu) hoặc .csv (UTF-8, phân cách `,` hoặc `;`). Tiêu đề trong 10 dòng đầu; dòng trống bỏ qua. */
fun readImportFile(bytes: ByteArray, fileName: String): ImportFileResult {
    val table = try {
        if (bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            readXlsx(bytes)
        } else if (fileName.endsWith(".csv", ignoreCase = true) || fileName.endsWith(".txt", ignoreCase = true)) {
            readCsv(decodeUtf8(bytes) ?: return ImportFileResult.Failed(ImportFileResult.Reason.NotUtf8))
        } else {
            return ImportFileResult.Failed(ImportFileResult.Reason.Unreadable)
        }
    } catch (e: Exception) {
        return ImportFileResult.Failed(ImportFileResult.Reason.Unreadable)
    }
    return toRows(table)
}

/** UTF-8 chặt (byte sai thì `null`, vd CSV Excel lưu kiểu ANSI/Windows-1258); bỏ BOM đầu file. */
private fun decodeUtf8(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
} catch (e: CharacterCodingException) {
    null
}

/** Dòng tiêu đề nằm trong ngần này dòng đầu (file có thể có dòng tên lớp, ghi chú phía trên). */
private const val HEADER_SCAN_ROWS = 10

/**
 * Vị trí dòng tiêu đề: dòng đầu tiên trong [HEADER_SCAN_ROWS] dòng có cột họ tên; -1 nếu không có.
 * Từ dòng 2 trở đi còn cần thêm một cột khác nhận ra được, để tên học sinh có chữ "Tên" không bị coi là tiêu đề.
 */
private fun headerIndex(table: List<Pair<Int, List<String>>>): Int =
    table.indices.take(HEADER_SCAN_ROWS).firstOrNull { i ->
        val cols = table[i].second.mapNotNull(::colOf).toSet()
        Col.Name in cols && (i == 0 || cols.size >= 2)
    } ?: -1

internal fun toRows(table: List<Pair<Int, List<String>>>): ImportFileResult {
    if (table.isEmpty()) return ImportFileResult.Failed(ImportFileResult.Reason.Empty)
    // Dòng phía trên tiêu đề (tên lớp, ghi chú) bỏ. Không thấy tiêu đề thì dòng 1 là tiêu đề, cột theo thứ tự file mẫu.
    val headerAt = headerIndex(table)
    val cols = if (headerAt >= 0) table[headerAt].second.map(::colOf) else TEMPLATE_ORDER
    val rows = table.drop(maxOf(headerAt, 0) + 1).mapNotNull { (n, cells) ->
        val v = Col.entries.associateWith { c ->
            cols.indexOf(c).takeIf { it >= 0 }?.let { cells.getOrNull(it)?.trim() }?.ifEmpty { null }
        }
        if (v.values.all { it == null }) return@mapNotNull null
        // Dòng ví dụ của file mẫu mà giáo viên quên xóa.
        if (v[Col.Name]?.contains(TEMPLATE_EXAMPLE_MARK) == true) return@mapNotNull null
        ImportRow(
            row = n,
            fullName = v[Col.Name].orEmpty(),
            dob = v[Col.Dob],
            school = v[Col.School],
            schoolClass = v[Col.SchoolClass],
            guardianName = v[Col.GuardianName],
            guardianPhone = v[Col.GuardianPhone]?.let(::fixPhone),
            note = v[Col.Note],
        )
    }
    return when {
        rows.isEmpty() -> ImportFileResult.Failed(ImportFileResult.Reason.Empty)
        rows.size > MAX_IMPORT_ROWS -> ImportFileResult.Failed(ImportFileResult.Reason.TooMany)
        else -> ImportFileResult.Ok(rows)
    }
}

/** Excel lưu SĐT dạng số thì mất số 0 đầu ("912345678"). */
private fun fixPhone(raw: String): String = if (raw.length == 9 && raw.all(Char::isDigit)) "0$raw" else raw

// ─────────────────────────── CSV ───────────────────────────

internal fun readCsv(text: String): List<Pair<Int, List<String>>> {
    val body = text.removePrefix("\uFEFF")
    val firstLine = body.lineSequence().firstOrNull().orEmpty()
    val sep = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
    val out = mutableListOf<Pair<Int, List<String>>>()
    var cells = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var line = 1
    var rowStart = 1
    fun endRow() {
        cells.add(cell.toString())
        cell.clear()
        out.add(rowStart to cells)
        cells = mutableListOf()
        rowStart = line
    }
    var i = 0
    while (i < body.length) {
        val c = body[i]
        when {
            quoted && c == '"' && body.getOrNull(i + 1) == '"' -> {
                cell.append('"')
                i++
            }
            c == '"' -> quoted = !quoted
            !quoted && c == sep -> {
                cells.add(cell.toString())
                cell.clear()
            }
            !quoted && (c == '\n' || c == '\r') -> {
                if (c == '\r' && body.getOrNull(i + 1) == '\n') i++
                line++
                endRow()
            }
            else -> {
                if (c == '\n') line++
                cell.append(c)
            }
        }
        i++
    }
    if (cell.isNotEmpty() || cells.isNotEmpty()) endRow()
    return out
}

// ─────────────────────────── XLSX ───────────────────────────

private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/** Ngày kiểu số của Excel (hệ 1900) → dd/mm/yyyy. */
internal fun excelSerialToDate(serial: Double): String = LocalDate.of(1899, 12, 30).plusDays(serial.toLong()).format(DMY)

/**
 * Sheet đầu của file .xlsx thành bảng (số dòng, các ô). Ô ngày sinh lưu dạng số được đổi sang dd/mm/yyyy.
 * shortcut: chỉ đọc `xl/worksheets/sheet1.xml` (sheet đầu khi Excel, Google Sheets, Numbers xuất file); đọc
 * workbook.xml + rels nếu gặp file đặt sheet khác ở đầu.
 */
internal fun readXlsx(bytes: ByteArray): List<Pair<Int, List<String>>> {
    var shared: List<String> = emptyList()
    var sheet: ByteArray? = null
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val e = zip.nextEntry ?: break
            when (e.name) {
                "xl/sharedStrings.xml" -> shared = readSharedStrings(readEntry(zip))
                "xl/worksheets/sheet1.xml" -> sheet = readEntry(zip)
            }
        }
    }
    val rows = readSheet(sheet ?: error("no sheet"), shared)
    val headerAt = maxOf(headerIndex(rows), 0)
    val header = rows.getOrNull(headerAt)?.second.orEmpty()
    val dobCol = header.indexOfFirst { colOf(it) == Col.Dob }.takeIf { it >= 0 }
        ?: if (header.none { colOf(it) == Col.Name }) TEMPLATE_ORDER.indexOf(Col.Dob) else -1
    if (dobCol < 0) return rows
    return rows.mapIndexed { i, (n, cells) ->
        if (i <= headerAt) {
            n to cells
        } else {
            n to cells.mapIndexed { c, v -> if (c == dobCol) v.toDoubleOrNull()?.takeIf { it > 1 }?.let(::excelSerialToDate) ?: v else v }
        }
    }
}

private fun parse(bytes: ByteArray): Element =
    DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder()
        .parse(ByteArrayInputStream(bytes)).documentElement

private fun Element.children(tag: String): List<Element> =
    getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }

/** Mỗi `<si>` là một chuỗi; chuỗi có định dạng thì ghép các `<t>` con. */
private fun readSharedStrings(bytes: ByteArray): List<String> =
    parse(bytes).children("si").map { si -> si.children("t").joinToString("") { it.textContent } }

/** File mẫu dùng 7 cột; ô ngoài [0, MAX_COLS) bỏ qua (tham chiếu lạ như "ZZZZZZ1" không tạo dòng khổng lồ). */
private const val MAX_COLS = 100

/** Giới hạn mỗi phần trong file .xlsx sau giải nén: chặn file nén nhỏ nhưng bung ra rất lớn. */
private const val MAX_ENTRY_BYTES = 50_000_000

/** Cột "AB12" → 27 (0 = A); quá 3 chữ cái (vượt cột cuối của Excel) → -1. */
private fun colIndex(ref: String): Int {
    val letters = ref.takeWhile { it in 'A'..'Z' || it in 'a'..'z' }
    if (letters.isEmpty() || letters.length > 3) return -1
    return letters.fold(0) { acc, ch -> acc * 26 + (ch.uppercaseChar() - 'A' + 1) } - 1
}

private fun readEntry(zip: ZipInputStream): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = zip.read(buf)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > MAX_ENTRY_BYTES) error("entry too large")
        out.write(buf, 0, n)
    }
}

private fun readSheet(bytes: ByteArray, shared: List<String>): List<Pair<Int, List<String>>> =
    parse(bytes).children("row").mapIndexedNotNull { i, row ->
        val n = row.getAttribute("r").toIntOrNull() ?: (i + 1)
        val cells = sortedMapOf<Int, String>()
        for (c in row.children("c")) {
            val col = c.getAttribute("r").takeIf { it.isNotEmpty() }?.let(::colIndex) ?: (if (cells.isEmpty()) 0 else cells.lastKey() + 1)
            if (col !in 0 until MAX_COLS) continue
            val v = c.children("v").firstOrNull()?.textContent
            cells[col] = when (c.getAttribute("t")) {
                "s" -> shared.getOrNull(v?.toIntOrNull() ?: -1).orEmpty()
                "inlineStr" -> c.children("t").joinToString("") { it.textContent }
                else -> v.orEmpty().removeSuffix(".0")
            }
        }
        if (cells.isEmpty()) null else n to List(cells.lastKey() + 1) { cells[it].orEmpty() }
    }
