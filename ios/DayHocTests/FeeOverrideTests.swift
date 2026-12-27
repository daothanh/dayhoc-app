import Foundation
import Testing
@testable import DayHoc

// [T07e] Học phí riêng: cùng ca kiểm thử với `FeeOverrideRulesTest`, `FeeOverrideViewModelTest` bên Android.

private func percent(_ p: Int, _ name: String = "Anh em cùng học") -> FeeDiscountDTO {
    FeeDiscountDTO(kind: percentKind, description: name, percent: p)
}

private func money(_ a: Int, _ name: String = "Học bổng") -> FeeDiscountDTO {
    FeeDiscountDTO(kind: "amount", description: name, amount: a)
}

private func enrolled(
    type: String = FeeTypes.perSession,
    fee: Int? = 200_000,
    rules: FeeRulesDTO? = FeeRulesDTO(),
    override: FeeOverrideDTO? = nil
) -> StudentProfileEnrollmentDTO {
    StudentProfileEnrollmentDTO(
        enrollmentId: "e1", className: "Toán 9A", subject: "Toán",
        feeType: type, classFeeAmount: fee, feeOverrideAmount: override?.feeAmount,
        classId: "c1", joinedOn: "2026-09-07", classFeeRules: rules, feeOverride: override
    )
}

private func afterFee(_ e: StudentProfileEnrollmentDTO, _ d: [FeeDiscountDTO], amount: Int? = nil) -> FeeAfter {
    feeAfter(e, FeeOverrideDTO(feeAmount: amount, discounts: d))
}

struct FeeOverrideRulesTests {
    @Test func boHetMucRiengThiRongVaThieuGiamTruLaMot() {
        #expect(sameOverride(FeeOverrideDTO(), FeeOverrideDTO(discounts: [])))
        #expect(!sameOverride(FeeOverrideDTO(), FeeOverrideDTO(feeAmount: 0, discounts: [])))
        #expect(!sameOverride(FeeOverrideDTO(), FeeOverrideDTO(discounts: [FeeDiscountDTO(kind: "percent", percent: 10)])))
    }

    @Test func dongLopOT07HienGiaRiengGiamTruQuyTacVangKhacLop() {
        #expect(feeText(enrolled()) == "200.000 đ/buổi")
        let own = enrolled(override: FeeOverrideDTO(feeAmount: 150_000, chargeExcused: false, chargeUnexcused: true, discounts: [percent(20)]))
        #expect(feeText(own) == "Giá riêng 150.000 đ/buổi · giảm 20% · vắng có phép không thu")
        #expect(feeText(own, short: true) == "150.000 đ/buổi · giảm 20%")
        #expect(feeText(enrolled(type: FeeTypes.monthly, fee: 800_000, override: FeeOverrideDTO(discounts: [money(200_000)]))) == "800.000 đ/tháng · giảm 200.000 đ/tháng")
        #expect(feeText(enrolled(type: FeeTypes.course, fee: 3_000_000, override: FeeOverrideDTO(discounts: [money(200_000)]))) == "3.000.000 đ/khóa · giảm 200.000 đ/đợt")
        #expect(feeText(enrolled(override: FeeOverrideDTO(discounts: [money(1), percent(2)]))) == "200.000 đ/buổi · 2 giảm trừ")
        #expect(feeText(enrolled(type: FeeTypes.monthly, fee: 800_000, override: FeeOverrideDTO(chargeExcused: false))) == "800.000 đ/tháng")
        #expect(feeText(enrolled(fee: nil, rules: nil)) == "Chưa đặt học phí.")
    }

    @Test func serverCuHoacLopChuaCoHocPhiThiKhongSuaDuoc() {
        #expect(canEditFee(enrolled()))
        #expect(!canEditFee(enrolled(rules: nil)))
        #expect(!canEditFee(enrolled(fee: nil)))
    }

