import Foundation
import Testing
@testable import DayHoc

// Cùng ca kiểm thử với `ComplianceTest` bên Android.

private let T500 = 500_000_000
private let T1B = 1_000_000_000

private let LOW = TaxAlertDTO(id: "low", thresholdAmount: T500)
private let HIGH = TaxAlertDTO(id: "high", thresholdAmount: T1B)

/// Hai ngưỡng như server hiện trả.
private func thresholds(_ total: Int) -> [TaxThresholdDTO] {
    [T500, T1B].map { t in
        let warn = t / 10 * 8
        let progress = (Double(total) * 1000 / Double(t)).rounded() / 10
        let status = total >= t ? "exceeded" : (total >= warn ? "warning" : "below")
        return TaxThresholdDTO(thresholdAmount: t, warnAmount: warn, progressPercent: progress, status: status)
    }
}

private func book(_ year: Int, _ total: Int, _ alerts: [TaxAlertDTO] = []) -> RevenueBookDTO {
    RevenueBookDTO(year: year, cumulativeAmount: total, thresholds: thresholds(total), alerts: alerts,
                   entries: RevenueEntryPageDTO(items: [], total: 0, page: 1, totalAmount: total))
}

private func item(_ key: String, _ status: String = "todo", _ no: String? = nil) -> ChecklistItemDTO {
    ChecklistItemDTO(
        itemKey: key,
        title: key == REGISTERED ? "Đăng ký hộ kinh doanh" : (key == REGISTRATION_NO ? "Lưu số giấy chứng nhận" : key),
        description: "Mô tả \(key)",
        status: status,
        data: no.map { RegistrationDTO(registrationNo: $0) }
    )
}

private let SERVER_ERROR = APIError(kind: .http, status: 500, code: "X")

struct ComplianceRulesTests {
    private func banner(_ b: RevenueBookDTO, dismissed: Set<String> = []) -> [String] {
        openAlerts(b, dismissed).map { $0.alert.id }
    }

    @Test func mucVaNguongCuaThanhTheoStatusServer() {
        let below = thresholds(399_999_999)
        #expect(highestAlerting(below) == nil)
        #expect(barThreshold(below)?.thresholdAmount == T500)
        let near = thresholds(400_000_000)
        #expect(highestAlerting(near)?.thresholdAmount == T500)
        #expect(highestAlerting(near)?.level == .warning)
        #expect(barThreshold(near)?.thresholdAmount == T500)
        let reached = thresholds(500_000_000)
        #expect(highestAlerting(reached)?.thresholdAmount == T500)
        #expect(highestAlerting(reached)?.level == .exceeded)
        #expect(barThreshold(reached)?.thresholdAmount == T1B)
        #expect(barThreshold(reached)?.level == .below)
        // 800 triệu: phụ đề theo ngưỡng cao.
        #expect(highestAlerting(thresholds(800_000_000))?.thresholdAmount == T1B)
        #expect(highestAlerting(thresholds(800_000_000))?.level == .warning)
        #expect(barThreshold(thresholds(1_043_200_000))?.thresholdAmount == T1B)
        #expect(barThreshold([]) == nil)
    }

    @Test func mucTheoStatusKhongTheoPhanTramStatusLaCoiNhuChuaToi() {
        #expect(TaxThresholdDTO(thresholdAmount: 500, warnAmount: 400, progressPercent: 99, status: "below").level == .below)
        #expect(TaxThresholdDTO(thresholdAmount: 500, warnAmount: 400, progressPercent: 99, status: "???").level == .below)
    }

