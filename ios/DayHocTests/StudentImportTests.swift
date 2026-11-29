import Foundation
import Testing
@testable import DayHoc

private func rows(_ r: ImportFileResult) -> [ImportRow] {
    guard case .ok(let rows) = r else { Issue.record("không phải .ok: \(r)"); return [] }
    return rows
}

private func fixture(_ name: String) throws -> Data {
    // Đọc theo đường dẫn nguồn: không phụ thuộc file có vào bundle test hay không.
    let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
    return try Data(contentsOf: dir.appendingPathComponent(name))
}

// Cùng ca với StudentImportFileTest bên Android.
struct StudentImportFileTests {
    @Test func xlsxReadsInlineStringsSerialDatesAndPhoneWithoutLeadingZero() throws {
        let result = rows(readImportFile(try fixture("import-sample.xlsx"), fileName: "hoc-sinh.xlsx"))
        #expect(result == [
            ImportRow(row: 2, fullName: "Lê Minh Khoa", dob: "05/03/2011", school: "THCS Lê Lợi", schoolClass: "9A", guardianPhone: "0912345678"),
            ImportRow(row: 4, fullName: "Trần Gia Hân", dob: "7/4/2012", school: "THCS Nguyễn Du", schoolClass: "9D", guardianName: "Trần Văn Nam", guardianPhone: "0987 654 321", note: "Học chiều"),
        ])
    }

    @Test func templateWithOnlyExampleRowIsEmpty() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("DayHoc/Resources/mau-nhap-hoc-sinh.xlsx")
        #expect(readImportFile(try Data(contentsOf: url), fileName: "mau.xlsx") == .failed(.empty))
    }

    @Test func csvSemicolonBomQuotesAndNewlineInCell() {
        let csv = "\u{FEFF}Họ tên;SĐT phụ huynh;Ghi chú\r\nAn;0912345678;\"Ghi \"\"đặc biệt\"\";\nhai dòng\"\r\n\r\nBình;;\r\n"
        #expect(rows(readImportFile(Data(csv.utf8), fileName: "ds.csv")) == [
            ImportRow(row: 2, fullName: "An", guardianPhone: "0912345678", note: "Ghi \"đặc biệt\";\nhai dòng"),
            ImportRow(row: 5, fullName: "Bình"),
        ])
    }

    @Test func withoutNameHeaderFollowsTemplateOrder() {
        #expect(rows(readImportFile(Data("A,B,C\nAn,01/02/2010,THCS X\n".utf8), fileName: "ds.csv"))
            == [ImportRow(row: 2, fullName: "An", dob: "01/02/2010", school: "THCS X")])
    }

    @Test func tooManyRowsUnknownFileAndEmpty() {
        let many = "Họ tên\n" + (1...1001).map { "HS \($0)" }.joined(separator: "\n")
        #expect(readImportFile(Data(many.utf8), fileName: "a.csv") == .failed(.tooMany))
        #expect(readImportFile(Data([1, 2, 3]), fileName: "a.pdf") == .failed(.unreadable))
        #expect(readImportFile(Data("Họ tên\n".utf8), fileName: "a.csv") == .failed(.empty))
        #expect(readImportFile(Data("PK garbage".utf8), fileName: "a.xlsx") == .failed(.unreadable))
    }
}

@MainActor
struct StudentImportModelTests {
    private let csv = Data("Họ tên,SĐT phụ huynh\nLê Chi,0912345678\n,0900000000\nTrần Bình,\n".utf8)

    private func committed(_ api: FakeClassesAPI) -> [[Int]] { api.importBodies.filter(\.commit).map { $0.rows.map(\.row) } }

    @Test func previewThenEditInvalidRowReChecks() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        #expect(m.invalid.map(\.row) == [3])
        #expect(m.valid.map(\.row) == [2, 4])

        var fixed = m.row(3)!
        fixed.fullName = "Phạm Dũng"
        await m.edit(fixed)
        #expect(m.invalid.isEmpty)
        #expect(api.calls == ["import:preview", "import:preview"])
        #expect(api.importKeys[0] != api.importKeys[1])
    }

    @Test func commitSendsOnlyValidRowsAndRetryKeepsKey() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        api.fail = { $0 == "import:commit" ? APIError(kind: .offline) : nil }
        await m.commit()
        #expect(m.message == String(localized: "error.offline"))
        api.fail = { _ in nil }
        await m.commit()

        #expect(committed(api) == [[2, 4], [2, 4]])
        #expect(Set(api.importKeys.suffix(2)).count == 1)
        #expect(m.done == 2)
    }

    @Test func planExceededBlocksCommit() async {
        let api = FakeClassesAPI()
        let base = api.importResult
        api.importResult = { req in
            let r = base(req)
            return StudentImportResultDTO(
                committed: r.committed, total: r.total, valid: r.valid, invalid: r.invalid, rows: r.rows,
                plan: ImportPlanDTO(limit: 20, current: 19, adding: 2, exceeds: true)
            )
        }
        let m = StudentImportModel(source: api, classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        await m.commit()
        #expect(api.calls == ["import:preview"])
        #expect(m.done == nil)
    }

    @Test func staleCommitReChecksPreview() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        api.fail = { $0 == "import:commit" ? APIError(kind: .http, status: 422, code: "VALIDATION_FAILED") : nil }
        await m.commit()
        #expect(m.message == String(localized: "import.errorChanged"))
        #expect(api.calls == ["import:preview", "import:commit", "import:preview"])
    }

    @Test func unreadableFileReportsReasonWithoutCallingServer() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, classId: "c1")
        await m.load(Data([1, 2]), fileName: "a.pdf")
        #expect(m.fileError == .unreadable)
        #expect(api.calls.isEmpty)
    }
}
