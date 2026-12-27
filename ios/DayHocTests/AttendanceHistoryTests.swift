import Foundation
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `AttendanceHistoryTest` bên Android.
@MainActor
final class AttendanceHistoryTests {
    private nonisolated func mark(_ status: String, _ note: String? = nil) -> AttendanceMarkDTO { AttendanceMarkDTO(status: status, note: note) }

    private nonisolated func row(_ id: String, _ before: AttendanceMarkDTO?, _ after: AttendanceMarkDTO, by: String? = "Cô Lan", at: String = "2026-11-12T13:15:00Z") -> AttendanceHistoryItemDTO {
        AttendanceHistoryItemDTO(id: id, studentName: "Lê Chi", changedAt: at, after: after, changedByName: by, before: before)
    }

    private nonisolated func editRow(_ id: String) -> AttendanceHistoryItemDTO { row(id, mark("present"), mark("late")) }

    private func makeModel(_ api: FakeService) -> AttendanceHistoryModel {
        let model = AttendanceHistoryModel(service: api, sessionId: "s1")
        Task { await model.load() }
        return model
    }

    @Test func chiLanSuaMoiThanhDong() {
        #expect(historyEdit(row("1", nil, mark("present"))) == nil)
        #expect(historyEdit(row("1", mark("present", " "), mark("present"))) == nil)
        let both = historyEdit(row("1", mark("present"), mark("late", " xe hỏng "), by: " "))!
        #expect(both.statusChanged && both.noteChanged)
        #expect(both.noteAfter == "xe hỏng")
        #expect(both.by == nil)
        let note = historyEdit(row("1", mark("late", "a"), mark("late", "b")))!
        #expect(!note.statusChanged)
        let odd = historyEdit(row("1", mark("present"), mark("remote"), at: "?"))!
        #expect(odd.to == "remote")
        #expect(odd.at == nil)
    }

    @Test func trangToanLanDauThiTuTaiTrangSau() async {
        let api = FakeService()
        api.setHistory { cursor in
            switch cursor {
            case nil: AttendanceHistoryDTO(items: [self.row("0", nil, self.mark("present"))], nextCursor: "c1")
            case "c1": AttendanceHistoryDTO(items: [self.editRow("1")], nextCursor: "c2")
            default: AttendanceHistoryDTO(items: [self.editRow("1"), self.editRow("2")], nextCursor: nil)
            }
        }
        let vm = makeModel(api)
        await runPending()
        #expect(vm.edits?.map(\.id) == ["1"])
        await vm.load()
        await vm.load()
        await runPending()
        #expect(vm.edits?.map(\.id) == ["1", "2"])
        #expect(api.historyCursors.map { $0 } == [nil, "c1", "c2"])
        await vm.load()
        await runPending()
        #expect(api.historyCursors.count == 3)
    }

    @Test func trongLoiTrangDauLoiTrangSauGiuDanhSach() async {
        let api = FakeService()
        api.setHistory { _ in throw APIError(kind: .offline) }
        let vm = makeModel(api)
        await runPending()
        #expect(vm.edits == nil)
        #expect(vm.error?.kind == .offline)
        api.setHistory { cursor in
            if cursor == nil { return AttendanceHistoryDTO(items: [self.editRow("1")], nextCursor: "c1") }
            throw APIError(kind: .timeout)
        }
        await vm.load()
        await runPending()
        await vm.load()
        await runPending()
        #expect(vm.edits?.count == 1)
        #expect(vm.error?.kind == .timeout)

        api.setHistory { _ in AttendanceHistoryDTO(items: [self.row("0", nil, self.mark("present"))], nextCursor: nil) }
        let empty = makeModel(api)
        await runPending()
        #expect(empty.edits == [])
    }

    @Test func serverTraMaiMotCursorThiKhongTaiVoHan() async {
        let api = FakeService()
        api.setHistory { _ in AttendanceHistoryDTO(items: [], nextCursor: "c") }
        let vm = makeModel(api)
        await runPending()
        #expect(api.historyCursors.count == 2)
        #expect(vm.edits == [])
    }

    @Test func dongLichSuChiCoKhiServerDaCoDiemDanh() {
        #expect(hasHistory("taught"))
        #expect(!hasHistory("planned"))
        #expect(!hasHistory("cancelled"))
    }

    @Test func chanSheetBaoLyDoChiXemUuTienHonNgoaiTuyen() {
        #expect(sessionSheetNote(readOnly: true, usingSaved: false, hasChange: true) == String(localized: "classSettings.readOnly"))
        #expect(sessionSheetNote(readOnly: true, usingSaved: false, hasChange: false) == String(localized: "session.sheet.note"))
        #expect(sessionSheetNote(readOnly: false, usingSaved: false, hasChange: true) == String(localized: "session.sheet.note"))
        // Đang dùng dữ liệu cũ (D4): khóa đổi lịch; lớp chỉ xem vẫn báo trước.
        #expect(sessionSheetNote(readOnly: false, usingSaved: true, hasChange: true) == String(localized: "session.sheet.locked"))
        #expect(sessionSheetNote(readOnly: false, usingSaved: true, hasChange: false) == String(localized: "session.sheet.note"))
        #expect(sessionSheetNote(readOnly: true, usingSaved: true, hasChange: true) == String(localized: "classSettings.readOnly"))
    }
}
