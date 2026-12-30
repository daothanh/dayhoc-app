import Foundation
import Testing
@testable import DayHoc

private let t0 = Date(timeIntervalSince1970: 1_794_487_200) // 2026-11-12T12:40:00Z

private extension GradeEntryModel {
    func cell(_ id: String) -> GradeCell { s.rows.first { $0.id == id }! }
    var scores: [String] { s.rows.map(\.scoreText) }
}

private extension GradesBody {
    static func scores(_ scale: Double = 10, _ cells: (String, Double?, Double?)...) -> GradesBody {
        GradesBody(expectedScale: scale, cells: cells.map { .init(studentId: $0.0, score: .init(base: $0.1, value: $0.2)) })
    }
}

/// Cùng ca kiểm thử với `GradeEntryViewModelTest` bên Android.
@MainActor
struct GradeEntryTests {
    private let api = FakeGrades([gradeItem()])
    private let cache = MemoryJsonCache()
    private let store: GradeDraftStore<KeptGrades>

    init() {
        cache.setNow(t0)
        store = GradeDraftStore(kind: "grade_draft", cache: cache, owner: OutboxOwner(userId: "u1", tenantId: "t1"))
        api.rows = [gradeRow("a", willNotify: true), gradeRow("b", 7, "Cũ"), gradeRow("c", status: "paused")]
    }

    private func entry(_ kept: KeptGrades? = nil, keep: (@Sendable (KeptGrades?) async -> Void)? = nil) -> GradeEntryModel {
        let store = store
        return GradeEntryModel(
            source: api, classId: "c1", className: "Toán 9A", item: gradeItem(), kept: kept, cache: cache, owner: { OutboxOwner(userId: "u1", tenantId: "t1") },
            timeZone: TimeZone(identifier: "Asia/Ho_Chi_Minh")!, now: { t0 }, writeDelay: .zero, keep: keep ?? { await store.keep($0) }
        )
    }

    private func opened(_ kept: KeptGrades? = nil) async -> GradeEntryModel {
        let m = entry(kept)
        await m.refresh()
        return m
    }

    /// Hệ thống dừng app rồi mở lại: chỉ còn những gì đã ghi xuống. `nil` = không có gì để mở lại.
    private func reborn(_ m: GradeEntryModel) async -> GradeEntryModel? {
        await m.settled()
        guard let kept = await store.load() else { return nil }
        #expect([kept.classId, kept.className] == ["c1", "Toán 9A"])
        return await opened(kept)
    }