    @Test func bannerChiKhiCanhBaoChuaDongVaNguongConOMucCanhBao() {
        #expect(banner(book(2026, 412_350_000, [LOW])) == ["low"])
        #expect(banner(book(2026, 412_350_000, [TaxAlertDTO(id: "low", thresholdAmount: T500, dismissedAt: "2026-12-01T08:00:00+07:00")])) == [])
        #expect(banner(book(2026, 412_350_000, [LOW]), dismissed: ["low"]) == [])
        // Ca biên 9: hủy khoản thu, lũy kế tụt dưới mốc.
        #expect(banner(book(2026, 399_000_000, [LOW])) == [])
        #expect(banner(book(2026, 412_350_000)) == [])
        // Mốc thấp trước, dù server trả mới trước.
        #expect(banner(book(2026, 850_000_000, [HIGH, LOW])) == ["low", "high"])
        // Ngưỡng lạ không khớp cái nào.
        #expect(banner(book(2026, 850_000_000, [TaxAlertDTO(id: "x", thresholdAmount: 7)])) == [])
    }

    @Test func rutGonSoTien() {
        #expect([500_000_000, 1_000_000_000, 1_500_000_000, 412_350_000, 0].map(shortVnd) == ["500 triệu", "1 tỷ", "1.500 triệu", "412.350.000 đ", "0 đ"])
    }

    @Test func namChonDuoc() {
        #expect(yearOptions(nil, nil, nil) == [])
        #expect(yearOptions(nil, 2026, 2026) == [2026])
        #expect(yearOptions(2027, 2026, 2026) == [2027, 2026])
        #expect(yearOptions(2027, 2024, 2027) == [2027, 2026, 2024])
        // Sang năm mới khi đang xem năm kia.
        #expect(yearOptions(2027, nil, 2025) == [2027, 2026, 2025])
    }

    @Test func chiHaiKhoaDuocHienVaDemTrangThaiLaLaChuaXong() {
        let list = ChecklistDTO(items: [item("moi"), item(REGISTERED, "archived"), item("public_disclosure", "done"), item(REGISTRATION_NO, "done", "MAU-0000-0001")])
        #expect(visibleItems(list).map(\.itemKey) == [REGISTERED, REGISTRATION_NO])
        #expect(visibleItems(list).map(\.done) == [false, true])
        #expect(savedNumber(list) == "MAU-0000-0001")
        #expect(savedNumber(ChecklistDTO(items: [item(REGISTRATION_NO, "todo", "MAU-0000-0001")])) == nil)
    }