    @Test func bodyGiuTruongFormKhongCoBoTruongNhuLop() {
        let base = FeeOverrideDTO(feeAmount: 3_000_000, deductCancelled: true, installments: 3, discounts: [percent(10), money(50_000)])
        let body = feeOverrideBody(overrideAfter(base, FeeEdit(amount: "2500000", discounts: base.discounts ?? [])))
        #expect(body == FeeOverrideBody(
            feeAmount: 2_500_000, deductCancelled: true, installments: 3,
            discounts: [
                FeeOverrideBody.Discount(kind: "percent", description: "Anh em cùng học", percent: 10),
                FeeOverrideBody.Discount(kind: "amount", description: "Học bổng", amount: 50_000),
            ]
        ))
        #expect(feeOverrideBody(overrideAfter(base, FeeEdit()), dryRun: true) == FeeOverrideBody(deductCancelled: true, installments: 3, discounts: [], dryRun: true))
    }

    @Test func sauGiamTinhNhuServer() {
        let s = enrolled()
        #expect(afterFee(s, [percent(20)], amount: 150_000).amount == 120_000)
        #expect(afterFee(s, [percent(20), percent(10)], amount: 150_000).amount == 105_000)
        let odd = afterFee(s, [percent(15), money(200_000)], amount: 150_000)
        #expect(odd == FeeAfter(base: 150_000, amount: 127_500, monthlyOff: 200_000, free: false))
        #expect(odd.odd)
        let m = enrolled(type: FeeTypes.monthly, fee: 810_000)
        #expect(afterFee(m, [percent(15)]).amount == 688_000)
        #expect(afterFee(m, [money(900_000)]) == FeeAfter(base: 810_000, amount: 0, monthlyOff: 0, free: true))
        let c = enrolled(type: FeeTypes.course, fee: 5_000_000, rules: FeeRulesDTO(installments: 3))
        #expect(afterFee(c, []).amount == 1_667_000)
        #expect(feeAfter(enrolled(type: FeeTypes.course, fee: 5_000_500), FeeOverrideDTO()).amount == 5_000_500)
        #expect(feeAfter(c, FeeOverrideDTO(installments: 2)).amount == 2_500_000)
    }

    @Test func giam100PhanTramThiKhongThu() {
        #expect(afterFee(enrolled(), [percent(100)]).free)
        #expect(afterFee(enrolled(), [percent(60), percent(60)]).free)
        #expect(!afterFee(enrolled(), [money(9_000_000)]).free)
        let c = enrolled(type: FeeTypes.course, fee: 5_000_000, rules: FeeRulesDTO(installments: 3))
        #expect(afterFee(c, [percent(100)]).free)
        #expect(!afterFee(c, [money(1_667_000)]).free)
    }

    @Test func dongThayDoiOSheetXacNhan() {
        let e = enrolled()
        let off = FeeOverrideDTO(feeAmount: 150_000, chargeExcused: false, discounts: [percent(20)])
        #expect(feeChangeText(e, off) == ["200.000 đ/buổi → 120.000 đ/buổi sau giảm", "vắng có phép không thu"])
        #expect(feeChangeText(enrolled(override: off), FeeOverrideDTO()) == ["120.000 đ/buổi → 200.000 đ/buổi, như lớp", "vắng có phép không thu → vắng có phép có thu, như lớp"])
        #expect(feeChangeText(e, FeeOverrideDTO(feeAmount: 150_000)) == ["200.000 đ/buổi → 150.000 đ/buổi"])
        #expect(feeChangeText(e, FeeOverrideDTO(discounts: [money(200_000)])) == ["200.000 đ/buổi", "Mỗi tháng trừ thêm 200.000 đ"])
    }

    @Test func sheetXacNhanNeuCaThuVuaBoHoacDoi() {
        let e = enrolled(override: FeeOverrideDTO(feeAmount: 150_000, chargeUnexcused: false, discounts: [money(200_000)]))
        #expect(feeChangeText(e, FeeOverrideDTO(feeAmount: 150_000)) == ["150.000 đ/buổi", "Mỗi tháng trừ thêm 200.000 đ → 0 đ", "vắng không phép không thu → vắng không phép có thu, như lớp"])
        #expect(feeChangeText(e, FeeOverrideDTO(feeAmount: 150_000, chargeUnexcused: false, discounts: [money(50_000)])) == ["150.000 đ/buổi", "Mỗi tháng trừ thêm 200.000 đ → 50.000 đ", "vắng không phép không thu"])
        let m = enrolled(type: FeeTypes.monthly, fee: 800_000, override: FeeOverrideDTO(chargeExcused: false))
        #expect(feeChangeText(m, FeeOverrideDTO(feeAmount: 700_000)) == ["800.000 đ/tháng → 700.000 đ/tháng"])
    }

    @Test func thangTinhTheoMucMoiNoiTiepCacThangDaNeu() {
        #expect(nextPeriod(FeeOverrideResultDTO(refreshedPeriods: ["2026-11", "2026-12"], appliesFromMonth: "2026-11")) == "2027-01")
        #expect(nextPeriod(FeeOverrideResultDTO(refreshedPeriods: [], appliesFromMonth: "2026-12")) == "2027-01")
        #expect(nextPeriod(FeeOverrideResultDTO()) == nil)
    }

    @Test func oGiamTru() {
        #expect(discountOf(DiscountDraft(name: "", value: "10")) == nil)
        #expect(discountOf(DiscountDraft(name: "A", value: "0")) == nil)
        #expect(discountOf(DiscountDraft(name: "A", value: "101")) == nil)
        #expect(discountOf(DiscountDraft(name: "A", percent: false)) == nil)
        #expect(discountOf(DiscountDraft(name: " A ", value: "100")) == percent(100, "A"))
        #expect(discountOf(DiscountDraft(name: "A", percent: false, value: "200000")) == money(200_000, "A"))
    }

    @Test func phanHoiCoGiamTruLoaiLaVanDocDuoc() throws {
        let data = Data(#"{"feeAmount":null,"discounts":[{"kind":"voucher","description":"Lạ","code":"x"}]}"#.utf8)
        let o = try JSONDecoder().decode(FeeOverrideDTO.self, from: data)
        #expect(feeAfter(enrolled(), o).amount == 200_000)
    }
}