    private func press(_ m: GradeEntryModel) async { #expect(await m.save() == nil) }

    private func change(_ id: String, _ edit: (inout GradebookRowDTO) -> Void) { edit(&api.rows[api.rows.firstIndex { $0.studentId == id }!]) }

    // MARK: Nhập và lưu

    @Test("A3 A4 lưu cả lớp, chỉ gửi ô đã sửa, ô trống không gửi")
    func saveClass() async {
        let m = await opened()
        #expect(!m.s.canSave && !m.s.unsaved)
        m.score("a", "8.5")
        m.score("c", "0")
        m.comment("b", "Mới")
        #expect(m.s.canSave && m.s.unsaved)
        await press(m)
        #expect(api.puts.single?.body == GradesBody(expectedScale: 10, cells: [
            .init(studentId: "a", score: .init(base: nil, value: 8.5)), .init(studentId: "b", comment: .init(base: "Cũ", value: "Mới")),
            .init(studentId: "c", score: .init(base: nil, value: 0)),
        ]))
        #expect(!m.s.unsaved && !m.s.saving)
        #expect(m.message == "Đã lưu điểm 3 em")
        #expect(m.s.item.gradedCount == 3 && m.s.item.scaleLocked)
    }

    @Test("A4 xóa điểm gửi null, trung bình lấy theo máy chủ, không đổi khi đang gõ")
    func clearScore() async {
        api.rows = [gradeRow("b", 7, average: 7)]
        let m = await opened()
        m.score("b", "")
        #expect(m.cell("b").row.average == 7)
        await press(m)
        #expect(api.rows.single?.score == nil)
        #expect(m.cell("b").scoreText == "")
    }

    @Test("A3 ô sai thì không gửi gì và trả về em đầu tiên sai")
    func badCellBlocks() async {
        let m = await opened()
        m.score("b", "12")
        m.score("c", "8,255")
        #expect(await m.save() == "b")
        #expect(api.puts.isEmpty && m.cell("b").scoreText == "12")
    }

    @Test("Bấm hai lần chỉ gửi một lần, đang lưu thì khóa mọi ô")
    func saveOnce() async {
        let gate = AsyncGate()
        api.onWrite = { await gate.wait() }
        let m = await opened()
        m.score("a", "8")
        let saving = [Task { await m.save() }, Task { await m.save() }]
        await eventually { api.puts.count == 1 }
        #expect(m.s.saving)
        m.score("a", "9")
        m.comment("a", "x")
        #expect(m.cell("a").scoreText == "8" && m.cell("a").commentText == "")
        await gate.open()
        for t in saving { _ = await t.value }
        #expect(api.puts.count == 1 && !m.s.saving)
    }

    @Test("Lớp chưa có học sinh là bảng rỗng, không phải lỗi")
    func emptyClass() async {
        api.rows = []
        let m = await opened()
        #expect(m.s.cells == [])
        #expect(!m.s.failed && !m.s.locked && !m.s.canSave)
    }

    @Test("L13 báo số phụ huynh và giờ gửi")
    func notifiesParents() async {
        api.parents = 12
        api.notifyAt = "2026-11-13T00:00:00Z"
        let m = await opened()
        m.score("a", "8")
        #expect(willNotify(m.s.rows))
        await press(m)
        #expect(m.message == "Đã lưu điểm 1 em · sẽ báo 12 phụ huynh lúc 07:00 ngày mai")
    }

    // MARK: Lệch

    @Test("A6 một em lệch thì không ghi em nào, chọn xong gửi lại khóa mới và đủ cả lớp")
    func conflictThenResend() async {
        let m = await opened()
        m.score("a", "8")
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await press(m)
        #expect(m.s.resolving && api.rows[0].score == nil)
        #expect(m.s.conflicts == [GradeConflict(studentId: "b", parts: [.score])])
        #expect(!m.s.canSave)
        m.choose("b", .score, .mine)
        #expect(m.s.canSave)
        await press(m)
        #expect(api.puts[0].key != api.puts[1].key)
        #expect(api.rows.map(\.score) == [8, 9, nil])
        #expect(!m.s.resolving && !m.s.unsaved)
        #expect(m.message == "Đã lưu điểm 2 em")
    }

    @Test("Lệch cả hai phần thì chọn độc lập")
    func bothPartsIndependent() async {
        let m = await opened()
        m.score("b", "9")
        m.comment("b", "Tôi")
        change("b") { ($0.score, $0.comment) = (6, "Họ") }
        await press(m)
        #expect(m.s.conflicts.single?.parts == [.score, .comment])
        m.choose("b", .score, .theirs)
        #expect(!m.s.canSave)
        m.choose("b", .comment, .mine)
        await press(m)
        #expect(api.puts.last?.body == GradesBody(expectedScale: 10, cells: [.init(studentId: "b", comment: .init(base: "Họ", value: "Tôi"))]))
        #expect(api.rows[1].score == 6 && api.rows[1].comment == "Tôi")
    }

    @Test("Chọn hết của máy khác thì không gửi gì")
    func allTheirs() async {
        let m = await opened()
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await press(m)
        m.choose("b", .score, .theirs)
        #expect(m.s.nothingToSend)
        await press(m)
        #expect(api.puts.count == 1)
        #expect(!m.s.resolving && !m.s.unsaved && m.message == nil)
        #expect(m.cell("b").scoreText == "6")
    }

    @Test("Quay lại từ màn chọn thì còn nguyên nội dung và lựa chọn, bấm lưu mở lại màn chọn")
    func leaveAndReturn() async {
        let m = await opened()
        m.score("a", "8")
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await press(m)
        m.choose("b", .score, .mine)
        m.leaveConflicts()
        #expect(!m.s.resolving && m.cell("a").scoreText == "8" && m.cell("b").scoreText == "9")
        await press(m)
        #expect(m.s.resolving && m.s.conflicts.single?.choices[.score] == .mine)
        #expect(api.puts.count == 1)
        // Sửa lại ô đó thì phải chọn lại.
        m.leaveConflicts()
        m.score("b", "9,5")
        #expect(m.s.conflicts.single?.choices.isEmpty == true)
        // Sửa về đúng giá trị của máy khác thì không còn gì để hỏi.
        m.score("b", "6")
        await press(m)
        #expect(!m.s.resolving)
        #expect(api.puts.last?.body == .scores(10, ("a", nil, 8)))
    }

    @Test("Lại lệch thì hiện lại màn với em lệch mới")
    func conflictAgain() async {
        let m = await opened()
        m.score("a", "8")
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await press(m)
        m.choose("b", .score, .mine)
        change("a") { $0.score = 1 }
        await press(m)
        #expect(m.s.resolving && m.s.conflicts.map(\.studentId) == ["a"])
        #expect(m.cell("b").scoreText == "9")
    }

    @Test("A17 chỉ có em vừa rời lớp thì ở lại, báo tên, lưu lại cho em còn lại")
    func onlyLeavers() async {
        let m = await opened()
        m.score("a", "8")
        m.score("c", "5")
        api.rows.removeAll { $0.studentId == "c" }
        await press(m)
        #expect(!m.s.resolving && m.s.left == ["Em c"])
        #expect(m.s.rows.map(\.id) == ["a", "b"] && api.rows[0].score == nil)
        await press(m)
        #expect(api.rows[0].score == 8 && m.s.left.isEmpty)
    }

    @Test("A17 vừa lệch vừa có em rời lớp thì màn chọn kèm tên em")
    func conflictAndLeaver() async {
        let m = await opened()
        m.score("b", "8")
        m.score("c", "5")
        api.rows = [gradeRow("a"), gradeRow("b", 6)]
        await press(m)
        #expect(m.s.resolving && m.s.left == ["Em c"])
        #expect(m.s.conflicts.map(\.studentId) == ["b"])
    }

    @Test("A19 máy kia sửa điểm, máy này sửa nhận xét thì giữ cả hai")
    func differentParts() async {
        let m = await opened()
        m.comment("b", "Tôi")
        change("b") { $0.score = 6 }
        await press(m)
        #expect(!m.s.resolving && api.rows[1].score == 6 && api.rows[1].comment == "Tôi")
        #expect(m.cell("b").scoreText == "6" && m.cell("b").commentText == "Tôi")
    }

    @Test("A20 đổi thang thì không ghi, giữ ô, kiểm lại giới hạn, lưu lại với thang và khóa mới")
    func scaleChanged() async {
        api.rows = [gradeRow("a"), gradeRow("b")]
        let m = await opened()
        m.score("a", "8")
        api.items = [gradeItem(scale: 5)]
        await press(m)
        #expect(m.s.scale == 5 && m.s.scaleFrom == 10 && api.rows[0].score == nil)
        #expect(await m.save() == "a")
        #expect(m.cell("a").scoreText == "8")
        m.score("a", "4")
        await press(m)
        #expect(api.puts[0].key != api.puts[1].key)
        #expect(api.puts.last?.body.expectedScale == 5 && m.s.scaleFrom == nil && api.rows[0].score == 4)
    }

    @Test("A20 tải lại bảng không đổi thang đã thấy khi còn ô chưa lưu")
    func reloadKeepsScale() async {
        api.rows = [gradeRow("a")]
        let m = await opened()
        m.score("a", "8")
        api.items = [gradeItem(scale: 100)]
        await m.refresh()
        #expect(m.s.scale == 10)
        await press(m)
        #expect(m.s.scale == 100 && m.s.scaleFrom == 10 && api.rows[0].score == nil)
    }

    @Test("A20 thang 10 thành 100 thì ô cũ vẫn hợp lệ, lưu lại với thang mới")
    func scaleGrows() async {
        let m = await opened()
        m.score("a", "8,5")
        api.items = [gradeItem(scale: 100)]
        await press(m)
        #expect(m.s.scaleFrom == 10 && m.s.scale == 100)
        #expect(m.cell("a").error(m.s.scale) == nil && api.rows[0].score == nil)
        m.score("a", "85")
        await press(m)
        #expect(api.puts.last?.body.expectedScale == 100 && api.rows[0].score == 85 && m.s.scaleFrom == nil)
    }

    @Test("Tải lại không đổi giá trị gốc nên vẫn báo lệch")
    func reloadKeepsBase() async {
        let m = await opened()
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await m.refresh()
        #expect(m.cell("b").scoreText == "9")
        await press(m)
        #expect(m.s.resolving)
    }

    @Test("A23 hai máy lưu cùng ô trống, máy sau được hỏi")
    func twoDevices() async {
        let (one, two) = (await opened(), await opened())
        one.score("a", "8")
        two.score("a", "9")
        await press(one)
        await press(two)
        #expect(api.rows[0].score == 8)
        #expect(two.s.resolving && two.s.conflicts.count == 1)
    }

    @Test("Lệch mà không còn gì để hỏi thì vẫn lấy giá trị mới, không báo thử lại sau")
    func staleWithNothingToAsk() async {
        let m = await opened()
        m.score("a", "8")
        // Máy khác vừa ghi đúng giá trị đang nhập.
        api.answers = [cellsStale([stale("a", ["score"], 8, "Tốt")])]
        await press(m)
        #expect(m.s.problem == nil && !m.s.resolving && !m.s.unsaved)
        #expect(m.cell("a").scoreText == "8" && m.cell("a").commentText == "Tốt")
        for bad in ["[]", #""x""#, #"[{"studentId":"la","reason":"stale","fields":["score"],"current":null}]"#] {
            m.score("a", "9")
            api.answers = [refusal(409, "CONFLICT_STALE", #"{"reason":"cells_stale","conflicts":\#(bad)}"#)]
            await press(m)
            #expect(m.s.problem == .later, "\(bad)")
        }
    }

    @Test("Lệch mà không còn gì để hỏi nhưng còn ô khác chưa lưu thì phải báo")
    func staleLeavesOtherCells() async {
        let m = await opened()
        m.score("a", "8")
        m.score("c", "5")
        api.answers = [cellsStale([stale("a", ["score"], 8, nil)])]
        await press(m)
        #expect(m.s.problem == .later && m.s.canSave)
        #expect(!m.cell("a").dirty && m.cell("c").scoreText == "5")
    }

    // MARK: Chưa rõ kết quả

    @Test("A7 A21 mất phản hồi rồi sửa thêm, gửi lại đúng lệnh cũ trước rồi mới gửi phần thêm")
    func lostThenEdited() async {
        api.loseNext = true
        api.parents = 2
        let m = await opened()
        m.score("a", "8")
        await press(m)
        #expect(m.s.unsure && m.s.canSave && m.s.problem == nil)
        m.score("a", "9")
        m.score("c", "5")
        await press(m)
        #expect(api.puts.count == 3)
        #expect(api.puts[0] == api.puts[1] && api.puts[1].key != api.puts[2].key)
        #expect(api.puts[2].body == .scores(10, ("a", 8, 9), ("c", nil, 5)))
        #expect(api.rows.map(\.score) == [9, 7, 5])
        #expect(!m.s.unsure && !m.s.unsaved && !m.s.resolving)
        #expect(m.message == "Đã lưu điểm 2 em · sẽ báo 4 phụ huynh")
    }

    @Test("A21 mất phản hồi rồi gõ lại như cũ, tải lại bảng vẫn giữ ý định")
    func lostThenReverted() async {
        api.loseNext = true
        let m = await opened()
        m.score("b", "8")
        await press(m)
        m.score("b", "7")
        await m.refresh()
        #expect(m.cell("b").scoreText == "7")
        await press(m)
        #expect(api.rows[1].score == 7 && m.cell("b").scoreText == "7")
    }

    @Test("Chưa rõ thì mọi lỗi không trả lời lệnh cũ đều vẫn là chưa rõ, giữ khóa")
    func stillUnsure() async {
        api.loseNext = true
        let m = await opened()
        m.score("a", "8")
        await press(m)
        api.answers = [
            noNetwork, refusal(401, "TOKEN_EXPIRED"), refusal(402, "READONLY_PLAN_LIMIT"), refusal(403, "FORBIDDEN"), refusal(409, "IDEMPOTENCY_IN_PROGRESS"),
            refusal(429, "RATE_LIMITED"), refusal(500, "INTERNAL_ERROR"),
        ]
        for _ in 0..<7 {
            await press(m)
            #expect(m.s.unsure && m.s.problem == nil)
        }
        await press(m)
        #expect(api.puts.count == 9 && api.puts.allSatisfy { $0 == api.puts[0] })
        #expect(!m.s.unsure)
    }

    @Test("5xx lần đầu là chưa rõ, chưa rời máy là chắc chắn chưa lưu")
    func firstFailure() async {
        api.answers = [refusal(503, "SERVICE_UNAVAILABLE")]
        let m = await opened()
        m.score("a", "8")
        await press(m)
        #expect(m.s.unsure)
        api.answers = [noNetwork]
        let other = await opened()
        other.score("a", "8")
        await press(other)
        #expect(!other.s.unsure && other.s.problem == .network)
        await press(other)
        #expect(api.puts[1] == api.puts[2] && other.s.problem == nil)
    }

    @Test("429 giữ khóa, sửa nội dung thì khóa mới, 422 thì thử lại sau")
    func refusedLater() async {
        api.answers = [refusal(429, "RATE_LIMITED"), refusal(429, "RATE_LIMITED"), refusal(422, "VALIDATION_FAILED")]
        let m = await opened()
        m.score("a", "8")
        await press(m)
        #expect(m.s.problem == .later)
        await press(m)
        #expect(api.puts[0] == api.puts[1])
        m.score("a", "9")
        await press(m)
        #expect(api.puts[1].key != api.puts[2].key)
        #expect(m.s.problem == .later && m.cell("a").scoreText == "9")
    }

    @Test("Lần trước đã lưu, phần sửa thêm bị lệch thì nói đã lưu bao nhiêu em")
    func partlySaved() async {
        api.loseNext = true
        let m = await opened()
        m.score("a", "8")
        await press(m)
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await press(m)
        #expect(m.s.resolving && m.s.savedBefore == 1)
        m.choose("b", .score, .mine)
        await press(m)
        #expect(m.message == "Đã lưu điểm 2 em" && m.s.savedBefore == 0)
    }

    @Test("Lần cũ bị từ chối vì lệch thì chưa gửi phần sửa thêm")
    func lostWasRefused() async {
        api.answers = [replyLost]
        let m = await opened()
        m.score("b", "9")
        await press(m)
        #expect(m.s.unsure)
        change("b") { $0.score = 6 }
        m.score("a", "8")
        await press(m)
        #expect(api.puts.count == 2)
        #expect(m.s.resolving && !m.s.unsure && m.s.savedBefore == 0)
    }

    /// Lưu a=8 mất phản hồi, rồi máy khác sửa a=6 và nhập c=5.
    private func lostThenOtherEdits() async -> GradeEntryModel {
        let m = await opened()
        api.loseNext = true
        m.score("a", "8")
        await press(m)
        #expect(m.s.unsure)
        change("a") { $0.score = 6 }
        change("c") { $0.score = 5 }
        return m
    }

    private func savedBook() async -> GradebookDTO? { await cache.load(GradebookDTO.self, kind: "gradebook/g1", userId: "u1", tenantId: "t1")?.value }

    @Test("Gửi lại lệnh chưa rõ, câu trả lời phát lại không đè lên bảng mới hơn")
    func replayDoesNotOverwrite() async {
        let m = await lostThenOtherEdits()
        await m.refresh()
        let (before, calls) = (await savedBook(), api.bookCalls)
        // Tải lại sau khi gửi thì hỏng: vẫn là bảng đã thấy, ghi rõ là bản cũ.
        api.onBook = { throw noNetwork }
        await press(m)
        #expect(api.bookCalls == calls + 1)
        #expect(m.scores == ["6", "7", "5"])
        #expect(await savedBook() == before)
        #expect(m.s.fromCache && m.s.offline && !m.s.unsaved && !m.s.saving)
        #expect(m.s.loadedAt == t0 && m.message == "Đã lưu điểm 1 em")
        api.onBook = {}
        await m.refresh()
        #expect(m.scores == ["6", "7", "5"] && !m.s.fromCache)
    }

    @Test("Gửi lại lệnh chưa rõ khi chưa tải lại thì tải lại ngay sau đó")
    func replayReloads() async {
        let m = await lostThenOtherEdits()
        await press(m)
        #expect(m.scores == ["6", "7", "5"])
        #expect(await savedBook()?.rows.map(\.score) == [6, 7, 5])
        #expect(!m.s.fromCache && !m.s.unsaved)
    }

    @Test("Gửi lại lệnh chưa rõ mà tải lại hỏng thì hiện kết quả của lệnh đó, ghi là bản cũ")
    func replayReloadFails() async {
        let m = await lostThenOtherEdits()
        let before = await savedBook()
        api.onBook = { throw refusal(500, "INTERNAL_ERROR") }
        await press(m)
        #expect(m.scores == ["8", "7", ""])
        #expect(m.s.fromCache)
        #expect(await savedBook() == before)
        // Bản cũ thì chỉ xem.
        m.score("b", "1")
        #expect(!m.s.unsaved)
    }

    @Test("Gửi lại lệnh chưa rõ kèm phần sửa thêm thì bảng theo câu trả lời mới")
    func replayWithMore() async {
        let m = await lostThenOtherEdits()
        m.comment("b", "Mới")
        await press(m)
        #expect(api.puts.count == 3 && m.scores == ["6", "7", "5"])
        #expect(m.cell("b").commentText == "Mới")
        #expect(await savedBook()?.rows.first?.score == 6)
    }

    @Test("Gửi lại lệnh chưa rõ, phần sửa thêm bị từ chối thì bảng vẫn được tải lại")
    func replayThenRefused() async {
        let m = await lostThenOtherEdits()
        m.comment("b", "Mới")
        api.answers = [nil, refusal(422, "VALIDATION_FAILED")]
        await press(m)
        #expect(m.scores == ["6", "7", "5"])
        #expect(m.cell("b").commentText == "Mới" && m.s.problem == .later)
    }

    @Test("Lớp thành chỉ xem khi đang chưa rõ và còn ô sai thì vẫn gửi lại được lệnh cũ")
    func closedWhileUnsure() async {
        api.loseNext = true
        let m = await opened()
        m.score("a", "8")
        await press(m)
        m.score("b", "12")
        for i in api.rows.indices { api.rows[i].editable = false }
        await m.refresh()
        #expect(m.s.problem == .readOnly)
        await press(m)
        #expect(api.puts.count == 2 && api.puts[0] == api.puts[1])
        #expect(!m.s.unsure && !m.s.canSave && m.cell("b").scoreText == "12")
    }

    // MARK: Lớp chỉ xem, em rời lớp, đầu điểm bị xóa

    @Test("A14 402 và class_archived giữa chừng thì khóa nút, giữ nội dung")
    func closedMidway() async {
        for (problem, answer) in [
            (EntryProblem.readOnly, refusal(402, "READONLY_PLAN_LIMIT")), (.archived, refusal(409, "CONFLICT_STALE", #"{"reason":"class_archived"}"#)),
        ] {
            api.answers = [answer]
            let m = await opened()
            m.score("a", "8")
            await press(m)
            #expect(m.s.problem == problem && !m.s.canSave && m.s.unsaved)
            m.score("a", "9")
            #expect(m.cell("a").scoreText == "8")
        }
    }

    @Test("A14 lớp chỉ xem thì khóa sẵn, nâng gói xong tải lại thì mở")
    func readOnlyClass() async {
        api.rows = [gradeRow("a", 8, editable: false)]
        let m = await opened()
        #expect(m.s.locked)
        m.score("a", "9")
        #expect(!m.s.unsaved && !m.s.canSave)
        api.rows = [gradeRow("a", 8)]
        await m.refresh()
        #expect(!m.s.locked)
        m.score("a", "9")
        #expect(m.s.canSave)
        // Đang nhập dở mà lớp thành chỉ xem: nội dung còn, nút khóa.
        api.rows = [gradeRow("a", 8, editable: false)]
        await m.refresh()
        #expect(m.s.problem == .readOnly && m.cell("a").scoreText == "9" && !m.s.canSave)
        api.rows = [gradeRow("a", 8)]
        await m.refresh()
        #expect(m.s.canSave)
    }

    @Test("A13 em đã rời lớp không nhập được")
    func leaverIsReadOnly() async {
        api.rows = [gradeRow("a"), gradeRow("z", 6, status: "left")]
        let m = await opened()
        m.score("z", "9")
        m.comment("z", "x")
        #expect(!m.s.unsaved && !m.s.locked)
    }

    @Test("404 khi lưu và khi mở là đầu điểm đã bị xóa")
    func itemGone() async {
        let m = await opened()
        m.score("a", "8")
        api.items = []
        await press(m)
        #expect(m.s.gone && m.s.unsaved)
        let fresh = await opened()
        #expect(fresh.s.gone && !fresh.s.unsaved)
    }

    // MARK: Mất mạng

    @Test("L11 mất mạng thì xem bản lưu, có mạng lại thì nhập được")
    func offlineCopy() async {
        _ = await opened()
        api.onBook = { throw noNetwork }
        let m = await opened()
        #expect(m.s.fromCache && m.s.offline && m.s.loadedAt == t0 && m.s.rows.count == 3)
        m.score("a", "8")
        #expect(!m.s.unsaved)
        api.onBook = {}
        await m.refresh()
        #expect(!m.s.fromCache && !m.s.offline)
        m.score("a", "8")
        #expect(m.s.canSave)
    }

    @Test("Chưa từng mở mà mất mạng hoặc lỗi máy chủ thì báo lỗi")
    func nothingToShow() async {
        api.onBook = { throw noNetwork }
        let m = await opened()
        #expect(m.s.failed && m.s.offline)
        api.onBook = { throw refusal(500, "INTERNAL_ERROR") }
        await m.refresh()
        #expect(m.s.failed && !m.s.offline)
    }

    @Test("Mất mạng khi đang nhập thì ô vẫn sửa được")
    func offlineWhileTyping() async {
        let m = await opened()
        m.score("a", "8")
        api.onBook = { throw noNetwork }
        await m.refresh()
        #expect(!m.s.fromCache && !m.s.failed && m.message == nil)
        m.score("a", "9")
        #expect(m.cell("a").scoreText == "9")
    }

    @Test("Kết quả tải muộn không đè lên bảng vừa lưu")
    func lateLoad() async {
        let m = await opened()
        let gate = AsyncGate()
        api.onBook = { await gate.wait() }
        let late = Task { await m.refresh() }
        await eventually { api.bookCalls == 2 }
        m.score("a", "8")
        await press(m)
        change("a") { $0.score = nil }
        await gate.open()
        await late.value
        #expect(m.cell("a").scoreText == "8" && !m.s.unsaved && !m.s.loading)
    }

    // MARK: App bị dừng

    @Test("A22 L11 dựng lại app thì còn nguyên ô, giá trị gốc, thang, kể cả khi mất mạng")
    func rebornKeepsEdits() async throws {
        let m = await opened()
        m.score("b", "9")
        m.comment("a", "Tốt")
        api.onBook = { throw noNetwork }
        api.items = [gradeItem(scale: 100)]
        let again = try #require(await reborn(m))
        #expect(!again.s.failed && !again.s.fromCache && !again.s.unsure)
        #expect(again.cell("b").scoreText == "9" && again.cell("a").commentText == "Tốt" && again.s.scale == 10)
        again.score("b", "8")
        #expect(again.cell("b").scoreText == "8")
        // Máy khác đã sửa trong lúc đó thì vẫn báo lệch.
        api.items = [gradeItem()]
        api.onBook = {}
        change("b") { $0.score = 6 }
        await again.refresh()
        await press(again)
        #expect(again.s.resolving)
    }

    @Test("A22 app bị dừng lúc đang gửi thì là chưa rõ, không tự gửi, gửi lại cùng khóa")
    func rebornWhileSending() async throws {
        let gate = AsyncGate()
        api.onWrite = { await gate.wait() }
        let m = await opened()
        m.score("a", "8")
        let sending = Task { await m.save() }
        await eventually { api.puts.count == 1 }
        let kept = try #require(await store.load())
        api.onWrite = {}
        let again = await opened(kept)
        #expect(again.s.unsure && again.s.unsaved && !again.s.saving && api.puts.count == 1)
        await press(again)
        #expect(api.puts[0] == api.puts[1] && api.rows[0].score == 8)
        await gate.open()
        _ = await sending.value
    }

    @Test("A22 dựng lại giữa màn chọn thì còn lựa chọn")
    func rebornWhileChoosing() async throws {
        let m = await opened()
        m.score("b", "9")
        change("b") { $0.score = 6 }
        await press(m)
        m.choose("b", .score, .mine)
        let again = try #require(await reborn(m))
        #expect(again.s.resolving && again.s.canSave)
        await press(again)
        #expect(api.rows[1].score == 9)
    }

    @Test("Nháp tách theo người dùng, mất khi bỏ thay đổi hoặc lưu xong")
    func draftLifetime() async throws {
        let m = await opened()
        m.comment("a", "Bí mật")
        await m.settled()
        #expect(await store.load()?.cells.first?.commentText == "Bí mật")
        let other = GradeDraftStore<KeptGrades>(kind: "grade_draft", cache: cache, owner: OutboxOwner(userId: "u2", tenantId: "t1"))
        #expect(await other.load() == nil)
        await press(m)
        #expect(await reborn(m) == nil)
        m.comment("a", "Khác")
        await m.settled()
        m.discard()
        #expect(await reborn(m) == nil && !m.s.unsaved)
        #expect(await opened().cell("a").commentText == "Bí mật")
    }

    @Test("Mở mới màn không lấy lại nháp cũ")
    func freshOpenForgetsDraft() async {
        let m = await opened()
        m.score("a", "8")
        await m.settled()
        let fresh = await opened()
        #expect(!fresh.s.unsaved)
        #expect(await reborn(fresh) == nil)
    }

    @Test("Đăng xuất rồi thì không ghi nháp nữa")
    func signedOut() async {
        let m = await opened()
        await m.settled()
        cache.setUser(nil)
        m.score("a", "8")
        await m.settled()
        cache.setUser("u2")
        #expect(await store.load() == nil)
        #expect(!cache.entries.values.contains { $0.json.contains("\"text\"") })
    }

    @Test("A10 bỏ thay đổi thì quên cả lệnh chưa rõ")
    func discardForgetsCommand() async {
        api.loseNext = true
        let m = await opened()
        m.score("a", "8")
        await press(m)
        #expect(m.s.unsaved)
        m.discard()
        #expect(!m.s.unsaved && !m.s.unsure)
        await m.refresh()
        #expect(m.cell("a").scoreText == "8" && api.puts.count == 1)
    }

    @Test("Lô quá lớn thì báo rõ, chưa gửi gì, nội dung còn nguyên")
    func batchTooBig() async {
        api.rows = (0..<501).map { gradeRow("s\($0)") }
        let m = await opened()
        for r in api.rows { m.score(r.studentId, "8") }
        await press(m)
        #expect(m.s.problem == .tooBig && api.puts.isEmpty)
        m.score("s0", "")
        await press(m)
        #expect(api.puts.single?.body.cells.count == 500 && !m.s.unsaved)
    }

    @Test("Ghi nháp xong mới gửi, nháp mới không bị nháp cũ đè")
    func draftBeforeSend() async {
        let (gate, kept) = (AsyncGate(), Kept())
        let m = entry(keep: { draft in
            await gate.wait()
            await kept.add(draft)
        })
        await m.refresh()
        m.score("a", "8")
        try? await Task.sleep(for: .milliseconds(20))
        m.score("a", "9")
        let sending = Task { await m.save() }
        await eventually { m.s.saving }
        try? await Task.sleep(for: .milliseconds(50))
        #expect(api.puts.isEmpty)
        var atSend: KeptGrades?
        api.onWrite = { atSend = await kept.all.last ?? nil }
        api.answers = [replyLost]
        await gate.open()
        _ = await sending.value
        #expect(atSend?.command?.maybeSent == true && atSend?.cells.first?.scoreText == "9")
        await m.settled()
        #expect(await kept.all.last??.cells.first?.scoreText == "9")
    }

    private actor Kept {
        private(set) var all: [KeptGrades?] = []
        func add(_ k: KeptGrades?) { all.append(k) }
    }

    /// Ghi lại nó đang được mã hóa ở luồng nào.
    private struct Probe: Codable, Sendable {
        let slow: Bool
        init(slow: Bool) { self.slow = slow }
        func encode(to encoder: any Encoder) throws {
            #expect(!Thread.isMainThread)
            if slow { Thread.sleep(forTimeInterval: 0.2) }
            var c = encoder.singleValueContainer()
            try c.encode(slow)
        }
        init(from decoder: any Decoder) throws { slow = try decoder.singleValueContainer().decode(Bool.self) }
    }

    @Test("Mã hóa nháp ngoài luồng chính, bản lớn mã hóa lâu không đè lần xóa sau nó")
    func encodesOffMainInOrder() async {
        let probes = GradeDraftStore<Probe>(kind: "probe", cache: cache, owner: OutboxOwner(userId: "u1", tenantId: "t1"))
        let big = Task { await probes.keep(Probe(slow: true)) }
        try? await Task.sleep(for: .milliseconds(50))
        await probes.keep(nil)
        await big.value
        #expect(await probes.load() == nil)
    }
}
