import Foundation
import Testing
@testable import DayHoc

private func cls(_ id: String = "c1", capacity: Int? = 20, enrolled: Int = 18, mode: String = "offline") -> ClassListItemDTO {
    ClassListItemDTO(id: id, name: "Toán 9A", subject: "Toán", grade: 9, mode: mode, capacity: capacity, enrolledCount: enrolled)
}

private func rule(_ d: Int, _ t: String, _ m: Int) -> ClassRuleDTO { ClassRuleDTO(weekday: d, startTime: t, durationMin: m) }

// Cùng ca với ClassesTest bên Android.
struct ClassesRulesTests {
    @Test func sameSlotShowsTimeRangeSortedDays() {
        #expect(scheduleLine([rule(5, "17:30", 90), rule(1, "17:30", 90), rule(3, "17:30", 90)]) == "T2-T4-T6 · 17:30–19:00")
    }

    @Test func mixedSlotsDaysOnlySundayLastEmptyNil() {
        #expect(scheduleLine([rule(7, "08:00", 60), rule(2, "18:00", 90)]) == "T3-CN")
        #expect(scheduleLine([]) == nil)
        #expect(scheduleLine([rule(1, "23:30", 90)]) == "T2 · 23:30–01:00")
        #expect(scheduleLine([rule(1, "bad", 90)]) == "T2")
    }

    @Test func fullWhenEnrolledReachesCapacity() {
        #expect(!ClassCard(cls(capacity: 20, enrolled: 18)).full)
        #expect(ClassCard(cls(capacity: 20, enrolled: 20)).full)
        #expect(!ClassCard(cls(capacity: nil, enrolled: 50)).full)
        #expect(ClassCard(cls(mode: "online")).online)
    }
}

private func fakeClasses() -> FakeClassesAPI {
    let api = FakeClassesAPI()
    api.page = { $0 == "active" ? ClassPageDTO(items: [cls("a1"), cls("a2")], total: 2) : ClassPageDTO(items: [cls("r1")], total: 1) }
    return api
}

@MainActor
struct ClassesModelTests {
    @Test func loadsBothListsAndTotals() async {
        let m = ClassesModel(source: fakeClasses())
        await m.refresh()
        #expect(m.active.map(\.id) == ["a1", "a2"])
        #expect(m.archived.map(\.id) == ["r1"])
        #expect(m.activeTotal == 2 && m.archivedTotal == 1)
        #expect(!m.loading)
    }

    @Test func noReadOnlyActiveClassTriggersReadOnlyAttendanceResend() async {
        let src = fakeClasses()
        var resumed = 0
        let m = ClassesModel(source: src) { resumed += 1 }
        await m.refresh()
        #expect(resumed == 1)
        src.page = { $0 == "active" ? ClassPageDTO(items: [ClassListItemDTO(id: "a1", name: "A", subject: "Toán", grade: 9, mode: "offline", readOnly: true)], total: 1) : ClassPageDTO(items: [], total: 0) }
        await m.refresh()
        #expect(resumed == 1)
    }

    @Test func refreshWhileLoadingIsIgnoredAndCancelEndsLoading() async {
        let src = fakeClasses()
        let gate = Gate()
        src.hold = { _ in await gate.wait() }
        let m = ClassesModel(source: src)
        let first = Task { await m.refresh() }
        await gate.arrived(2)
        await m.refresh() // đang tải: bỏ qua ngay
        await gate.open()
        await first.value
        #expect(src.calls.count == 2)
        #expect(!m.loading)

        let blocked = Gate()
        src.hold = { _ in await blocked.wait() }
        let fresh = ClassesModel(source: src)
        let t = Task { await fresh.refresh() }
        await blocked.arrived(2)
        t.cancel()
        await blocked.open()
        await t.value
        #expect(!fresh.loading)
        #expect(!fresh.active.isEmpty) // màn dựng lại hủy `.task`: lần tải vẫn ra dữ liệu
    }

    @Test func firstFailureFailsLaterFailureKeepsDataAndCounts() async {
        var failing = true
        let src = fakeClasses()
        src.fail = { _ in failing ? URLError(.notConnectedToInternet) : nil }
        let m = ClassesModel(source: src)
        await m.refresh()
        #expect(m.failed)

        failing = false
        await m.refresh()
        #expect(!m.failed)

        failing = true
        await m.refresh()
        #expect(m.active.count == 2)
        #expect(m.errorCount == 1)
        #expect(!m.failed)
    }
}
