import Foundation
import Testing
@testable import DayHoc

func familyGrade(_ id: String, date: String = "2026-11-05", score: Double? = 8, comment: String? = nil, kind: String = "test", weight: Double = 1) -> FamilyGradeDTO {
    FamilyGradeDTO(id: id, name: "Bài \(id)", kind: kind, date: date, scale: 10, weight: weight, score: score, comment: comment)
}

func gradeClass(_ id: String, _ status: String = "current", average: Double? = 7, items: [FamilyGradeDTO]? = nil) -> FamilyGradeClassDTO {
    FamilyGradeClassDTO(classId: id, className: "Lớp \(id)", status: status, average: average, items: items ?? [familyGrade("g-\(id)")])
}

private func answer(_ classes: FamilyGradeClassDTO...) -> @Sendable (String) async throws -> FamilyGradesDTO {
    { _ in FamilyGradesDTO(classes: classes) }
}

/// Đếm lời gọi từ closure `@Sendable`.
private actor Counter {
    private(set) var value = 0
    func next() -> Int { value += 1; return value }
}

/// Cùng ca kiểm thử với `GradesRulesTest` (parent) bên Android.
struct FamilyGradesRulesTests {
    private let today = "2026-11-12"

    /// L17, Q1.
    @Test("Lớp cũ xếp sau, lớp cũ trống thì ẩn, lớp đang học chưa có điểm vẫn hiện")
    func order() {
        let list = [
            gradeClass("cu", "archived"), gradeClass("trong", "left", average: nil, items: []), gradeClass("a"),
            gradeClass("moi", average: nil, items: []), gradeClass("roi", "left"), gradeClass("la", "paused_v9"),
        ]
        #expect(gradeClasses(list).map(\.classId) == ["a", "moi", "la", "cu", "roi"])
    }

    @Test("Ngày bài gần nhất không sau hôm nay, bỏ ngày hỏng")
    func latestDay() {
        let items = [familyGrade("1", date: "2026-11-20"), familyGrade("2"), familyGrade("3", date: "2026-10-31"), familyGrade("4", date: "hỏng"), familyGrade("5", date: "2026-02-30")]
        #expect(latestGradeDay(items, today: today) == "2026-11-05")
        #expect(latestGradeDay([familyGrade("1", date: today)], today: today) == today)
        #expect(latestGradeDay([familyGrade("1", date: "2026-11-08", score: nil, comment: "Chưa nộp"), familyGrade("2")], today: today) == "2026-11-08", "Tính cả bài chỉ có nhận xét")
        #expect(latestGradeDay([familyGrade("1", date: "2026-11-20")], today: today) == nil)
        #expect(latestGradeDay([], today: today) == nil)
    }

    @Test("A5 trung bình một số lẻ, dấu phẩy")
    func average() {
        #expect([7, 6.3, 10, 0].map(formatAverage) == ["7,0", "6,3", "10,0", "0,0"])
    }

    @Test("Giờ của bản lưu theo múi giờ")
    func savedAt() throws {
        #expect(savedAtText(try Date("2026-11-12T12:40:00Z", strategy: .iso8601), vnZone) == "19:40, 12/11")
    }

    /// A12: chỉ kết luận điểm đã xóa khi vừa có bản mới từ máy chủ.
    @Test("A12 đầu điểm mở từ tin: còn, đã xóa, lớp hết dòng")
    func opened() {
        let fresh = FamilyGradesState(studentId: "a", classes: [gradeClass("c1", items: [familyGrade("g1")]), gradeClass("c2", items: [])])
        #expect(openedGrade(fresh, classId: "c1", itemId: "g1") == .found)
        #expect(openedGrade(fresh, classId: "c1", itemId: nil) == .found)
        #expect(openedGrade(fresh, classId: "c1", itemId: "x") == .itemGone)
        #expect(openedGrade(fresh, classId: "c2", itemId: "g1") == .classGone)
        #expect(openedGrade(fresh, classId: "c9", itemId: nil) == .classGone)
        let paths: [WritableKeyPath<FamilyGradesState, Bool>] = [\.loading, \.offline, \.stale]
        for old in paths.map({ var s = fresh; s[keyPath: $0] = true; return s }) + [FamilyGradesState(studentId: "a")] {
            #expect(openedGrade(old, classId: "c1", itemId: "x") == nil)
            #expect(openedGrade(old, classId: "c9", itemId: "g1") == nil)
        }
    }

