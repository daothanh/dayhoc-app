import Compression
import Foundation

/// Một dòng đọc từ file (chuỗi thô, server kiểm tra). `row` là số dòng trong file (dòng tiêu đề là 1).
struct ImportRow: Codable, Equatable, Sendable {
    var row: Int
    var fullName: String
    var dob: String?
    var school: String?
    var schoolClass: String?
    var guardianName: String?
    var guardianPhone: String?
    var note: String?
}

enum ImportFileResult: Equatable, Sendable {
    case ok([ImportRow])
    /// File không đọc được, CSV không phải UTF-8, quá lớn, không có dòng nào, hoặc quá `maxImportRows` dòng.
    case failed(Reason)

    enum Reason: Equatable, Sendable { case unreadable, notUtf8, tooLarge, empty, tooMany }
}

let maxImportRows = 1000

/// Dòng ví dụ trong file mẫu (tool/gen_import_template.py).
private let templateExampleMark = "(dòng ví dụ"

private enum Col: CaseIterable { case name, dob, school, schoolClass, guardianName, guardianPhone, note }

/// Thứ tự cột của file mẫu; file khác mẫu thì nhận theo tiêu đề (bỏ dấu, không phân biệt hoa thường).
private let templateOrder: [Col?] = [.name, .dob, .school, .schoolClass, .guardianName, .guardianPhone, .note]

private func colOf(_ header: String) -> Col? {
    let h = fold(header)
    if h.contains("sdt") || h.contains("dien thoai") { return .guardianPhone }
    if h.contains("phu huynh") { return .guardianName }
    if h.contains("ngay sinh") { return .dob }
    if h.contains("truong") { return .school }
    if h.contains("lop") { return .schoolClass }
    if h.contains("ghi chu") { return .note }
    if h.contains("ho ten") || h.contains("ten") { return .name }
    return nil
}

/// Bảng thô: số dòng trong file + các ô.
typealias ImportTable = [(row: Int, cells: [String])]

/// Đọc file .xlsx (sheet đầu) hoặc .csv (UTF-8, phân cách `,` hoặc `;`). Tiêu đề là dòng đầu có cột họ tên (và một
/// cột khác) trong
/// `headerScanRows` dòng đầu (bỏ các dòng tựa đề phía trên); không thấy thì dòng 1 là tiêu đề. Dòng trống bỏ qua.
func readImportFile(_ data: Data, fileName: String) -> ImportFileResult {
    let table: ImportTable
    do {
        let name = fileName.lowercased()
        if data.count >= 2, data[data.startIndex] == 0x50, data[data.startIndex + 1] == 0x4B {
            table = try readXlsx(data)
        } else if name.hasSuffix(".csv") || name.hasSuffix(".txt") {
            // Excel "CSV" thường lưu theo bảng mã Windows: báo lưu lại thành "CSV UTF-8", không đoán bảng mã.
            let bom: [UInt8] = [0xEF, 0xBB, 0xBF]
            guard let text = String(data: data.starts(with: bom) ? data.dropFirst(3) : data, encoding: .utf8) else {
                return .failed(.notUtf8)
            }
            table = readCsv(text)
        } else {
            return .failed(.unreadable)
        }
    } catch {
        return .failed(.unreadable)
    }
    return toRows(table)
}

/// Số dòng đầu được dò tìm dòng tiêu đề.
let headerScanRows = 10

/// Vị trí dòng tiêu đề: dòng đầu tiên trong `headerScanRows` dòng đầu có cột họ tên và thêm ít nhất một cột nhận ra
/// được (dòng dữ liệu có em tên "…Tên" không bị lấy làm tiêu đề).
private func headerIndex(_ table: ImportTable) -> Int? {
    table.prefix(headerScanRows).firstIndex { r in
        let cols = r.cells.compactMap(colOf)
        return cols.contains(.name) && cols.contains { $0 != .name }
    }
}

