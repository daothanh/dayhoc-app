import Foundation
import Testing
@testable import DayHoc

/// Server giả giữ cài đặt thật; `lost`: đã lưu nhưng mất phản hồi.
final class FakeSettingsService: SettingsService, @unchecked Sendable {
    private let lock = NSLock()
    private var _dunning = DunningSettingsDTO(enabled: true, offsetsDays: [-1, 0, 3, 7])
    private var _quiet = QuietHoursDTO(start: "21:30", end: "07:00")
    private var _error: APIError?
    var lost = false
    private var _gate: AsyncGate?
    private var _loadGate: AsyncGate?

    var dunning: DunningSettingsDTO {
        get { lock.withLock { _dunning } }
        set { lock.withLock { _dunning = newValue } }
    }
    var quiet: QuietHoursDTO {
        get { lock.withLock { _quiet } }
        set { lock.withLock { _quiet = newValue } }
    }
    var error: APIError? {
        get { lock.withLock { _error } }
        set { lock.withLock { _error = newValue } }
    }
    var gate: AsyncGate? {
        get { lock.withLock { _gate } }
        set { lock.withLock { _gate = newValue } }
    }
    /// Giữ lượt tải giờ yên lặng; câu trả lời chốt từ lúc hỏi.
    var loadGate: AsyncGate? {
        get { lock.withLock { _loadGate } }
        set { lock.withLock { _loadGate = newValue } }
    }
    private(set) var dunningPuts: [DunningSettingsDTO] = []
    private(set) var quietPuts: [QuietHoursDTO] = []
    private(set) var previews: [Int] = []

    func dunning() async throws -> DunningSettingsDTO {
        if let error { throw error }
        return dunning
    }

    func quietHours() async throws -> QuietHoursDTO {
        if let error { throw error }
        let answer = quiet
        await loadGate?.wait()
        return answer
    }

    func putDunning(_ body: DunningSettingsDTO) async throws -> DunningSettingsDTO {
        dunningPuts.append(body)
        await gate?.wait()
        if lost { dunning = body }
        if let error { throw error }
        dunning = body
        return dunning
    }

    func putQuietHours(_ body: QuietHoursDTO) async throws -> QuietHoursDTO {
        quietPuts.append(body)
        await gate?.wait()
        if lost { quiet = body }
        if let error { throw error }
        quiet = body
        return quiet
    }

    func dunningPreview(offsetDays: Int) async throws -> DunningPreviewDTO {
        previews.append(offsetDays)
        await gate?.wait()
        if let error { throw error }
        return DunningPreviewDTO(title: "DayHoc nhắc học phí", body: "mốc \(offsetDays)")
    }
}

struct SettingsRulesTests {
    @Test func themMocTheoPhiaNgoaiKhoangVaTrung() {
        let now = [-1, 0, 7]
        #expect(offsetInput(.before, "7", now) == .ok(-7))
        #expect(offsetInput(.after, "30", now) == .ok(30))
        #expect(offsetInput(.dueDay, "", [3]) == .ok(0))
        #expect(offsetInput(.before, "8", now) == .bad(.beforeRange))
        #expect(offsetInput(.before, "", now) == .bad(.beforeRange))
        #expect(offsetInput(.after, "31", now) == .bad(.afterRange))
        #expect(offsetInput(.after, "0", now) == .bad(.afterRange))
        #expect(offsetInput(.after, "07", now) == .bad(.duplicate))
        #expect(offsetInput(.dueDay, "", now) == .bad(.duplicate))
    }

    @Test func khungYenLangQuaDemVaCungNgay() {
        let night = QuietHoursDTO(start: "22:00", end: "06:30")
        #expect(quietMinutes(night) == 510)
        #expect(overnight(night))
        let noon = QuietHoursDTO(start: "12:00", end: "13:30")
        #expect(quietMinutes(noon) == 90)
        #expect(!overnight(noon))
        #expect(quietMinutes(QuietHoursDTO(start: "12:00", end: "12:00")) == 0)
    }

