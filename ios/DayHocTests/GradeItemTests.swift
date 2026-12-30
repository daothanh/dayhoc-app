import Foundation
import Testing
@testable import DayHoc

private let today = "2026-11-12"

private extension GradeItemModel {
    func name(_ v: String) { update { $0.name = v } }
}

/// Cùng ca kiểm thử với `GradeItemViewModelTest` bên Android.
@MainActor
struct GradeItemTests {
    private let api = FakeGrades([gradeItem()])
    private let store = GradeDraftStore<KeptGradeItem>(kind: "grade_item_form", cache: MemoryJsonCache(), owner: OutboxOwner(userId: "u1", tenantId: "t1"))

    private func form(_ item: GradeItemDTO? = nil) -> GradeItemModel {
        let store = store
        return GradeItemModel(source: api, classId: "c1", className: "Toán 9A", item: item, today: today) { await store.keep($0) }
    }

    /// App bị dừng rồi mở lại sang ngày hôm sau: chỉ còn những gì đã ghi xuống. `nil` = không có form nào để mở lại.
    private func reborn(_ m: GradeItemModel) async -> GradeItemModel? {
        await m.settled()
        guard let kept = await store.load() else { return nil }
        #expect([kept.classId, kept.className] == ["c1", "Toán 9A"])
        let store = store
        return GradeItemModel(source: api, classId: kept.classId, className: kept.className, item: nil, today: "2026-11-13", kept: kept) { await store.keep($0) }
    }

    @Test("A1 tạo với mặc định, bấm hai lần chỉ gửi một lần")
    func createOnce() async {
        let m = form()
        #expect(!m.unsaved)
        #expect(await !m.save())
        #expect(m.errors == [.name: .nameEmpty] && api.writes.isEmpty)
        m.name("Giữa kỳ")
        #expect(m.unsaved && m.errors.isEmpty)
        async let first = m.save()
        async let second = m.save()
        _ = await (first, second)
        #expect(api.writes.single?.body == GradeItemBody(name: "Giữa kỳ", kind: "test", date: today, scale: 10, weight: 1))
        #expect(m.done == .saved && !m.unsaved)
    }

    @Test("Đang gửi thì khóa mọi ô")
    func lockedWhileSending() async {
        let gate = AsyncGate()
        api.onWrite = { await gate.wait() }
        let m = form()
        m.name("A")
        let saving = Task { await m.save() }
        await eventually { api.writes.count == 1 }
        #expect(m.sending == .save)
        m.name("B")
        #expect(m.fields.name == "A")
        await gate.open()
        _ = await saving.value
        #expect(m.done == .saved)
    }

    @Test("Sửa chưa đổi gì thì nút lưu tắt, đổi lại như cũ cũng tắt")
    func nothingChanged() async {
        let m = form(gradeItem())
        #expect(!m.canSave && !m.unsaved)
        m.name("Khác")
        #expect(m.canSave && m.unsaved)
        m.name("Kiểm tra 15 phút")
        #expect(!m.canSave && !m.unsaved)
        m.update { $0.weight = "2" }
        await m.save()
        #expect(api.writes.single?.body == GradeItemBody(weight: 2))
    }

    @Test("Chưa rời máy thì chắc chắn chưa lưu, gửi lại cùng khóa, sửa nội dung thì khóa mới")
    func neverLeftDevice() async {
        api.answers = [noNetwork, noNetwork]
        let m = form()
        m.name("A")
        await m.save()
        #expect(m.problem == .network && !m.saveUnsure && m.fields.name == "A")
        await m.save()
        m.name("B")
        await m.save()
        #expect(api.writes[0].key == api.writes[1].key && api.writes[1].key != api.writes[2].key)
        #expect(m.done == .saved)
        #expect(api.items.filter { $0.name == "B" }.count == 1)
    }