    @Test func docJSONCoTruongLaGuiJSONDungHopDong() throws {
        let json = #"""
        {"year":2026,"cumulativeAmount":5,"monthly":[],"thresholds":[{"thresholdAmount":500,"warnAmount":400,"progressPercent":1,"status":"moi"}],
        "alerts":[{"id":"a","milestone":"2b","warnAmount":4,"thresholdAmount":500,"dismissedAt":null}],"entries":{"items":[],"total":0,"page":1,"pageSize":1,"totalAmount":5}}
        """#
        let b = try JSONDecoder().decode(RevenueBookDTO.self, from: Data(json.utf8))
        #expect(b.year == 2026)
        #expect(b.cumulativeAmount == 5)
        #expect(b.thresholds == [TaxThresholdDTO(thresholdAmount: 500, warnAmount: 400, progressPercent: 1, status: "moi")])
        #expect(b.alerts == [TaxAlertDTO(id: "a", thresholdAmount: 500)])
        #expect(b.entries.total == 0)
        #expect(b.entries.totalAmount == 5)
        #expect(b.entries.items.isEmpty)
        #expect(try encode(UpdateItemRequest(status: TODO)) == #"{"status":"todo"}"#)
        #expect(try encode(UpdateItemRequest(status: DONE, data: RegistrationDTO(registrationNo: "A1"))) == #"{"data":{"registrationNo":"A1"},"status":"done"}"#)
    }

    @Test func loiKhiGhi() {
        for e in [APIError(kind: .offline), APIError(kind: .timeout), APIError(kind: .invalidResponse), SERVER_ERROR] {
            #expect(writeError(e) == .unsure)
        }
        #expect(writeError(APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")) == .inProgress)
        #expect(writeError(APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")) == .invalid(nil))
        var e = APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")
        e.fieldErrors = ["data.registrationNo": ["Vui lòng nhập số giấy chứng nhận."]]
        #expect(writeError(e) == .invalid("Vui lòng nhập số giấy chứng nhận."))
        #expect(writeError(APIError(kind: .http, status: 403, code: "FORBIDDEN")) == .failed)
    }

    private func encode<T: Encodable>(_ value: T) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return String(data: try encoder.encode(value), encoding: .utf8)!
    }
}

/// Ô nhớ cho `online` đổi được trong một test.
private final class Box: @unchecked Sendable {
    var value: Bool
    init(_ value: Bool) { self.value = value }
}

/// Hai lượt tải chạy song song cùng ghi vào mảng: giữ trên luồng chính để không mất lần ghi.
@MainActor
private final class FakeComplianceService: ComplianceService {
    var now = 2026
    var books: [Int: RevenueBookDTO] = [:]
    var list = ChecklistDTO(items: [item(REGISTERED), item(REGISTRATION_NO), item("public_disclosure"), item("school_declaration", "not_applicable")])
    var bookError: APIError?
    var listError: APIError?
    var writeError: APIError?
    var lost = false
    var dismissErrors: [String: APIError] = [:]

    var bookGate: AsyncGate?
    /// Riêng lệnh không kèm năm (hỏi năm nay).
    var nowGate: AsyncGate?
    var listGate: AsyncGate?
    var writeGate: AsyncGate?

    var years: [Int?] = []
    var listCalls = 0
    var dismissed: [String] = []
    var writes: [(String, UpdateItemRequest)] = []
    var keys: [String] = []

    init() {
        books[2026] = book(2026, 412_350_000, [LOW])
        books[2025] = book(2025, 0)
    }

    func revenueBook(year: Int?, page: Int, pageSize: Int) async throws -> RevenueBookDTO {
        years.append(year)
        let value = books[year ?? now] ?? book(year ?? now, 0)
        await bookGate?.wait()
        if year == nil { await nowGate?.wait() }
        if let bookError { throw bookError }
        return value
    }

    func dismissAlert(id: String) async throws {
        dismissed.append(id)
        if let e = dismissErrors[id] { throw e }
        books = books.mapValues { b in
            RevenueBookDTO(year: b.year, cumulativeAmount: b.cumulativeAmount, thresholds: b.thresholds,
                           alerts: b.alerts.map { $0.id == id ? TaxAlertDTO(id: $0.id, thresholdAmount: $0.thresholdAmount, dismissedAt: "2026-12-27T08:00:00+07:00") : $0 },
                           entries: b.entries)
        }
    }

    func checklist() async throws -> ChecklistDTO {
        listCalls += 1
        let value = list
        await listGate?.wait()
        if let listError { throw listError }
        return value
    }

    func updateItem(itemKey: String, key: String, body: UpdateItemRequest) async throws -> ChecklistDTO {
        writes.append((itemKey, body))
        keys.append(key)
        await writeGate?.wait()
        if writeError == nil || lost {
            list = ChecklistDTO(items: list.items.map {
                $0.itemKey == itemKey ? ChecklistItemDTO(itemKey: $0.itemKey, title: $0.title, description: $0.description, status: body.status, data: body.data) : $0
            })
        }
        if let writeError { throw writeError }
        return list
    }
}

@MainActor
final class ComplianceModelTests {
    private let fake = FakeComplianceService()
    private let online = Box(true)

    private func open(_ year: Int? = nil) async -> ComplianceModel {
        let model = ComplianceModel(source: fake, notifiedYear: year) { [online] in online.value }
        await model.refresh()
        return model
    }

    private var registered: Bool { visibleItems(fake.list).first { $0.itemKey == REGISTERED }?.done ?? false }

    @Test func moTuTabThemLayNamServerTraKhongKemNam() async {
        let model = ComplianceModel(source: fake, notifiedYear: nil) { [online] in online.value }
        #expect(model.year == nil)
        #expect(model.years.isEmpty)
        await model.refresh()
        #expect(fake.years == [nil])
        #expect(model.year == 2026)
        #expect(model.years == [2026, 2025])
        #expect(!model.canReturnToNow)
        #expect(model.banner?.thresholdAmount == T500)
    }

    @Test func moTuThongBaoNamCuVeNamNayDoiCaSoLanBannerChecklistDungYen() async {
        fake.now = 2027
        fake.books[2026] = book(2026, 1_043_200_000, [HIGH, LOW])
        let model = await open(2026)
        #expect(Set(fake.years) == [nil, 2026])
        #expect(model.years == [2027, 2026])
        #expect(model.book?.cumulativeAmount == 1_043_200_000)
        #expect(model.banner?.thresholdAmount == T1B)
        #expect(model.canReturnToNow)
        model.select(2027)
        #expect(model.book == nil)
        #expect(model.banner == nil)
        await runPending()
        #expect(model.year == 2027)
        #expect(model.book?.cumulativeAmount == 0)
        #expect(model.banner == nil)
        #expect(!model.canReturnToNow)
        #expect(fake.listCalls == 1)
        // Thông báo của năm nay, tự chọn năm trước: cũng không có.
        let sameYear = await open(2027)
        sameYear.select(2026)
        #expect(!sameYear.canReturnToNow)
        // Tự chọn năm trước khi mở từ tab Thêm: không có "Về năm nay".
        let more = await open()
        more.select(2026)
        #expect(!more.canReturnToNow)
    }

    @Test func chuaBietNamNayThiChiCoNamCuaThongBaoLamMoiThiThuLai() async {
        fake.now = 2027
        fake.bookError = APIError(kind: .offline)
        let model = await open(2026)
        #expect(model.bookError == APIError(kind: .offline))
        #expect(model.years == [2026])
        #expect(!model.canReturnToNow)
        fake.bookError = nil
        await model.refresh()
        #expect(model.bookError == nil)
        #expect(model.years == [2027, 2026])
        #expect(model.canReturnToNow)
    }

    @Test func namDangXemKhongPhaiChoLenhHoiNamNay() async {
        let now = AsyncGate()
        fake.nowGate = now
        let model = ComplianceModel(source: fake, notifiedYear: 2025) { true }
        let loading = Task { await model.refresh() }
        let end = ContinuousClock.now + .seconds(5)
        while model.book == nil, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(model.book?.year == 2025)
        #expect(model.nowYear == nil)
        await now.open()
        await loading.value
        #expect(model.nowYear == 2026)
    }

    @Test func doiNamNhanhTraLoiCuaNamCuVeMuonBiBo() async {
        let model = await open()
        let slow = AsyncGate()
        fake.bookGate = slow
        model.select(2025)
        await runPending()
        fake.bookGate = nil
        model.select(2026)
        await runPending()
        await slow.open()
        await runPending()
        #expect(model.year == 2026)
        #expect(model.book?.cumulativeAmount == 412_350_000)
    }

    @Test func sangNamMoiThiLamMoiBietNamNayVanXemNamCu() async {
        let model = await open()
        fake.now = 2027
        await model.refresh()
        #expect(model.nowYear == 2027)
        #expect(model.year == 2026)
        #expect(model.book?.cumulativeAmount == 412_350_000)
    }

    @Test func loiMotKhoiThiKhoiKiaVanHienThuLaiChiTaiKhoiLoi() async {
        fake.listError = SERVER_ERROR
        let model = await open()
        #expect(model.checklistError == SERVER_ERROR)
        #expect(model.book?.cumulativeAmount == 412_350_000)
        #expect(!model.offline)
        #expect(model.notice == nil)
        fake.listError = nil
        model.loadChecklist()
        await runPending()
        #expect(fake.years.count == 1)
        #expect(fake.list.items.count == 4)
    }

    @Test func matMangChuaCoSoRoiDaCoSoThiGiuVaBaoMotLan() async {
        fake.bookError = APIError(kind: .offline)
        fake.listError = APIError(kind: .offline)
        let model = await open()
        #expect(model.offline)
        fake.bookError = nil
        fake.listError = nil
        await model.refresh()
        #expect(!model.offline)
        fake.bookError = APIError(kind: .offline)
        fake.listError = APIError(kind: .offline)
        await model.refresh(pull: true)
        #expect(!model.refreshing)
        #expect(model.notice == .refreshFailed)
        #expect(model.book?.cumulativeAmount == 412_350_000)
        // Đổi năm lúc mất mạng: chỉ khối doanh thu báo lỗi.
        model.select(2025)
        await runPending()
        #expect(model.bookError == APIError(kind: .offline))
        #expect(!model.offline)
    }

    @Test func dongHaiMocThapTruocMoLaiKhongHien() async {
        fake.books[2026] = book(2026, 850_000_000, [HIGH, LOW])
        let model = await open()
        model.dismissBanner()
        model.dismissBanner()
        #expect(model.dismissing)
        #expect(model.banner?.thresholdAmount == T1B)
        await runPending()
        #expect(fake.dismissed == ["low", "high"])
        #expect(model.banner == nil)
        #expect((await open()).banner == nil)
    }

    @Test func dongMocCaoLoiThiConBannerMocCaoDongLaiDuocKhongGuiLaiMocThap() async {
        fake.books[2026] = book(2026, 850_000_000, [HIGH, LOW])
        fake.dismissErrors["high"] = APIError(kind: .offline)
        let model = await open()
        model.dismissBanner()
        await runPending()
        #expect(model.notice == .dismissFailed)
        #expect(model.banner?.thresholdAmount == T1B)
        #expect(!model.dismissing)
        fake.dismissErrors.removeAll()
        model.dismissBanner()
        await runPending()
        #expect(fake.dismissed == ["low", "high", "high"])
        #expect(model.banner == nil)
    }

    @Test func dongMocThapLoiThiDung404ThiTaiLaiKhongBao() async {
        fake.books[2026] = book(2026, 850_000_000, [HIGH, LOW])
        fake.dismissErrors["low"] = SERVER_ERROR
        let model = await open()
        model.dismissBanner()
        await runPending()
        #expect(fake.dismissed == ["low"])
        model.noticeShown()
        fake.dismissErrors["low"] = APIError(kind: .http, status: 404, code: "NOT_FOUND")
        fake.books[2026] = book(2026, 850_000_000)
        model.dismissBanner()
        await runPending()
        #expect(model.notice == nil)
        #expect(model.banner == nil)
    }

    @Test func danhDauBoDanhDauBamHaiLanGuiMotLanDoiDauKhiServerNhan() async {
        let model = await open()
        model.mark(true)
        model.mark(true)
        #expect(model.marking)
        #expect(!registered)
        await runPending()
        #expect(registered)
        #expect(!model.marking)
        model.mark(false)
        await runPending()
        #expect(!registered)
        #expect(fake.writes.map(\.1.status) == [DONE, TODO])
        #expect(Set(fake.keys).count == 2)
    }

    @Test func danhDauMatPhanHoiThiThuLaiCungKhoaTaiLaiThayDaXongThiKhongGuiNua() async {
        let model = await open()
        fake.writeError = APIError(kind: .timeout)
        model.mark(true)
        await runPending()
        #expect(model.notice == .markUnsure(true))
        #expect(!registered)
        fake.lost = true
        model.mark(true)
        await runPending()
        #expect(fake.keys.count == 2)
        #expect(Set(fake.keys).count == 1)
        fake.writeError = nil
        model.loadChecklist()
        await runPending()
        #expect(registered)
        model.mark(true)
        await runPending()
        #expect(fake.writes.count == 2)
    }

    @Test func lanTruocChuaRoMaThuLaiGapLoiKhacThiVanLaChuaRoTuKhiThaySoLieuCuaServer() async {
        let model = await open()
        fake.writeError = APIError(kind: .timeout)
        fake.lost = true
        model.mark(true)
        await runPending()
        func retry() async -> ComplianceNotice? {
            model.noticeShown()
            model.mark(true)
            await runPending()
            return model.notice
        }
        online.value = false
        #expect(await retry() == .markUnsure(true))
        online.value = true
        fake.lost = false
        for e in [APIError(kind: .http, status: 403, code: "FORBIDDEN"), APIError(kind: .http, status: 429, code: "RATE_LIMITED")] {
            fake.writeError = e
            #expect(await retry() == .markUnsure(true))
        }
        model.loadChecklist()
        await runPending()
        #expect(registered)
        model.noticeShown()
        model.mark(false)
        await runPending()
        #expect(model.notice == .markFailed)
    }

    @Test func dangDanhDauThiKhongMoSoGiayDangMoSoGiayThiKhongDanhDau() async {
        let model = await open()
        fake.writeGate = AsyncGate()
        model.mark(true)
        await runPending()
        model.openNumber()
        #expect(model.number == nil)
        if let gate = fake.writeGate { await gate.open() }
        await runPending()
        model.openNumber()
        model.mark(false)
        #expect(!model.marking)
        #expect(model.number?.text == "")
    }

    @Test func lanDanhDauChuaRoThiDongSoGiayXongTaiLaiChecklist() async {
        let model = await open()
        fake.writeError = APIError(kind: .timeout)
        fake.lost = true
        model.mark(true)
        await runPending()
        model.openNumber()
        model.leaveNumber()
        await runPending()
        #expect(registered)
    }

    @Test func danhDauLucMatMangHoacBiTuChoiThiBaoChuaLuu() async {
        let model = await open()
        online.value = false
        model.mark(true)
        #expect(model.notice == .markFailed)
        #expect(fake.writes.isEmpty)
        online.value = true
        model.noticeShown()
        fake.writeError = APIError(kind: .http, status: 403, code: "FORBIDDEN")
        model.mark(true)
        await runPending()
        #expect(model.notice == .markFailed)
        fake.writeError = APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")
        model.mark(true)
        await runPending()
        #expect(model.notice == .markInProgress)
    }

    @Test func banChecklistCuVeMuonKhongGhiDeDauVuaDoi() async {
        let model = await open()
        let slow = AsyncGate()
        fake.listGate = slow
        let refreshTask = Task { await model.refresh() }
        await runPending()
        model.mark(true)
        await runPending()
        await slow.open()
        await refreshTask.value
        await runPending()
        #expect(registered)
        #expect(!model.refreshing)
    }

    @Test func luuSoGiayCatKhoangTrangTrongThiKhongLuuDuoc() async {
        let model = await open()
        model.mark(true)
        await runPending()
        model.openNumber()
        #expect(model.number?.canSave == false)
        model.editNumber("   ")
        #expect(model.number?.canSave == false)
        model.saveNumber()
        model.editNumber("  MAU-0000-0001 ")
        model.saveNumber()
        model.saveNumber()
        await runPending()
        #expect(fake.writes.filter { $0.0 == REGISTRATION_NO }.count == 1)
        #expect(fake.writes.last?.0 == REGISTRATION_NO)
        #expect(fake.writes.last?.1 == UpdateItemRequest(status: DONE, data: RegistrationDTO(registrationNo: "MAU-0000-0001")))
        #expect(model.number == nil)
        #expect(model.notice == .numberSaved)
        #expect(visibleItems(fake.list).map(\.done) == [true, true])
        model.openNumber()
        #expect(model.number?.text == "MAU-0000-0001")
        #expect(model.number?.canSave == false)
        model.editNumber(String(repeating: "x", count: 60))
        #expect(model.number?.text.count == 50)
    }

    @Test func loi422GiuNoiDungMatPhanHoiGiuKhoaSuaRoiGuiThiKhoaMoi() async {
        let model = await open()
        model.openNumber()
        model.editNumber("SAI")
        fake.writeError = APIError(kind: .http, status: 422, code: "VALIDATION_FAILED")
        model.saveNumber()
        await runPending()
        #expect(model.number?.error == .invalid(nil))
        #expect(model.number?.text == "SAI")
        #expect(model.number?.unsure == false)
        model.editNumber("MAU-1")
        #expect(model.number?.error == nil)
        fake.writeError = APIError(kind: .timeout)
        model.saveNumber()
        await runPending()
        #expect(model.number?.unsure == true)
        fake.writeError = APIError(kind: .http, status: 429, code: "RATE_LIMITED")
        model.saveNumber()
        await runPending()
        #expect(model.number?.unsure == true)
        fake.writeError = APIError(kind: .http, status: 409, code: "IDEMPOTENCY_IN_PROGRESS")
        model.saveNumber()
        await runPending()
        #expect(model.number?.error == .inProgress)
        model.editNumber("MAU-2")
        fake.writeError = nil
        model.saveNumber()
        await runPending()
        #expect(fake.keys[1] == fake.keys[2])
        #expect(fake.keys[1] == fake.keys[3])
        #expect(fake.keys[3] != fake.keys[4])
        #expect(savedNumber(fake.list) == "MAU-2")
    }

    @Test func matMangTruocKhiGuiThiKhongGui() async {
        let model = await open()
        model.openNumber()
        model.editNumber("MAU-1")
        online.value = false
        model.saveNumber()
        await runPending()
        #expect(model.number?.error == .offline)
        #expect(model.number?.unsure == false)
        #expect(fake.writes.isEmpty)
    }

    @Test func dongKhiCoChuChuaLuuThiHoiChuaRoKetQuaThiTaiLaiDangGuiThiKhongDong() async {
        let model = await open()
        model.openNumber()
        model.leaveNumber()
        #expect(model.number == nil)
        #expect(fake.listCalls == 1)
        model.openNumber()
        model.editNumber("MAU-1")
        model.leaveNumber()
        #expect(model.number?.closing == true)
        model.stayInNumber()
        #expect(model.number?.text == "MAU-1")
        let gate = AsyncGate()
        fake.writeGate = gate
        fake.writeError = APIError(kind: .offline)
        fake.lost = true
        model.saveNumber()
        await runPending()
        model.leaveNumber()
        model.editNumber("KHAC")
        #expect(model.number?.text == "MAU-1")
        #expect(model.number?.closing == false)
        // Đang mở sheet: làm mới không đụng tới checklist.
        await model.refresh()
        #expect(fake.listCalls == 1)
        await gate.open()
        await runPending()
        model.leaveNumber()
        #expect(model.number?.closing == true)
        model.closeNumber()
        await runPending()
        #expect(savedNumber(fake.list) == "MAU-1")
    }

    @Test func boSoDaLuuLoiThiOLaiHopThoaiChuaRoThiGiuLaiSeTaiLai() async {
        fake.list = ChecklistDTO(items: [item(REGISTERED), item(REGISTRATION_NO, "done", "MAU-1")])
        let model = await open()
        model.openNumber()
        model.removeNumber()
        #expect(fake.writes.isEmpty)
        model.askRemove()
        model.keepNumber()
        #expect(model.number?.removing == false)
        model.askRemove()
        fake.writeError = APIError(kind: .http, status: 403, code: "FORBIDDEN")
        model.removeNumber()
        await runPending()
        #expect(model.number?.removing == true)
        #expect(model.number?.error == .failed)
        fake.writeError = APIError(kind: .offline)
        fake.lost = true
        model.removeNumber()
        await runPending()
        #expect(model.number?.error == .unsure)
        model.keepNumber()
        await runPending()
        #expect(model.number == nil)
        #expect(savedNumber(fake.list) == nil)
        // Lần thường.
        fake.list = ChecklistDTO(items: [item(REGISTRATION_NO, "done", "MAU-1")])
        fake.writeError = nil
        await model.refresh()
        model.openNumber()
        model.askRemove()
        model.removeNumber()
        model.removeNumber()
        await runPending()
        #expect(fake.writes.last?.0 == REGISTRATION_NO)
        #expect(fake.writes.last?.1 == UpdateItemRequest(status: TODO))
        #expect(fake.writes.count == 3)
        #expect(model.notice == .numberRemoved)
        #expect(model.number == nil)
    }
}