func toRows(_ table: ImportTable) -> ImportFileResult {
    if table.isEmpty { return .failed(.empty) }
    // Nhận theo tiêu đề khi thấy cột họ tên; không thì dòng 1 là tiêu đề và cột đúng thứ tự file mẫu.
    let h = headerIndex(table)
    let cols = h.map { table[$0].cells.map(colOf) } ?? templateOrder
    var rows: [ImportRow] = []
    for (n, cells) in table.dropFirst((h ?? 0) + 1) {
        var v: [Col: String] = [:]
        for c in Col.allCases {
            if let i = cols.firstIndex(of: c), i < cells.count {
                let t = cells[i].trimmingCharacters(in: .whitespacesAndNewlines)
                if !t.isEmpty { v[c] = t }
            }
        }
        if v.isEmpty { continue }
        // Dòng ví dụ của file mẫu mà giáo viên quên xóa.
        if v[.name]?.contains(templateExampleMark) == true { continue }
        rows.append(ImportRow(
            row: n, fullName: v[.name] ?? "", dob: v[.dob], school: v[.school], schoolClass: v[.schoolClass],
            guardianName: v[.guardianName], guardianPhone: v[.guardianPhone].map(fixPhone), note: v[.note]
        ))
    }
    if rows.isEmpty { return .failed(.empty) }
    if rows.count > maxImportRows { return .failed(.tooMany) }
    return .ok(rows)
}

/// Excel lưu SĐT dạng số thì mất số 0 đầu ("912345678").
private func fixPhone(_ raw: String) -> String {
    raw.utf8.count == 9 && raw.utf8.allSatisfy({ $0 >= 0x30 && $0 <= 0x39 }) ? "0" + raw : raw
}

// MARK: - CSV

func readCsv(_ text: String) -> ImportTable {
    // Duyệt theo scalar: Character gộp "\r\n" thành một nên đếm dòng sẽ lệch.
    var body = Array(text.unicodeScalars)
    if body.first == "\u{FEFF}" { body.removeFirst() }
    let firstLine = body.prefix { $0 != "\n" && $0 != "\r" }
    let sep: Unicode.Scalar = firstLine.filter { $0 == ";" }.count > firstLine.filter { $0 == "," }.count ? ";" : ","
    var out: ImportTable = []
    var cells: [String] = []
    var cell = String.UnicodeScalarView()
    var quoted = false
    var line = 1
    var rowStart = 1
    func endRow() {
        cells.append(String(cell))
        cell.removeAll()
        out.append((rowStart, cells))
        cells = []
        rowStart = line
    }
    var i = 0
    while i < body.count {
        let c = body[i]
        let next: Unicode.Scalar? = i + 1 < body.count ? body[i + 1] : nil
        if quoted && c == "\"" && next == "\"" {
            cell.append("\"")
            i += 1
        } else if c == "\"" {
            quoted.toggle()
        } else if !quoted && c == sep {
            cells.append(String(cell))
            cell.removeAll()
        } else if !quoted && (c == "\n" || c == "\r") {
            if c == "\r" && next == "\n" { i += 1 }
            line += 1
            endRow()
        } else {
            if c == "\n" { line += 1 }
            cell.append(c)
        }
        i += 1
    }
    if !cell.isEmpty || !cells.isEmpty { endRow() }
    return out
}

// MARK: - XLSX

private struct XlsxError: Error {}

/// Ngày kiểu số của Excel (hệ 1900) → dd/mm/yyyy.
func excelSerialToDate(_ serial: Double) -> String {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = TimeZone(identifier: "UTC")!
    let base = cal.date(from: DateComponents(year: 1899, month: 12, day: 30))!
    let d = cal.date(byAdding: .day, value: Int(serial), to: base)!
    let c = cal.dateComponents([.day, .month, .year], from: d)
    return String(format: "%02d/%02d/%04d", c.day!, c.month!, c.year!)
}

