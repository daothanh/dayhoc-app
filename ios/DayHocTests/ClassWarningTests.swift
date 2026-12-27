import Foundation
import Testing
@testable import DayHoc

/// Thông tư 29: hỏi sau khi tạo lớp (V16) và khi mở lớp (W21). Cùng ca kiểm thử với `ClassWarningTest` bên Android.
private let warningStart = parseIsoDate("2026-12-01")!
private let offline = APIError(kind: .offline)

private func warnedClass(grade: Int = 4, readOnly: Bool = false, status: String = "active") -> ClassEditDTO {
    ClassEditDTO(
        id: "c1", name: "Toán 4", subject: "Toán", grade: grade, mode: "offline",
        startDate: "2026-12-01", readOnly: readOnly, status: status,
        warnings: [ClassWarningDTO(code: tt29, acknowledged: false)]
    )
}

@MainActor
final class ClassWarningTests {
    private func makeForm(_ api: FakeClassesAPI, classId: String? = nil, section: ClassSection? = nil) -> ClassFormModel {
        ClassFormModel(source: api, plan: testPlanClient(), classId: classId, section: section) { warningStart }
    }

    private func fillCreate(_ m: ClassFormModel) {
        var f = ClassFields()
        f.name = "Toán 4"
        f.subject = "Toán"
        f.grade = 4
        f.startDate = warningStart
        f.rows = [ScheduleRow(id: 0, weekday: 1, start: "17:30", duration: 90)]
        f.feeType = FeeTypes.perSession
        f.amount = "150000"
        m.fields = f
    }

    @Test func chiHoiKhiServerNoiRoLaChuaXacNhan() throws {
        #expect(needsAcknowledge([ClassWarningDTO(code: tt29, acknowledged: false)]))
        #expect(!needsAcknowledge([ClassWarningDTO(code: tt29, acknowledged: true)]))
        #expect(!needsAcknowledge([ClassWarningDTO(code: tt29)]))
        #expect(!needsAcknowledge([ClassWarningDTO(code: "X", acknowledged: false)]))
        let old = try JSONDecoder().decode(ClassEditDTO.self, from: Data(#"{"id":"c","name":"a","subject":"b","grade":4,"mode":"offline","startDate":"2026-12-01","warnings":[{"code":"TT29_PRIMARY_ACADEMIC","message":"m"}]}"#.utf8))
        #expect(!needsAcknowledge(old.warnings))
    }

    @Test func taoLopHoiSauKhiLuuXongLichVaHocPhiDaHieuThiVaoLop() async {
        let api = FakeClassesAPI()
        api.detail = warnedClass()
        let m = makeForm(api)
        await m.start()
        fillCreate(m)
        await m.save()
        #expect(api.calls == ["list:active", "create", "rules", "fee"])
        #expect(m.warning.prompt?.className == "Toán 4")
        #expect(m.done == nil)
        #expect(!m.saving)
        m.warning.acknowledge()
        m.warning.acknowledge()
        m.warning.answer(.later)
        #expect(m.warning.prompt?.saving == true)
        await runPending()
        #expect(api.ackKeys.count == 1)
        #expect(m.warning.prompt == nil)
        #expect(m.created?.edit == false)
    }

    @Test func xacNhanLoiMangThiConHopThuLaiCungKhoaVanDongDuoc() async {
        let api = FakeClassesAPI()
        api.detail = warnedClass()
        let m = makeForm(api)
        await m.start()
        fillCreate(m)
        await m.save()
        api.fail = { $0 == "ack" ? offline : nil }
        m.warning.acknowledge()
        await runPending()
        #expect(m.warning.prompt?.failed == true)
        m.warning.acknowledge()
        await runPending()
        #expect(Set(api.ackKeys).count == 1)
        m.warning.answer(.later)
        #expect(m.created != nil)
    }

    @Test func lopKhongBiCanhBaoThiNhuCu() async {
        let api = FakeClassesAPI()
        let m = makeForm(api)
        await m.start()
        fillCreate(m)
        await m.save()
        #expect(m.warning.prompt == nil)
        #expect(m.done == .created)
    }

    @Test func moLopHoiMotLanMoiLanMoDoiKhoiHoacChonSuaLopThiHoiLai() async {
        let api = FakeClassesAPI()
        api.detail = warnedClass()
        let vm = ClassDetailModel(source: api, classId: "c1") { warningStart }
        await vm.refresh()
        #expect(vm.warning.prompt?.created == false)
        vm.warning.answer(.later)
        await vm.refresh()
        #expect(vm.warning.prompt == nil)
        api.detail = warnedClass(grade: 5)
        await vm.refresh()
        vm.warning.answer(.edit)
        #expect(vm.editInfo)
        vm.editInfoShown()
        await vm.refresh()
        #expect(vm.warning.prompt != nil)
        vm.warning.answer(.later)
        #expect(api.ackKeys.isEmpty)

        let again = ClassDetailModel(source: api, classId: "c1") { warningStart }
        await again.refresh()
        again.warning.acknowledge()
        await runPending()
        let done = ClassDetailModel(source: api, classId: "c1") { warningStart }
        await done.refresh()
        #expect(done.warning.prompt == nil)
    }

    @Test func chiDocLuuTruVuaHoiOManTaoThiKhongHoi() async {
        for detail in [warnedClass(readOnly: true), warnedClass(status: "archived")] {
            let api = FakeClassesAPI()
            api.detail = detail
            let vm = ClassDetailModel(source: api, classId: "c1") { warningStart }
            await vm.refresh()
            #expect(vm.warning.prompt == nil)
        }
        let api = FakeClassesAPI()
        api.detail = warnedClass()
        let vm = ClassDetailModel(source: api, classId: "c1", warned: true) { warningStart }
        await vm.refresh()
        #expect(vm.warning.prompt == nil)
    }

    @Test func lopVuaDuocSuaOMayKhacNenHetCanhBaoThiCoiNhuXong() async {
        let api = FakeClassesAPI()
        api.detail = warnedClass()
        let vm = ClassDetailModel(source: api, classId: "c1") { warningStart }
        await vm.refresh()
        api.fail = { $0 == "ack" ? apiError(422, "VALIDATION_FAILED") : nil }
        vm.warning.acknowledge()
        await runPending()
        #expect(vm.warning.prompt == nil)
    }
}