    @Test("Mất phản hồi khi tạo rồi sửa thêm thì không tạo hai đầu điểm")
    func lostCreateThenEdit() async {
        api.loseNext = true
        let m = form()
        m.name("A")
        await m.save()
        #expect(m.saveUnsure && m.unsure && m.problem == nil)
        m.name("B")
        await m.save()
        #expect(api.writes.map(\.op) == ["create", "create", "update"])
        #expect(api.writes[0] == api.writes[1] && api.writes[1].key != api.writes[2].key)
        #expect(api.writes[2].body == GradeItemBody(name: "B"))
        #expect(api.items.map(\.name) == ["Kiểm tra 15 phút", "B"])
        #expect(m.done == .saved)
    }

    @Test("Chưa rõ thì chưa rời máy, 401, 402, 403, 429, 5xx, đang xử lý vẫn là chưa rõ và giữ khóa")
    func stillUnsure() async {
        api.loseNext = true
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        api.answers = [
            noNetwork, refusal(401, "TOKEN_EXPIRED"), refusal(402, "READONLY_PLAN_LIMIT"), refusal(403, "FORBIDDEN"),
            refusal(409, "IDEMPOTENCY_IN_PROGRESS"), refusal(429, "RATE_LIMITED"), refusal(500, "INTERNAL_ERROR"),
        ]
        for i in 0..<7 {
            await m.save()
            #expect(m.saveUnsure && m.canSave && m.problem == nil, "lần \(i)")
        }
        await m.save()
        #expect(m.done == .saved)
        #expect(Set(api.writes.map(\.key)).count == 1)
    }

    @Test("Chưa rõ rồi bị từ chối hẳn thì là chưa lưu, chưa gửi phần sửa thêm, lần sau khóa mới")
    func unsureThenRefused() async {
        api.answers = [replyLost, refusal(422, "VALIDATION_FAILED")]
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        m.name("B")
        await m.save()
        #expect(api.writes.count == 2 && !m.saveUnsure && m.problem == .later)
        await m.save()
        #expect(api.writes[1].key != api.writes[2].key)
        #expect(api.writes[2].body == GradeItemBody(name: "B"))
    }

    @Test("Lần trước đã lưu, phần sửa thêm không lưu được thì nói rõ")
    func partlySaved() async {
        api.loseNext = true
        let m = form()
        m.name("A")
        await m.save()
        m.name("B")
        api.answers = [nil, refusal(422, "VALIDATION_FAILED")]
        await m.save()
        #expect(m.problem == .partly && m.base?.name == "A" && m.fields.name == "B" && m.dirty)
    }

    @Test("A2 đã có điểm thì không đổi được thang, hệ số vẫn đổi được")
    func scaleLocked() async {
        let item = gradeItem(graded: 2)
        api.items = [item]
        let m = form(item)
        m.update { ($0.scale, $0.weight) = ("100", "2") }
        #expect([m.fields.scale, m.fields.weight] == ["10", "2"])
        await m.save()
        #expect(api.writes.single?.body == GradeItemBody(weight: 2))
    }

    @Test("A2 máy khác vừa nhập điểm thì trả thang cũ, khóa ô, giữ ô khác, lưu lại được")
    func gradedElsewhere() async {
        api.items = [gradeItem(graded: 4, left: 1, comments: 2)]
        let m = form(gradeItem())
        m.update { ($0.name, $0.scale) = ("Mới", "100") }
        await m.save()
        #expect(m.problem == .scaleKept)
        #expect([m.fields.name, m.fields.scale] == ["Mới", "10"])
        #expect(m.base.map { [$0.gradedCount, $0.gradedLeftCount, $0.commentCount] } == [4, 1, 2])
        #expect(m.base?.scaleLocked == true)
        await m.save()
        #expect(api.writes.last?.body == GradeItemBody(name: "Mới"))
        #expect(api.writes[0].key != api.writes[1].key && m.done == .saved)
    }