@MainActor
struct FeeOverrideModelTests {
    private func api() -> FakeClassesAPI {
        let api = FakeClassesAPI()
        api.detail = ClassEditDTO(id: "c1", name: "Toán 9A", subject: "Toán", grade: 9, mode: "offline", startDate: "2026-09-01")
        put(api, enrolled())
        return api
    }

    private func put(_ api: FakeClassesAPI, _ e: StudentProfileEnrollmentDTO) {
        api.profile = StudentProfileDTO(
            id: "s1", fullName: "Trần Bình", status: "active",
            enrollments: [e], receivables: makeDebt(net: 0, invoices: [], oldest: nil, days: 0, classes: [])
        )
    }

    private func vm(_ api: FakeClassesAPI) async -> FeeOverrideModel {
        let m = FeeOverrideModel(source: api, studentId: "s1", enrollmentId: "e1")
        await m.load()
        return m
    }

    private func previewed(_ api: FakeClassesAPI) async -> FeeOverrideModel {
        let m = await vm(api)
        m.setAmount("150000")
        await m.preview()
        #expect(m.preview != nil)
        return m
    }

    private func writes(_ api: FakeClassesAPI) -> [String] { api.calls.filter { $0.hasPrefix("override") } }

    @Test func xemTruocKhongGhiLuuDungNoiDungDaXemBamHaiLanChiMot() async {
        let api = self.api()
        let m = await vm(api)
        #expect(!m.canPreview)
        m.setAmount("150000")
        await m.preview()
        #expect(writes(api) == ["override:dry"])
        #expect(api.feeKeys == [nil])
        #expect(api.profile!.enrollments[0].feeOverride == nil)
        #expect(m.preview?.result.refreshedPeriods == ["2026-12"])

        await m.save()
        await m.save()
        #expect(writes(api) == ["override:dry", "override"])
        #expect(api.feeKeys[1] != nil)
        #expect(api.profile!.enrollments[0].feeOverride?.feeAmount == 150_000)
        #expect(m.result == .done(String(localized: "feeOverride.done \("Trần Bình")")))
    }