    /// Android dựng chữ này trong Compose, kiểm ở `FamilyGradesFlowTest`.
    @Test("Dòng lớp và dòng điểm")
    func subtitles() {
        #expect(gradeClassSubtitle(gradeClass("a"), today: today) == "Trung bình 7,0 · bài gần nhất 05/11")
        #expect(gradeClassSubtitle(gradeClass("a", "left"), today: today) == "Đã rời lớp · Trung bình 7,0")
        #expect(gradeClassSubtitle(gradeClass("a", "archived", average: 8.2), today: today) == "Lớp đã lưu trữ · Trung bình 8,2")
        #expect(gradeClassSubtitle(gradeClass("a", average: nil), today: today) == "Chưa có điểm")
        #expect(gradeSubtitle(familyGrade("1")) == "Kiểm tra · 05/11/2026")
        #expect(gradeSubtitle(familyGrade("1", kind: "mock_exam", weight: 1.5)) == "Thi thử · 05/11/2026 · hệ số 1,5")
        #expect(gradeSubtitle(familyGrade("1", date: "hỏng", kind: "v9")) == "hỏng")
    }
}

/// Cùng ca kiểm thử với `FamilyGradesViewModelTest` bên Android.
@MainActor
final class FamilyGradesModelTests {
    private let source = FakeParentSource()
    private let json = MemoryJsonCache()
    private var now = try! Date("2026-11-12T12:40:00Z", strategy: .iso8601)
    private lazy var cache = FamilyCache(json) { [unowned self] in now }
    private var errors: [APIError] = []

    private func model(wait: Duration = APIError.cacheWait) -> FamilyGradesModel {
        let m = FamilyGradesModel(source: source, cache: cache, now: { [unowned self] in now }, wait: wait)
        m.onError = { [unowned self] in errors.append($0) }
        return m
    }

    private func ids(_ m: FamilyGradesModel) -> [String]? { m.state.classes?.map(\.classId) }

    @Test("A5 tải xong hiện đúng số máy chủ trả")
    func loads() async {
        source.grades = answer(gradeClass("c1", average: 6.3))
        let m = model()
        let task = m.show("a")
        #expect(m.state.loading)
        await task?.value
        #expect(m.state == FamilyGradesState(studentId: "a", classes: [gradeClass("c1", average: 6.3)], loadedAt: now))
    }

    @Test("Không có lớp nào thì danh sách rỗng, không phải lỗi")
    func noClasses() async {
        source.grades = answer()
        let m = model()
        await m.show("a")?.value
        #expect(ids(m) == [])
        #expect(!m.state.failed)
    }

    @Test("Lỗi máy chủ, mất mạng khi chưa có bản lưu rồi thử lại được")
    func failsThenRetries() async {
        let m = model()
        source.grades = { _ in throw httpError(500, "INTERNAL") }
        await m.show("a")?.value
        #expect(m.state.failed && !m.state.offline)
        source.grades = { _ in throw APIError(kind: .offline) }
        await m.refresh()?.value
        #expect(m.state.failed && m.state.offline)
        source.grades = answer(gradeClass("c1"))
        await m.refresh()?.value
        #expect(ids(m) == ["c1"])
        #expect(!m.state.failed && !m.state.offline)
    }

    @Test("L11 mất mạng thì xem bản lưu kèm giờ tải")
    func offlineShowsSaved() async {
        source.grades = answer(gradeClass("c1", "archived", average: 8.2, items: [familyGrade("g1", comment: "Tốt")]))
        await model().show("a")?.value
        let saved = now
        now += 3600
        source.grades = { _ in throw APIError(kind: .offline) }
        let m = model()
        await m.show("a")?.value
        #expect(m.state.classes?.single?.items.single?.comment == "Tốt")
        #expect(m.state.loadedAt == saved)
        #expect(m.state.offline)
        #expect(!m.state.failed && !m.state.stale && !m.state.loading)
        // Máy chủ lỗi: vẫn xem được, nói chưa làm mới được chứ không nói mất mạng.
        source.grades = { _ in throw httpError(503, "X") }
        await m.refresh()?.value
        #expect(m.state.stale && !m.state.offline)
        // Con khác chưa có bản lưu: không mượn bản của con này.
        source.grades = { _ in throw APIError(kind: .offline) }
        await m.show("b")?.value
        #expect(m.state.classes == nil)
        #expect(m.state.failed)
    }

