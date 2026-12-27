import Foundation
import Testing
@testable import DayHoc

/// Cùng ý với `CrashReportsTest` bên Android.
struct CrashReportsTests {
    @Test func dropsReasonKeepsNameAndStack() {
        let e = NSException(name: .invalidArgumentException, reason: "Học sinh Nguyễn Minh Anh 0912345678", userInfo: ["email": "a@example.com"])

        let out = CrashReports.withoutReason(e)

        #expect(out.name == .invalidArgumentException)
        #expect(out.reason == nil)
        #expect(out.userInfo == nil)
        #expect(out.callStackReturnAddresses == e.callStackReturnAddresses)
    }

    /// Câu lỗi Swift đi thẳng vào báo cáo sập, không lọc được.
    @Test func sourcesHaveNoTrapThatPrintsData() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "DayHoc")
        let files = try #require(FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil))
        var checked = 0
        for case let file as URL in files where file.pathExtension == "swift" && file.lastPathComponent != "CrashReports.swift" {
            let source = try String(contentsOf: file, encoding: .utf8)
            checked += 1
            #expect(!source.contains("try!") && !source.contains("uniqueKeysWithValues"), "\(file.lastPathComponent)")
            for line in source.split(separator: "\n") where line.contains("fatalError(") || line.contains("precondition") {
                #expect(!line.contains(#"\("#), "\(file.lastPathComponent): \(line)")
            }
        }
        #expect(checked > 50)
    }
}