    @Test func khungChua9GioThiLoiNhacCho() {
        #expect(holdsDunning(QuietHoursDTO(start: "22:00", end: "09:30")))
        #expect(holdsDunning(QuietHoursDTO(start: "09:00", end: "10:00")))
        #expect(!holdsDunning(QuietHoursDTO(start: "22:00", end: "09:00")))
        #expect(!holdsDunning(QuietHoursDTO(start: "21:30", end: "07:00")))
        #expect(!holdsDunning(QuietHoursDTO(start: "09:00", end: "09:00")))
    }

    @Test func bodyGuiDuTruongKeCaTat() throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let d = try encoder.encode(DunningSettingsDTO(enabled: false, offsetsDays: [3]))
        #expect(String(decoding: d, as: UTF8.self) == #"{"enabled":false,"offsetsDays":[3]}"#)
        let q = try encoder.encode(QuietHoursDTO(start: "21:30", end: "07:00"))
        #expect(String(decoding: q, as: UTF8.self) == #"{"end":"07:00","start":"21:30"}"#)
    }

    @Test func loiLuu() {
        #expect(saveError(APIError(kind: .offline)) == .unknown)
        #expect(saveError(apiError(503, "")) == .unknown)
        #expect(saveError(apiError(429, "RATE_LIMITED")) == .rateLimited)
        #expect(saveError(apiError(422, "VALIDATION_FAILED")) == .failed)
    }
}

@MainActor
final class SettingsModelTests {
    private func makeDunning(_ api: FakeSettingsService) -> SettingModel<DunningSettingsDTO> {
        let model = SettingModel(load: { try await sorted(api.dunning()) }, save: { try await sorted(api.putDunning($0)) })
        Task { await model.refresh() }
        return model
    }

    private func makeQuiet(_ api: FakeSettingsService) -> SettingModel<QuietHoursDTO> {
        let model = SettingModel(load: { try await checked(api.quietHours()) }, save: { try await checked(api.putQuietHours($0)) })
        Task { await model.refresh() }
        return model
    }

    @Test func taiSuaMocLuuBamHaiLanChiGuiMot() async {
        let api = FakeSettingsService()
        let vm = makeDunning(api)
        await runPending()
        #expect(!vm.state.dirty)
        await vm.save()
        await runPending()
        #expect(api.dunningPuts.isEmpty)

        vm.add(-3)
        vm.add(-3)
        vm.remove(7)
        #expect(vm.state.draft?.offsetsDays == [-3, -1, 0, 3])
        // Hai lần bấm sát nhau, rồi chạm công tắc lúc đang gửi.
        let gate = AsyncGate()
        api.gate = gate
        let taps = [Task { await vm.save() }, Task { await vm.save() }]
        await runPending()
        vm.setEnabled(false)
        await gate.open()
        for t in taps { await t.value }
        await runPending()
        #expect(api.dunningPuts == [DunningSettingsDTO(enabled: true, offsetsDays: [-3, -1, 0, 3])])
        #expect(vm.state.done == api.dunning)
        #expect(!vm.state.dirty)
        vm.doneShown()
        #expect(vm.state.done == nil)
    }

    @Test func itNhatMotMocNhieuNhatSau() async {
        let api = FakeSettingsService()
        api.dunning = DunningSettingsDTO(enabled: true, offsetsDays: [3])
        let vm = makeDunning(api)
        await runPending()
        vm.remove(3)
        #expect(vm.state.draft?.offsetsDays == [3])
        for offset in 4...10 { vm.add(offset) }
        #expect(vm.state.draft?.offsetsDays.count == 6)
    }

    @Test func loiTaiThiThuLaiDuoc() async {
        let api = FakeSettingsService()
        api.error = APIError(kind: .offline)
        let vm = makeQuiet(api)
        await runPending()
        #expect(vm.state.failed)
        api.error = nil
        await vm.refresh()
        #expect(!vm.state.failed)
        await runPending()
        #expect(vm.state.draft == api.quiet)
        vm.edit { var c = $0; c.start = "22:00"; return c }
        await vm.refresh()
        await runPending()
        #expect(vm.state.draft?.start == "22:00")
    }