    @Test func soDotLayTuBanMoiNhatConNguyen() async {
        let api = self.api()
        put(api, enrolled(type: FeeTypes.course, fee: 6_000_000, rules: FeeRulesDTO(installments: 1), override: FeeOverrideDTO(installments: 3)))
        let m = await vm(api)
        #expect(!m.dirty)
        m.setAmount("4500000")
        await m.preview()
        await m.save()
        #expect(api.profile!.enrollments[0].feeOverride == FeeOverrideDTO(feeAmount: 4_500_000, installments: 3, discounts: []))
    }

    @Test func thangOSheetLayNguyenTuServer() async {
        let api = self.api()
        put(api, enrolled(override: FeeOverrideDTO(discounts: [percent(100)])))
        api.feeResult = { _ in FeeOverrideResultDTO(refreshedPeriods: [], appliesFromMonth: "2026-12") }
        let m = await vm(api)
        m.removeDiscount(0)
        await m.preview()
        #expect(m.preview?.result == FeeOverrideResultDTO(refreshedPeriods: [], appliesFromMonth: "2026-12"))
        #expect(api.feeBodies[0].discounts == [])
    }

    @Test func xemTruocLoiThiKhongChoLuu() async {
        let api = self.api()
        let m = await vm(api)
        m.setAmount("150000")
        api.fail = { $0 == "override:dry" ? APIError(kind: .timeout) : nil }
        await m.preview()
        #expect(m.problem == .previewFailed)
        #expect(m.preview == nil)
        #expect(!m.unsure)
        await m.save()
        #expect(writes(api) == ["override:dry"])

        api.fail = { $0 == "override:dry" ? APIError(status: 422, body: Data(#"{"code":"VALIDATION_FAILED","message":"","requestId":"t","errors":{"feeAmount":["Vượt trần"]}}"#.utf8), retryAfterHeader: nil) : nil }
        await m.preview()
        #expect(m.problem == .rejected("Vượt trần"))

        api.fail = { _ in nil }
        api.feeResult = { _ in FeeOverrideResultDTO() }
        await m.preview()
        #expect(m.problem == .previewFailed)
        #expect(m.preview == nil)
    }

    @Test func matPhanHoiGuiLaiCungKhoaSuaNoiDungThiKhoaMoi() async {
        let api = self.api()
        let m = await previewed(api)
        api.failAfter = { $0 == "override" ? APIError(kind: .timeout) : nil }
        await m.save()
        #expect(m.problem == .unsure)
        #expect(m.unsure)
        #expect(m.preview != nil)
        await m.save()
        #expect(api.feeKeys[1] == api.feeKeys[2])

        api.failAfter = { _ in nil }
        m.dismissPreview()
        m.setAmount("160000")
        await m.preview()
        #expect(m.preview != nil)
        await m.save()
        #expect(api.feeKeys[2] != api.feeKeys.last)
        #expect(api.profile!.enrollments[0].feeOverride?.feeAmount == 160_000)
    }

    @Test func matPhanHoiRoiMayKhacDoiTaiLaiNhapLaiSoCuThiLaLenhMoi() async {
        let api = self.api()
        let m = await previewed(api)
        api.failAfter = { $0 == "override" ? APIError(kind: .timeout) : nil }
        await m.save()
        let lostKey = api.feeKeys.last
        api.failAfter = { _ in nil }
        put(api, enrolled(override: FeeOverrideDTO(feeAmount: 180_000)))
        m.dismissPreview()
        await m.preview()
        #expect(m.problem == .conflict)
        await m.load()
        m.setAmount("150000")
        await m.preview()
        await m.save()
        #expect(api.feeKeys.last != lostKey)
    }

    @Test func matPhanHoiRoiMayKhacTraVeMucCuXemLaiThiLaLenhMoi() async {
        let api = self.api()
        let m = await previewed(api)
        api.failAfter = { $0 == "override" ? APIError(kind: .timeout) : nil }
        await m.save()
        let lostKey = api.feeKeys.last
        api.failAfter = { _ in nil }
        put(api, enrolled())
        m.dismissPreview()
        await m.preview()
        await m.save()
        #expect(api.feeKeys.last != lostKey)
    }

    @Test func cungThangApDungChiKhacKyDuocTinhLaiThiKhongBaoThangKhac() async {
        let api = self.api()
        api.feeResult = { dry in FeeOverrideResultDTO(refreshedPeriods: dry ? ["2026-11", "2026-12"] : ["2026-11"], appliesFromMonth: "2026-11") }
        let m = await previewed(api)
        await m.save()
        #expect(m.result == .done(String(localized: "feeOverride.done \("Trần Bình")")))
    }

    @Test func chuaRoRoiTraVeNhuCuVanLuuDuoc() async {
        let api = self.api()
        let m = await previewed(api)
        api.failAfter = { $0 == "override" ? APIError(kind: .timeout) : nil }
        await m.save()
        api.failAfter = { _ in nil }
        m.dismissPreview()
        m.useClassFee()
        #expect(!m.dirty)
        #expect(m.canPreview)
        await m.preview()
        await m.save()
        #expect(api.profile!.enrollments[0].feeOverride == nil)
    }

    @Test func thangVuaChotOMayKhacThiBaoThangThat() async {
        let api = self.api()
        api.feeResult = { dry in dry
            ? FeeOverrideResultDTO(refreshedPeriods: ["2026-12"], appliesFromMonth: "2026-12")
            : FeeOverrideResultDTO(refreshedPeriods: [], appliesFromMonth: "2027-01") }
        let m = await previewed(api)
        await m.save()
        #expect(m.result == .done(String(localized: "feeOverride.doneChanged \("Trần Bình") \(periodLabel("2027-01"))")))
    }

    @Test func mayKhacVuaDoiThiPhaiTaiLai() async {
        let api = self.api()
        let m = await vm(api)
        m.setAmount("150000")
        put(api, enrolled(override: FeeOverrideDTO(discounts: [percent(10)])))
        await m.preview()
        #expect(m.problem == .conflict)
        #expect(writes(api).isEmpty)
        m.setAmount("140000")
        #expect(!m.canPreview)
        await m.load()
        #expect(m.problem == nil)
        #expect(m.edit == FeeEdit(discounts: [percent(10)]))
        m.setAmount("140000")
        #expect(m.canPreview)
        await m.preview()
        #expect(m.preview?.after == FeeOverrideDTO(feeAmount: 140_000, discounts: [percent(10)]))
    }

    /// Lịch nghỉ chưa tới ngày thì em vẫn học; lịch chuyển lớp thì khóa học phí.
    @Test func pendingLeaveStillEditablePendingTransferCloses() async {
        for (kind, open) in [(ChangeKind.leave, true), (.transfer, false)] {
            let api = self.api()
            var e = enrolled()
            e.leftOn = "2027-01-10"
            put(api, e)
            api.profile?.pendingChange = StudentChangeDTO(id: "ch1", kind: kind.rawValue, effectiveOn: "2027-01-10")
            let m = await vm(api)
            #expect((m.base != nil) == open)
            #expect(m.result == (open ? nil : .unknown))
        }
    }

    @Test func saveRefusedByNewPendingChangeClosesWithReason() async {
        let api = self.api()
        let m = await previewed(api)
        api.fail = { $0 == "override" ? APIError(status: 409, body: Data(#"{"code":"CONFLICT_STALE","message":"","requestId":"t","details":{"reason":"pending_change"}}"#.utf8), retryAfterHeader: nil) : nil }
        await m.save()
        #expect(m.result == .done(String(localized: "change.conflict \("Trần Bình")")))
        #expect(m.preview == nil)
    }

    @Test func removingAStaleDiscountRowDoesNothing() async {
        let api = self.api()
        put(api, enrolled(override: FeeOverrideDTO(discounts: [percent(10)])))
        let m = await vm(api)
        m.removeDiscount(0)
        m.removeDiscount(0)
        #expect(m.edit.discounts.isEmpty)
    }

    @Test func lopChiDocThiKhoa402LucLuuCungVay() async {
        let api = self.api()
        let m = await previewed(api)
        api.fail = { $0 == "override" ? APIError(status: 402, body: Data(#"{"code":"READONLY_PLAN_LIMIT","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) : nil }
        await m.save()
        #expect(m.readOnly)
        #expect(m.preview == nil)
        #expect(m.problem == nil)

        api.fail = { _ in nil }
        var d = api.detail!
        d.readOnly = true
        api.detail = d
        let again = await vm(api)
        again.setAmount("1")
        #expect(again.edit == FeeEdit())
        #expect(!again.canPreview)
    }

    @Test func loiLuuChacChan429409Va404() async {
        let api = self.api()
        let m = await previewed(api)
        api.fail = { $0 == "override" ? APIError(status: 403, body: Data(#"{"code":"X","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) : nil }
        await m.save()
        #expect(m.problem == .saveFailed)
        #expect(!m.unsure)
        #expect(m.preview != nil)

        api.fail = { $0 == "override" ? APIError(status: 429, body: Data(#"{"code":"RATE_LIMITED","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) : nil }
        await m.save()
        #expect(m.problem == .rateLimited)
        #expect(!m.unsure)

        api.fail = { $0 == "override" ? APIError(status: 409, body: Data(#"{"code":"CONFLICT_STALE","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) : nil }
        await m.save()
        #expect(m.problem == .conflict)
        #expect(m.preview == nil)

        api.fail = { _ in nil }
        let left = await previewed(api)
        api.fail = { $0 == "override" ? APIError(status: 404, body: Data(#"{"code":"NOT_FOUND","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) : nil }
        await left.save()
        #expect(left.result == .unknown)
    }

    @Test func taiLoiThiThuLaiEmDaRoiLopThiDongMan() async {
        let api = self.api()
        api.fail = { _ in APIError(kind: .offline) }
        let m = FeeOverrideModel(source: api, studentId: "s1", enrollmentId: "e1")
        await m.load()
        #expect(m.failed)
        api.fail = { _ in nil }
        await m.load()
        #expect(m.studentName == "Trần Bình")
        #expect(!m.failed)

        var left = enrolled()
        left.leftOn = "2026-12-20"
        put(api, left)
        m.setAmount("5")
        await m.preview()
        #expect(m.result == .unknown)
    }

    @Test func formNhap0GatVeGiongLopToiDaNamGiamTru() async {
        let api = self.api()
        let m = await vm(api)
        m.setAmount("0")
        await m.preview()
        #expect(m.showErrors)
        #expect(writes(api).isEmpty)
        m.setAmount("")
        m.setChargeExcused(false)
        #expect(m.edit.chargeExcused == false)
        m.setChargeExcused(true)
        #expect(!m.dirty)

        m.openDiscount()
        m.addDiscount()
        #expect(m.adding?.showErrors == true)
        for _ in 0..<6 {
            m.openDiscount()
            m.setDiscountName("G")
            m.setDiscountValue("10")
            m.addDiscount()
        }
        #expect(m.edit.discounts.count == 5)
        #expect(m.adding == nil)
        m.useClassFee()
        #expect(!m.dirty)
    }
}