    @Test("Mạng chậm thì xem bản lưu, bản mới về thì thay")
    func slowShowsSaved() async {
        source.grades = answer(gradeClass("cu"))
        await model().show("a")?.value
        let gate = TestGate()
        source.grades = { _ in await gate.wait(); return FamilyGradesDTO(classes: [gradeClass("moi")]) }
        let m = model(wait: .milliseconds(50))
        let task = m.show("a")
        #expect(m.state.classes == nil)
        await eventually { m.state.classes != nil }
        #expect(ids(m) == ["cu"])
        #expect(m.state.stale && m.state.loading)
        gate.open()
        await task?.value
        #expect(ids(m) == ["moi"])
        #expect(!m.state.stale)
        #expect(APIError.cacheWait == .seconds(5))
    }

    @Test("A8 đổi con thì kết quả, lỗi muộn của con cũ bị bỏ", arguments: [false, true])
    func lateResultOfOtherChild(fails: Bool) async {
        let gate = TestGate()
        source.grades = { id in
            // Lời gọi không hủy được: vẫn trả về sau khi đã đổi con.
            if id == "a" {
                await gate.wait()
                if fails { throw APIError(kind: .offline) }
            }
            return FamilyGradesDTO(classes: [gradeClass("lop-\(id)")])
        }
        let m = model()
        let late = m.show("a")
        await Task.yield()
        let task = m.show("b")
        #expect(m.state.classes == nil, "Bỏ ngay điểm của con cũ")
        await task?.value
        #expect(ids(m) == ["lop-b"])
        gate.open()
        await late?.value
        #expect(m.state.studentId == "b")
        #expect(ids(m) == ["lop-b"])
        #expect(!m.state.offline && errors.isEmpty)
    }

    @Test("Gọi hai lần liên tiếp thì chỉ lấy lần sau")
    func lastRefreshWins() async {
        let (gate, calls) = (TestGate(), Counter())
        source.grades = { _ in
            let turn = await calls.next()
            if turn == 1 { await gate.wait() }
            return FamilyGradesDTO(classes: [gradeClass("lan\(turn)")])
        }
        let m = model()
        let first = m.show("a")
        await eventually { await calls.value == 1 }
        await m.refresh()?.value
        gate.open()
        await first?.value
        #expect(ids(m) == ["lan2"])
    }

    @Test("A11 bị 404 hoặc 403 thì xóa bản lưu của con đó, giữ con khác", arguments: [404, 403])
    func refusedForgets(code: Int) async {
        source.grades = { FamilyGradesDTO(classes: [gradeClass("lop-\($0)")]) }
        let m = model()
        await m.show("b")?.value
        await m.show("a")?.value
        #expect(await cache.grades("a")?.data.classes.map(\.classId) == ["lop-a"])
        source.grades = { _ in throw httpError(code, "X") }
        await m.refresh()?.value
        #expect(m.state.classes == nil)
        #expect(m.state.gone)
        #expect(await cache.grades("a") == nil)
        #expect(await cache.grades("b")?.data.classes.map(\.classId) == ["lop-b"])
        #expect(errors.single?.status == code)
        // Mất mạng sau đó cũng không thấy lại.
        source.grades = { _ in throw APIError(kind: .offline) }
        await m.refresh()?.value
        #expect(m.state.classes == nil)
    }