    @Test("A14 lớp vừa thành chỉ xem hoặc lưu trữ thì khóa nút, giữ nội dung", arguments: [
        (refusal(402, "READONLY_PLAN_LIMIT"), GradeProblem.readOnly),
        (refusal(409, "CONFLICT_STALE", #"{"reason":"class_archived"}"#), GradeProblem.archived),
    ])
    func classClosed(answer: APIError, problem: GradeProblem) async {
        let m = form(gradeItem())
        m.name("A")
        api.answers = [answer]
        await m.save()
        #expect(m.problem == problem && !m.canSave && m.unsaved)
        m.askDelete()
        #expect(!m.confirmDelete)
    }

    @Test("Sửa đầu điểm vừa bị xóa ở máy khác thì báo đã bị xóa")
    func goneElsewhere() async {
        api.answers = [refusal(404, "NOT_FOUND")]
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        #expect(m.gone && m.dirty && m.done == nil)
    }

    @Test("A12 xóa chưa có điểm gửi ngay, có điểm gửi force")
    func deleteForce() async {
        let m = form(gradeItem())
        m.askDelete()
        #expect(m.confirmDelete)
        m.keepItem()
        #expect(api.writes.isEmpty && !m.confirmDelete)
        m.askDelete()
        async let first: Void = m.delete()
        async let second: Void = m.delete()
        _ = await (first, second)
        #expect(api.writes.single?.force == false && m.done == .deleted)

        let graded = gradeItem("g9", graded: 3)
        api.items = [graded]
        let other = form(graded)
        await other.delete()
        #expect(api.writes.last?.force == true && other.done == .deleted)
    }

    @Test("A12 vừa có điểm lúc xóa thì hỏi lại với số em mới, không tự xóa")
    func gradedBeforeDelete() async {
        api.items = [gradeItem(graded: 5, left: 1)]
        let m = form(gradeItem())
        await m.delete()
        #expect(m.confirmDelete && m.base?.gradedCount == 5 && m.base?.gradedLeftCount == 1)
        #expect(api.writes.count == 1 && m.done == nil)
        await m.delete()
        #expect(api.writes.map(\.force) == [false, true] && api.writes[0].key != api.writes[1].key)
        #expect(m.done == .deleted)
    }

    @Test("Xóa mất phản hồi thì thử lại cùng khóa, chưa rời máy thì báo chưa xóa")
    func lostDelete() async {
        api.answers = [noNetwork]
        let m = form(gradeItem())
        await m.delete()
        #expect(m.deleteProblem == .network && !m.deleteUnsure)
        api.loseNext = true
        await m.delete()
        #expect(m.deleteUnsure && m.unsaved)
        await m.delete()
        #expect(Set(api.writes.map(\.key)).count == 1 && m.done == .deleted)
    }

    @Test("Xóa đầu điểm máy khác đã xóa thì coi như xong")
    func deletedElsewhere() async {
        api.answers = [refusal(404, "NOT_FOUND")]
        let m = form(gradeItem())
        await m.delete()
        #expect(m.done == .deleted)
    }

    @Test("L11 dựng lại app giữa form thêm thì còn nguyên nội dung")
    func restoreAddForm() async throws {
        let m = form()
        #expect(await reborn(m) == nil)
        m.update { $0 = GradeFields(name: "Giữa kỳ", kind: "homework", date: "2026-11-09", scale: "8,", weight: "2") }
        let again = try #require(await reborn(m))
        #expect(again.fields == m.fields && again.unsaved && !again.unsure)
        // Trở về đúng nội dung lúc mở form thì không còn gì để hỏi hay để giữ.
        again.update { $0 = GradeFields(date: today) }
        #expect(!again.unsaved)
        #expect(await reborn(again) == nil)
    }

    @Test("L11 dựng lại app giữa form sửa thì giữ bản gốc, chỉ gửi trường đổi")
    func restoreEditForm() async throws {
        let m = form(gradeItem())
        m.name("Tên mới")
        let again = try #require(await reborn(m))
        #expect(again.base == gradeItem())
        await again.save()
        #expect(api.writes.single?.body == GradeItemBody(name: "Tên mới") && again.done == .saved)
    }

    @Test("L11 dựng lại khi lệnh tạo chưa rõ thì gửi lại đúng khóa cũ, không tạo trùng")
    func restoreUnsureCreate() async throws {
        api.loseNext = true
        let m = form()
        m.name("A")
        await m.save()
        m.name("B")
        let again = try #require(await reborn(m))
        #expect(again.saveUnsure && again.canSave && again.fields.name == "B")
        await again.save()
        #expect(api.writes.map(\.op) == ["create", "create", "update"] && api.writes[0] == api.writes[1])
        #expect(api.items.map(\.name) == ["Kiểm tra 15 phút", "B"] && again.done == .saved)
    }

    @Test("L11 app bị dừng lúc đang gửi thì là chưa rõ, gửi lại cùng khóa")
    func restoreMidSend() async throws {
        let gate = AsyncGate()
        api.onWrite = { await gate.wait() }
        let m = form()
        m.name("A")
        let dying = Task { await m.save() }
        await eventually { api.writes.count == 1 }
        // Lệnh phải nằm trên máy TRƯỚC khi gửi, không đợi thêm lần ghi nào.
        #expect(await store.load()?.save?.maybeSent == true)
        let again = try #require(await reborn(m))
        #expect(again.saveUnsure && again.sending == nil)
        api.onWrite = {}
        await again.save()
        #expect(api.writes[0] == api.writes[1] && again.done == .saved)
        await gate.open()
        _ = await dying.value
    }

    @Test("L11 app bị dừng lúc đang gửi lệnh xóa thì là chưa rõ, gửi lại cùng khóa")
    func restoreMidDelete() async throws {
        let gate = AsyncGate()
        let item = gradeItem(graded: 3)
        api.items = [item]
        api.onWrite = { await gate.wait() }
        let m = form(item)
        let dying = Task { await m.delete() }
        await eventually { api.writes.count == 1 }
        let again = try #require(await reborn(m))
        #expect(again.deleteUnsure && again.unsaved && again.sending == nil)
        api.onWrite = {}
        await again.delete()
        #expect(api.writes[0] == api.writes[1] && again.done == .deleted)
        await gate.open()
        await dying.value
    }

    @Test("L11 lệnh lưu, lệnh xóa chỉ rời máy sau khi đã ghi xuống", arguments: [false, true])
    func keptBeforeSending(deleting: Bool) async {
        let (gate, store) = (AsyncGate(), store)
        let m = GradeItemModel(source: api, classId: "c1", className: "Toán 9A", item: gradeItem(), today: today) {
            await gate.wait()
            await store.keep($0)
        }
        if !deleting { m.name("A") }
        let sending = Task { if deleting { await m.delete() } else { await m.save() } }
        await eventually { m.sending != nil }
        try? await Task.sleep(for: .milliseconds(100))
        #expect(api.writes.isEmpty)
        await gate.open()
        await sending.value
        #expect(api.writes.count == 1 && m.done != nil)
    }

    @Test("L11 dựng lại sau lần chưa rời máy thì không báo chưa rõ, vẫn dùng khóa cũ")
    func restoreNeverSent() async throws {
        api.answers = [noNetwork]
        let m = form()
        m.name("A")
        await m.save()
        let again = try #require(await reborn(m))
        #expect(!again.unsure)
        await again.save()
        #expect(api.writes[0] == api.writes[1])
    }

    @Test("L11 dựng lại khi lệnh xóa chưa rõ thì thử lại đúng khóa và force cũ")
    func restoreUnsureDelete() async throws {
        let item = gradeItem(graded: 3)
        api.items = [item]
        api.loseNext = true
        let m = form(item)
        await m.delete()
        let again = try #require(await reborn(m))
        #expect(again.deleteUnsure && again.unsaved)
        await again.delete()
        #expect(api.writes[0] == api.writes[1] && api.writes[1].force && again.done == .deleted)
    }

    @Test("L11 lưu xong hoặc rời form thì lần mở sau không mở lại form")
    func nothingKeptAfterDone() async {
        let m = form()
        m.name("A")
        await m.save()
        #expect(m.done == .saved)
        #expect(await reborn(m) == nil)

        let left = form()
        left.name("B")
        left.leave()
        #expect(await reborn(left) == nil)
    }

    @Test("L11 form đang dở chỉ của đúng người và đúng vai trò")
    func keptPerOwner() async {
        let cache = MemoryJsonCache()
        let mine = GradeDraftStore<KeptGradeItem>(kind: "grade_item_form", cache: cache, owner: OutboxOwner(userId: "u1", tenantId: "t1"))
        let m = GradeItemModel(source: api, classId: "c1", className: "Toán 9A", item: nil, today: today) { await mine.keep($0) }
        m.name("A")
        await m.settled()
        #expect(await mine.load() != nil)
        for other in [OutboxOwner(userId: "u2", tenantId: "t1"), OutboxOwner(userId: "u1", tenantId: "t2"), nil] {
            #expect(await GradeDraftStore<KeptGradeItem>(kind: "grade_item_form", cache: cache, owner: other).load() == nil)
        }
    }

    @Test("A14 lưu chưa rõ rồi 402 khi xóa thì vẫn gửi lại được lệnh cũ")
    func unsureSaveThenClosed() async {
        api.loseNext = true
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        api.answers = [refusal(402, "READONLY_PLAN_LIMIT")]
        await m.delete()
        #expect(m.deleteProblem == .readOnly && m.closed && m.saveUnsure && m.canSave)
        await m.save()
        #expect(api.writes[0] == api.writes[2] && m.done == .saved)
    }

    @Test("A14 lớp chỉ xem thì gửi lại lệnh cũ xong không gửi phần sửa thêm")
    func closedKeepsExtraEdit() async {
        api.loseNext = true
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        api.answers = [refusal(402, "READONLY_PLAN_LIMIT")]
        await m.delete()
        m.name("B")
        await m.save()
        #expect(api.writes.map(\.op) == ["update", "delete", "update"])
        #expect(m.base?.name == "A" && m.fields.name == "B" && m.problem == .readOnly)
        #expect(!m.saveUnsure && !m.canSave && m.done == nil && m.sending == nil)
    }

    @Test("A14 xóa chưa rõ rồi 402 khi lưu thì vẫn thử xóa lại được cùng khóa")
    func unsureDeleteThenClosed() async {
        api.loseNext = true
        let m = form(gradeItem())
        await m.delete()
        api.answers = [refusal(402, "READONLY_PLAN_LIMIT")]
        m.name("A")
        await m.save()
        #expect(m.closed && m.deleteUnsure && !m.canSave)
        // Lần thử lại vẫn 402 thì vẫn chưa rõ, nút lưu vẫn khóa.
        api.answers = [refusal(402, "READONLY_PLAN_LIMIT")]
        await m.delete()
        #expect(m.closed && m.deleteUnsure)
        await m.delete()
        #expect(Set(api.writes.filter { $0.op == "delete" }.map(\.key)).count == 1 && m.done == .deleted)
    }

    @Test("Lưu chưa rõ rồi xóa thì xóa xong là xong, không hỏi thêm")
    func unsureSaveThenDelete() async {
        api.loseNext = true
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        m.askDelete()
        #expect(m.confirmDelete)
        await m.delete()
        #expect(api.writes.map(\.op) == ["update", "delete"] && m.done == .deleted)
        #expect(!m.unsaved && !m.saveUnsure && api.items.isEmpty)
    }

    @Test("Gửi lại lệnh chưa rõ thì không đè lên ô máy khác vừa đổi")
    func resendKeepsOthersEdit() async {
        api.answers = [replyLost]
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        // Lần đầu chưa tới máy chủ, trong lúc đó máy khác đổi hệ số.
        api.items = [gradeItem(weight: 2)]
        await m.save()
        #expect(api.writes.count == 2 && api.items == [gradeItem(name: "A", weight: 2)] && m.done == .saved)
    }

    @Test("Gửi lại lệnh chưa rõ rồi gửi phần sửa thêm, ô không động tới lấy theo máy chủ")
    func resendThenExtraEdit() async {
        api.answers = [replyLost]
        let m = form(gradeItem())
        m.name("A")
        await m.save()
        m.name("B")
        api.items = [gradeItem(weight: 2)]
        api.answers = [nil, noNetwork]
        await m.save()
        #expect(m.problem == .partly && m.fields.name == "B" && m.fields.weight == "2")
        await m.save()
        #expect(api.writes.last?.body == GradeItemBody(name: "B"))
        #expect(api.items == [gradeItem(name: "B", weight: 2)])
    }
}