/// Sheet đầu của file .xlsx thành bảng. Ô ngày sinh lưu dạng số được đổi sang dd/mm/yyyy.
/// shortcut: chỉ đọc `xl/worksheets/sheet1.xml` (sheet đầu khi Excel, Google Sheets, Numbers xuất file); đọc
/// workbook.xml + rels nếu gặp file đặt sheet khác ở đầu.
func readXlsx(_ data: Data) throws -> ImportTable {
    let files = try zipFiles(data, names: ["xl/sharedStrings.xml", "xl/worksheets/sheet1.xml"])
    guard let sheet = files["xl/worksheets/sheet1.xml"] else { throw XlsxError() }
    let shared = try files["xl/sharedStrings.xml"].map(readSharedStrings) ?? []
    let rows = try readSheet(sheet, shared: shared)
    let h = headerIndex(rows)
    let dobCol = h.map { rows[$0].cells.firstIndex { colOf($0) == .dob } } ?? templateOrder.firstIndex(of: .dob)
    guard let dobCol else { return rows }
    return rows.enumerated().map { i, r in
        guard i > h ?? 0 else { return r }
        return (r.row, r.cells.enumerated().map { c, v in
            guard c == dobCol, let d = Double(v), d.isFinite, d > 1, d < 2_900_000 else { return v }
            return excelSerialToDate(d)
        })
    }
}

/// Mỗi `<si>` là một chuỗi; chuỗi có định dạng thì ghép các `<t>` con.
private func readSharedStrings(_ data: Data) throws -> [String] {
    let d = SharedStringsParser()
    try runParser(data, d)
    return d.strings
}

private final class SharedStringsParser: NSObject, XMLParserDelegate {
    var strings: [String] = []
    private var current = ""
    private var inT = false

    func parser(_ p: XMLParser, didStartElement e: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String]) {
        if e == "si" { current = "" }
        if e == "t" { inT = true }
    }

    func parser(_ p: XMLParser, foundCharacters s: String) { if inT { current += s } }

    func parser(_ p: XMLParser, didEndElement e: String, namespaceURI: String?, qualifiedName: String?) {
        if e == "t" { inT = false }
        if e == "si" { strings.append(current) }
    }
}

private func readSheet(_ data: Data, shared: [String]) throws -> ImportTable {
    let d = SheetParser(shared: shared)
    try runParser(data, d)
    return d.rows
}

private final class SheetParser: NSObject, XMLParserDelegate {
    let shared: [String]
    var rows: ImportTable = []
    private var rowIndex = 0
    private var rowNumber = 0
    private var cells: [Int: String] = [:]
    private var cellCol = 0
    private var cellType = ""
    private var v: String?
    private var inline = ""
    private var text: String?
    private var inV = false
    private var inT = false

    init(shared: [String]) { self.shared = shared }

    func parser(_ p: XMLParser, didStartElement e: String, namespaceURI: String?, qualifiedName: String?, attributes a: [String: String]) {
        switch e {
        case "row":
            rowIndex += 1
            rowNumber = a["r"].flatMap { Int($0) } ?? rowIndex
            cells = [:]
        case "c":
            cellCol = a["r"].flatMap { $0.isEmpty ? nil : colIndex($0) } ?? ((cells.keys.max() ?? -1) + 1)
            cellType = a["t"] ?? ""
            v = nil
            inline = ""
        case "v": inV = true
        case "t": inT = true
        default: break
        }
    }

    func parser(_ p: XMLParser, foundCharacters s: String) {
        if inV { v = (v ?? "") + s } else if inT { inline += s }
    }

    func parser(_ p: XMLParser, didEndElement e: String, namespaceURI: String?, qualifiedName: String?) {
        switch e {
        case "v": inV = false
        case "t": inT = false
        case "c":
            guard (0..<maxCols).contains(cellCol) else { break }
            switch cellType {
            case "s": cells[cellCol] = v.flatMap { Int($0) }.flatMap { shared.indices.contains($0) ? shared[$0] : nil } ?? ""
            case "inlineStr": cells[cellCol] = inline
            default:
                let s = v ?? ""
                cells[cellCol] = s.hasSuffix(".0") ? String(s.dropLast(2)) : s
            }
        case "row":
            if let last = cells.keys.max() { rows.append((rowNumber, (0...last).map { cells[$0] ?? "" })) }
        default: break
        }
    }
}