    @Test("Bản lưu tách theo người dùng, chưa đăng nhập thì không ghi")
    func perUser() async {
        source.grades = answer(gradeClass("c1"))
        await model().show("a")?.value
        #expect(await cache.grades("a") != nil)
        json.setUser("u2")
        #expect(await cache.grades("a") == nil)
        json.setUser(nil)
        let before = json.entries.count
        await model().show("b")?.value
        #expect(json.entries.count == before)
        json.setUser("u1")
        #expect(await cache.grades("b") == nil)
    }

    @Test("Bản lưu hỏng thì coi như chưa có")
    func broken() async {
        await json.cache(kind: "family", userId: "u1", tenantId: "", json: "{hỏng")
        source.grades = { _ in throw APIError(kind: .offline) }
        let m = model()
        await m.show("a")?.value
        #expect(m.state.failed)
    }
}

/// L11: danh sách con lưu trên máy; mở con, đầu điểm của tin "có điểm mới". Cùng ca kiểm thử với `OfflineFamilyTest` bên Android.
@MainActor
struct OfflineFamilyTests {
    private let source = FakeParentSource()
    private let json = MemoryJsonCache()
    private let cache: FamilyCache
    private let ref = GradeRef(classId: "c1", className: "Toán 9A", itemId: "g1")

    init() { cache = FamilyCache(json) }

    /// Con đang chọn sống theo phiên app.
    private final class Selected { var id: String?; init(_ id: String?) { self.id = id } }

    private func model(_ selected: Selected = Selected(nil), wait: Duration = APIError.cacheWait) -> ParentModel {
        ParentModel(
            source: source, remembered: { selected.id }, remember: { selected.id = $0 },
            now: { try! Date("2026-12-16T12:00:00Z", strategy: .iso8601) }, timeZone: vnZone, cache: cache, wait: wait
        )
    }

    private func kids(_ ids: String...) { source.students = { ids.map(child) } }
    private func offline() { source.students = { throw APIError(kind: .offline) } }
    private func gradeOf(_ id: String) -> ChildTarget { ChildTarget(studentIds: [id], name: "Con \(id)", grade: ref) }
    /// `students()` treo tới khi mở cổng.
    private func hang(_ gate: TestGate, _ ids: String...) {
        source.loadStudents = { await gate.wait(); return ids.map(child) }
    }

    @Test("L11 mở app khi mất mạng vẫn vào được tab Con, có mạng lại thì tải lại")
    func offlineStart() async {
        kids("a", "b")
        await model().load()
        offline()
        source.attendance = { _ in throw APIError(kind: .offline) }
        let m = model()
        await m.load()
        #expect(m.phase == .ready)
        #expect(m.children.map(\.id) == ["a", "b"])
        #expect(m.selectedId == "a")
        #expect(m.offline && m.weekFailed)
        kids("a", "b")
        source.attendance = { familyWeek($0) }
        await m.reconnected()
        #expect(!m.offline && !m.weekFailed)
        #expect(m.week?.days.count == 7)
    }

    @Test("Chưa có bản lưu mà mất mạng, có mạng lại thì tự tải")
    func nothingSaved() async {
        offline()
        let m = model()
        await m.load()
        #expect(m.phase == .failed && m.offline)
        kids("a")
        await m.reconnected()
        #expect(m.phase == .ready && !m.offline)
    }

    @Test("Vừa thêm con bằng link mời, bản lưu cũ không đổi con đang chọn")
    func addedByLink() async {
        kids("a")
        await model().load()
        let (gate, selected) = (TestGate(), Selected("b"))
        hang(gate, "a", "b")
        let m = model(selected, wait: .milliseconds(10))
        let first = Task { await m.load() }
        await eventually { m.phase == .ready }
        #expect(m.selectedId == "a")
        #expect(selected.id == "b")
        // Tin không nói con nào cũng không đổi con đang chọn.
        let second = Task { await m.openChild(ChildTarget(studentIds: [], name: nil)) }
        await eventually { m.phase == .loading }
        await eventually { m.phase == .ready }
        #expect(selected.id == "b")
        gate.open()
        await first.value
        await second.value
        #expect(m.selectedId == "b")
        #expect(m.goneChild == nil)
    }

