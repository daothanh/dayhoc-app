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

    @Test func csvNotUtf8AsksForCsvUtf8BomStripped() {
        // "Họ tên" theo Windows-1258/1252: byte 0xCD... không phải UTF-8 hợp lệ.
        let latin = Data([0x48, 0x6F, 0x20, 0x74, 0xEA, 0x6E, 0x0A, 0x41, 0x6E, 0xE0, 0x0A])
        #expect(readImportFile(latin, fileName: "ds.csv") == .failed(.notUtf8))
        let bom = Data([0xEF, 0xBB, 0xBF]) + Data("Họ tên\nAn\n".utf8)
        #expect(rows(readImportFile(bom, fileName: "ds.csv")) == [ImportRow(row: 2, fullName: "An")])
    }

    @Test func headerFoundBelowTitleRowsWithinFirstTen() {
        let csv = "DANH SÁCH HỌC SINH,\nNăm học 2026-2027,\n,\nSĐT phụ huynh,Họ tên\n0912345678,An\n"
        #expect(rows(readImportFile(Data(csv.utf8), fileName: "ds.csv")) == [ImportRow(row: 5, fullName: "An", guardianPhone: "0912345678")])
        // Dòng chỉ có một ô giống "tên" (em tên Tên) không phải tiêu đề.
        #expect(rows(readImportFile(Data("A,B\nLê Tên,01/02/2010\n".utf8), fileName: "ds.csv"))
            == [ImportRow(row: 2, fullName: "Lê Tên", dob: "01/02/2010")])
        // Tiêu đề nằm sau 10 dòng đầu: không nhận, dòng 1 là tiêu đề, cột theo file mẫu.
        let late = String(repeating: "x\n", count: 10) + "Họ tên\nAn\n"
        #expect(rows(readImportFile(Data(late.utf8), fileName: "ds.csv")).first == ImportRow(row: 2, fullName: "x"))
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
        let m = StudentImportModel(source: api, plan: testPlanClient(), classId: "c1")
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
        let m = StudentImportModel(source: api, plan: testPlanClient(), classId: "c1")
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

    @Test func planExceededOpensDialogWithoutCommitThenTrialImports() async {
        let api = FakeClassesAPI()
        let base = api.importResult
        api.importResult = { req in
            let r = base(req)
            return StudentImportResultDTO(
                committed: r.committed, total: r.total, valid: r.valid, invalid: r.invalid, rows: r.rows,
                plan: ImportPlanDTO(limit: 20, current: 19, adding: 2, exceeds: true), created: r.created, enrolled: r.enrolled
            )
        }
        let planApi = FakePlanAPI()
        let m = StudentImportModel(source: api, plan: PlanClient(api: planApi, sleep: { _ in }), classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        await m.commit()
        #expect(m.gate.dialog?.limit == PlanLimit(kind: .import, limit: 20, current: 19, over: 1, count: 2))
        #expect(!api.calls.contains("import:commit"))
        await m.gate.primary()
        #expect(api.calls.contains("import:commit"))
        #expect(m.done == 2)
        #expect(m.message == String(localized: "plan.savedImport"))
    }

    @Test func readOnlyClassCommitShowsReadOnlyMessage() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, plan: testPlanClient(), classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        api.fail = { $0 == "import:commit" ? APIError(kind: .http, status: 402, code: "READONLY_PLAN_LIMIT") : nil }
        await m.commit()
        #expect(m.message == String(localized: "classSettings.readOnly"))
        #expect(m.done == nil)
    }

    @Test func staleCommitReChecksPreview() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, plan: testPlanClient(), classId: "c1")
        await m.load(csv, fileName: "ds.csv")
        api.fail = { $0 == "import:commit" ? APIError(kind: .http, status: 422, code: "VALIDATION_FAILED") : nil }
        await m.commit()
        #expect(m.message == String(localized: "import.errorChanged"))
        #expect(api.calls == ["import:preview", "import:commit", "import:preview"])
    }

    @Test func unreadableFileReportsReasonWithoutCallingServer() async {
        let api = FakeClassesAPI()
        let m = StudentImportModel(source: api, plan: testPlanClient(), classId: "c1")
        await m.load(Data([1, 2]), fileName: "a.pdf")
        #expect(m.fileError == .unreadable)
        await m.load(fileName: "big.xlsx") { nil }
        #expect(m.fileError == .tooLarge)
        #expect(!m.loading)
        #expect(api.calls.isEmpty)
    }
}
