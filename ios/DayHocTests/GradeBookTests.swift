import Foundation
import Testing
@testable import DayHoc

private let t0 = Date(timeIntervalSince1970: 1_794_487_200)

/// Cùng ca kiểm thử với `GradeBookViewModelTest` bên Android.
@MainActor
struct GradeBookTests {
    private let api = FakeGrades([gradeItem("g2"), gradeItem("g1")])
    private let cache = MemoryJsonCache()

    init() { cache.setNow(t0) }

    private func book(_ classId: String = "c1", tenant: String = "t1", wait: Duration = APIError.cacheWait) -> GradeBookModel {
        GradeBookModel(source: api, classId: classId, cache: cache, owner: { OutboxOwner(userId: "u1", tenantId: tenant) }, now: { t0 }, wait: wait)
    }

    @Test("Tải xong giữ thứ tự của máy chủ")
    func serverOrder() async {
        let m = book()
        #expect(m.items == nil && m.loading)
        await m.refresh()
        #expect(m.items?.map(\.id) == ["g2", "g1"])
        #expect(!(m.loading || m.failed || m.offline || m.stale))
    }

    @Test("Lớp chưa có đầu điểm là danh sách rỗng, không phải lỗi")
    func emptyIsNotFailure() async {
        api.items = []
        let m = book()
        await m.refresh()
        #expect(m.items == [] && !m.failed)
    }

    @Test("Mất mạng có bản lưu thì xem bản lưu kèm giờ tải, chỉ của đúng lớp và đúng vai trò")
    func offlineCopy() async {
        await book().refresh()
        api.onList = { throw noNetwork }
        let again = book()
        await again.refresh()
        #expect(again.items?.map(\.id) == ["g2", "g1"])
        #expect(again.offline && again.loadedAt == t0)
        for other in [book("c2"), book(tenant: "t2")] {
            await other.refresh()
            #expect(other.items == nil && other.failed && other.offline)
        }
    }

    @Test("Mất mạng khi đang xem thì giữ danh sách, có mạng lại thì tải mới")
    func offlineWhileViewing() async {
        let m = book()
        await m.refresh()
        api.onList = { throw noNetwork }
        await m.refresh()
        #expect(m.offline && m.items?.count == 2)
        api.onList = {}
        api.items = [gradeItem("g3")]
        await m.refresh()
        #expect(!m.offline && m.items?.single?.id == "g3")
    }

    @Test("Máy chủ lỗi chưa có bản lưu thì báo lỗi, có bản lưu thì hiện bản cũ")
    func serverError() async {
        api.onList = { throw httpError(500, "INTERNAL_ERROR") }
        let m = book()
        await m.refresh()
        #expect(m.failed && !m.offline)
        api.onList = {}
        await m.refresh()
        api.onList = { throw httpError(503, "SERVICE_UNAVAILABLE") }
        let again = book()
        await again.refresh()
        #expect(again.stale && !again.offline && !again.failed)
    }

    @Test("Bị từ chối thì không hiện bản lưu")
    func refused() async {
        await book().refresh()
        api.onList = { throw httpError(404, "NOT_FOUND") }
        let m = book()
        await m.refresh()
        #expect(m.failed && m.items == nil)
    }

    @Test("Mạng chậm quá 5 giây thì hiện bản lưu trong lúc chờ")
    func slowNetwork() async {
        #expect(APIError.cacheWait == .seconds(5))
        await book().refresh()
        let gate = AsyncGate()
        api.onList = { await gate.wait() }
        let m = book(wait: .milliseconds(100))
        let loading = Task { await m.refresh() }
        await eventually { m.items != nil }
        #expect(m.items?.count == 2 && m.stale && m.loading)
        await gate.open()
        await loading.value
        #expect(!m.stale && !m.loading)
    }

    @Test("Kết quả tải trước khi lưu đầu điểm không ghi đè bản mới")
    func lateResult() async {
        let gate = AsyncGate()
        api.items = [gradeItem("cu")]
        api.onList = { await gate.wait() }
        let m = book()
        let old = Task { await m.refresh() }
        await eventually { api.listCalls == 1 }
        api.onList = {}
        api.items = [gradeItem("moi")]
        await m.refresh()
        await gate.open()
        await old.value
        #expect(m.items?.single?.id == "moi" && api.listCalls == 2)
        let copy = await cache.load(GradeItemListDTO.self, kind: "grade_items/c1", userId: "u1", tenantId: "t1")
        #expect(copy?.value.items.single?.id == "moi")
    }

    @Test("Đóng form thì báo một lần và còn sau khi tải lại")
    func formClosed() async {
        let m = book()
        m.formClosed(.saved)
        await m.refresh()
        #expect(m.message == "Đã lưu đầu điểm")
        m.formClosed(.deleted)
        #expect(m.message == "Đã xóa đầu điểm")
    }
}