    @Test("Vừa thêm con bằng mã mà mất mạng, có mạng lại thì đứng ở con mới")
    func addedByCodeOffline() async {
        kids("a")
        let m = model()
        await m.load()
        source.redeem = { _ in InviteAcceptedDTO(membershipId: "m1", studentId: "b", studentName: "Con b") }
        offline()
        await m.redeem(" 7k3q-z9xm ")
        #expect(m.added == "Con b")
        #expect(m.selectedId == "a")
        kids("a", "b")
        await m.reconnected()
        #expect(m.selectedId == "b")
        #expect(m.goneChild == nil)
    }

    @Test("Đang xem con của bản lưu thì bản mới về không nhảy sang con khác")
    func staysOnShownChild() async {
        kids("a", "b")
        await model().load()
        // Bản mới đổi thứ tự.
        let gate = TestGate()
        hang(gate, "b", "a")
        let m = model(wait: .milliseconds(10))
        let task = Task { await m.load() }
        await eventually { m.phase == .ready }
        gate.open()
        await task.value
        #expect(m.children.map(\.id) == ["b", "a"])
        #expect(m.selectedId == "a")
        // Tự chọn lại đúng con đang hiện, dù con vừa thêm chưa có trong bản lưu.
        let other = TestGate()
        hang(other, "a", "b", "c")
        let picked = model(Selected("c"), wait: .milliseconds(10))
        let pick = Task { await picked.load() }
        await eventually { picked.phase == .ready }
        let shown = picked.selectedId
        await picked.select(shown ?? "")
        other.open()
        await pick.value
        #expect(picked.children.count == 3)
        #expect(picked.selectedId == shown)
    }

    @Test("Lượt tải cũ treo rồi lỗi sau khi có mạng lại thì không báo ngoại tuyến")
    func lateFailure() async {
        kids("a")
        await model().load()
        let (gate, calls) = (TestGate(), Counter())
        source.loadStudents = {
            if await calls.next() == 1 {
                await gate.wait()
                throw APIError(kind: .offline)
            }
            return [child("a")]
        }
        let m = model(wait: .milliseconds(10))
        let task = Task { await m.load() }
        await eventually { m.phase == .ready }
        await m.reconnected()
        #expect(await calls.value == 2)
        gate.open()
        await task.value
        #expect(!m.offline)
    }

    /// Lượt đầu treo, bản lưu đã hiện; chạm tin thì lượt sau lỗi mạng hoặc treo tiếp.
    @Test("Chạm tin lúc lời gọi đang treo thì mở từ bản lưu, không tự nhảy về sau", arguments: [true, false], [0, 1, 2])
    func tapWhileHanging(failSecond: Bool, kind: Int) async {
        let target = [gradeOf("b"), ChildTarget(studentIds: ["b"], name: "Con b"), ChildTarget(studentIds: ["b"], name: "Con b", day: "2026-12-28")][kind]
        kids("a", "b")
        await model().load()
        let (gate, calls) = (TestGate(), Counter())
        source.loadStudents = {
            if await calls.next() == 2, failSecond { throw APIError(kind: .offline) }
            await gate.wait()
            return [child("a"), child("b")]
        }
        let m = model(wait: .milliseconds(10))
        let first = Task { await m.load() }
        await eventually { m.phase == .ready }
        #expect(m.selectedId == "a")
        let second = Task { await m.openChild(target) }
        await eventually { m.phase == .ready && m.selectedId == "b" }
        #expect(m.selectedId == "b")
        #expect(m.openGrade == target.grade)
        #expect(m.weekDay == target.day)
        m.gradeOpened()
        await m.select("a")
        gate.open()
        await m.reconnected()
        await first.value
        await second.value
        #expect(m.selectedId == "a")
        #expect(m.openGrade == nil)
        #expect(m.weekDay == nil)
    }

    @Test("Chưa có bản lưu, hoặc máy chủ từ chối, thì không vào bằng bản lưu")
    func refused() async {
        offline()
        let first = model()
        await first.load()
        #expect(first.phase == .failed)
        kids("a")
        await model().load()
        await cache.saveGrades("u1", "a", FamilyGradesDTO(classes: [gradeClass("c1")]))
        #expect(await cache.grades("a") != nil)
        // 403: bỏ hết bản lưu của người này.
        source.students = { throw httpError(403, "FORBIDDEN") }
        let m = model()
        await m.load()
        #expect(m.phase == .failed)
        #expect(await cache.children() == nil)
        #expect(await cache.grades("a") == nil)
    }