/// File mẫu dùng 7 cột; ô ngoài [0, maxCols) bỏ qua (tham chiếu lạ như "ZZZZZZ1" không tạo dòng khổng lồ).
private let maxCols = 100

/// Cột "AB12" → 27 (0 = A); không phải A–Z hoặc quá 3 chữ cái (vượt cột cuối của Excel) → -1.
private func colIndex(_ ref: String) -> Int {
    let letters = ref.uppercased().unicodeScalars.prefix { $0.value >= 65 && $0.value <= 90 }
    guard !letters.isEmpty, letters.count <= 3 else { return -1 }
    return letters.reduce(0) { $0 * 26 + Int($1.value) - 64 } - 1
}

private func runParser(_ data: Data, _ delegate: XMLParserDelegate) throws {
    let p = XMLParser(data: data)
    p.delegate = delegate
    if !p.parse() { throw XlsxError() }
}

// MARK: - Zip tối thiểu

/// Đọc vài tệp theo tên từ file zip trong bộ nhớ (stored hoặc deflate), không thêm thư viện.
/// shortcut: không hỗ trợ zip64 và mã hóa; file Excel/Sheets/Numbers xuất ra không dùng. Giới hạn 50 MB sau giải nén.
private func zipFiles(_ data: Data, names: Set<String>) throws -> [String: Data] {
    let b = [UInt8](data)
    func u16(_ o: Int) throws -> Int {
        guard o >= 0, o + 2 <= b.count else { throw XlsxError() }
        return Int(b[o]) | Int(b[o + 1]) << 8
    }
    func u32(_ o: Int) throws -> Int { try u16(o) | u16(o + 2) << 16 }

    // End Of Central Directory: 0x06054b50, nằm trong 64 KB + 22 byte cuối.
    var eocd = -1
    var o = b.count - 22
    while o >= max(0, b.count - 22 - 65535) {
        if try u32(o) == 0x0605_4B50 { eocd = o; break }
        o -= 1
    }
    guard eocd >= 0 else { throw XlsxError() }
    let count = try u16(eocd + 10)
    var p = try u32(eocd + 16)
    var out: [String: Data] = [:]
    for _ in 0..<count {
        guard try u32(p) == 0x0201_4B50 else { throw XlsxError() }
        let method = try u16(p + 10), csize = try u32(p + 20), usize = try u32(p + 24)
        let nameLen = try u16(p + 28), extraLen = try u16(p + 30), commentLen = try u16(p + 32)
        let local = try u32(p + 42)
        guard p + 46 + nameLen <= b.count else { throw XlsxError() }
        let name = String(decoding: b[(p + 46)..<(p + 46 + nameLen)], as: UTF8.self)
        p += 46 + nameLen + extraLen + commentLen
        guard names.contains(name) else { continue }

        guard try u32(local) == 0x0403_4B50, usize <= 50_000_000 else { throw XlsxError() }
        let start = try local + 30 + u16(local + 26) + u16(local + 28)
        guard start + csize <= b.count else { throw XlsxError() }
        let raw = b[start..<(start + csize)]
        switch method {
        case 0: out[name] = Data(raw)
        case 8:
            guard !raw.isEmpty else { throw XlsxError() }
            var dst = [UInt8](repeating: 0, count: max(usize, 1))
            let n = raw.withUnsafeBufferPointer { src in
                compression_decode_buffer(&dst, dst.count, src.baseAddress!, src.count, nil, COMPRESSION_ZLIB)
            }
            guard n == usize else { throw XlsxError() }
            out[name] = Data(dst.prefix(n))
        default: throw XlsxError()
        }
    }
    return out
}