    @Test func manHienLaiThiTaiLaiKhiChuaSua() async {
        let api = FakeSettingsService()
        let vm = makeQuiet(api)
        await runPending()
        api.quiet = QuietHoursDTO(start: "20:00", end: "06:00")
        await vm.refresh()
        #expect(vm.state.draft == api.quiet)
        #expect(!vm.state.dirty)
        api.error = APIError(kind: .offline)
        await vm.refresh()
        await runPending()
        #expect(!vm.state.failed)
        #expect(vm.state.draft?.start == "20:00")
        api.error = nil
        api.quiet = QuietHoursDTO(start: "19:00", end: "06:00")
        let gate = AsyncGate()
        api.loadGate = gate
        let reload = Task { await vm.refresh() }
        await runPending()
        vm.edit { var c = $0; c.start = "23:00"; return c }
        await gate.open()
        await reload.value
        #expect(vm.state.draft?.start == "23:00")
        #expect(vm.state.dirty)
    }

    /// Bản tải bắt đầu trước khi lưu, về sau khi lưu xong: không đè bản vừa lưu.
    @Test func banTaiCuVeSauKhiLuuThiBo() async {
        let api = FakeSettingsService()
        let vm = makeQuiet(api)
        await runPending()
        let gate = AsyncGate()
        api.loadGate = gate
        let reload = Task { await vm.refresh() }
        await runPending()
        vm.edit { var c = $0; c.start = "23:00"; return c }
        await vm.save()
        await gate.open()
        await reload.value
        #expect(vm.state.saved?.start == "23:00")
        #expect(vm.state.draft?.start == "23:00")
    }

    @Test func chuaRoDaLuuChuaThiCauCanhBao() {
        let on = DunningSettingsDTO(enabled: true, offsetsDays: [3])
        let off = DunningSettingsDTO(enabled: false, offsetsDays: [3])
        #expect(enabledOnServer(SettingState(saved: on, draft: on)))
        #expect(enabledOnServer(SettingState(saved: on, draft: off)))
        #expect(!enabledOnServer(SettingState(saved: off, draft: on)))
        #expect(!enabledOnServer(SettingState(saved: on, draft: on, unsure: true)))
        #expect(enabledOnServer(SettingState(saved: off, draft: off, unsure: true)))
    }

    @Test func gioSaiDangLaLoiTai() async {
        let api = FakeSettingsService()
        api.quiet = QuietHoursDTO(start: "9h", end: "07:00")
        let vm = makeQuiet(api)
        await runPending()
        #expect(vm.state.failed)
    }

    @Test func matPhanHoiThiGiuNoiDungSuaVeNhuCuVanLuuLaiDuoc() async {
        let api = FakeSettingsService()
        let vm = makeQuiet(api)
        await runPending()
        vm.edit { var c = $0; c.start = "22:00"; return c }
        api.lost = true
        api.error = APIError(kind: .timeout)
        await vm.save()
        await runPending()
        #expect(vm.state.error == .unknown)
        #expect(vm.state.draft?.start == "22:00")
        vm.edit { var c = $0; c.start = "21:30"; return c }
        #expect(vm.state.error == nil)
        #expect(vm.state.dirty)
        api.error = nil
        await vm.save()
        await runPending()
        #expect(api.quiet.start == "21:30")
        #expect(!vm.state.dirty)
    }

    @Test func serverTuChoiThiGiuNoiDung() async {
        let api = FakeSettingsService()
        let vm = makeDunning(api)
        await runPending()
        vm.setEnabled(false)
        api.error = apiError(422, "VALIDATION_FAILED")
        await vm.save()
        await runPending()
        #expect(vm.state.error == .failed)
        #expect(!vm.state.unsure)
        #expect(vm.state.draft?.enabled == false)
        #expect(vm.state.saved?.enabled == true)
    }

    @Test func xemTruocMocSauKhongBiMocTruocVeMuonDeLen() async {
        let api = FakeSettingsService()
        let vm = DunningPreviewModel { try await api.dunningPreview(offsetDays: $0) }
        let slow = AsyncGate()
        api.gate = slow
        vm.open(3)
        await runPending()
        api.gate = nil
        vm.open(7)
        await runPending()
        await slow.open()
        await runPending()
        #expect(vm.preview == PreviewState(offset: 7, body: DunningPreviewDTO(title: "DayHoc nhắc học phí", body: "mốc 7")))
        api.error = APIError(kind: .offline)
        vm.open(0)
        await runPending()
        #expect(vm.preview?.failed == true)
        vm.close()
        #expect(vm.preview == nil)
    }
}