    @Test("A11 con không còn trong danh sách thì xóa điểm đã lưu của con đó")
    func removedChildLosesGrades() async {
        kids("a", "b")
        let m = model()
        await m.load()
        for id in ["a", "b"] { await cache.saveGrades("u1", id, FamilyGradesDTO(classes: [gradeClass("c-\(id)")])) }
        kids("b")
        await m.refreshChildren()
        #expect(await cache.grades("a") == nil)
        #expect(await cache.grades("b")?.data.classes.single?.classId == "c-b")
        #expect(await cache.children()?.map(\.id) == ["b"])
    }

    @Test("Mạng chậm thì hiện bản lưu, bản mới về không nháy tuần đang xem")
    func slow() async {
        kids("a", "b")
        await model().load()
        let gate = TestGate()
        hang(gate, "a", "b", "c")
        let m = model(wait: .milliseconds(50))
        let task = Task { await m.load() }
        await Task.yield()
        #expect(m.phase == .loading)
        await eventually { m.phase == .ready }
        #expect(m.phase == .ready)
        await m.select("b")
        let weeks = source.calls.filter { $0 == "attendance:b" }.count
        gate.open()
        await task.value
        #expect(m.children.count == 3)
        #expect(m.selectedId == "b")
        #expect(source.calls.filter { $0 == "attendance:b" }.count == weeks)
    }

    @Test("L17 tin có điểm mới chọn đúng con rồi mới mở điểm, một lần")
    func gradeOpensOnce() async {
        kids("a", "b")
        let m = model()
        await m.load()
        let task = Task { await m.openChild(gradeOf("b")) }
        #expect(m.openGrade == nil)
        await task.value
        #expect(m.selectedId == "b")
        #expect(m.openGrade == ref)
        m.gradeOpened()
        await m.refreshChildren()
        #expect(m.openGrade == nil)
    }

    @Test("Con của tin bị gỡ trước khi màn kịp mở điểm thì không mở điểm bằng con khác")
    func removedBeforeGradeOpens() async {
        kids("a", "b")
        let m = model()
        await m.load()
        await m.openChild(gradeOf("b"))
        #expect(m.openGrade == ref)
        kids("a")
        await m.refreshChildren()
        #expect(m.selectedId == "a")
        #expect(m.openGrade == nil)
    }

    @Test("Con của tin vừa tạm nghỉ trước khi màn kịp mở điểm thì vẫn mở điểm")
    func pausedBeforeGradeOpens() async {
        kids("a", "b")
        let m = model()
        await m.load()
        await m.openChild(gradeOf("b"))
        source.students = {
            var b = child("b")
            b.status = "paused"
            return [child("a"), b]
        }
        await m.refreshChildren()
        #expect(m.selectedId == "b" && m.selected?.away == true)
        #expect(m.openGrade == ref)
    }

    @Test("A11 tin của con đã bị gỡ thì báo, không mở điểm")
    func gradeOfRemovedChild() async {
        kids("a")
        let m = model()
        await m.load()
        await m.openChild(gradeOf("x"))
        #expect(m.openGrade == nil)
        #expect(m.goneChild == GoneChild(name: "Con x"))
        #expect(m.selectedId == "a")
    }

    @Test("Chạm tin lúc mất mạng: con có trong bản lưu thì mở, con mới thêm thì chờ có mạng")
    func tapOffline() async {
        kids("a", "b")
        await model().load()
        offline()
        let m = model()
        await m.load()
        await m.openChild(gradeOf("b"))
        #expect(m.openGrade == ref)
        m.gradeOpened()
        await m.openChild(gradeOf("moi"))
        #expect(m.openGrade == nil)
        #expect(m.goneChild == nil, "Chưa chắc con đã bị gỡ")
        kids("a", "b", "moi")
        await m.refreshChildren()
        #expect(m.selectedId == "moi")
        #expect(m.openGrade == ref)
    }
}
