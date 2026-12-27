import Foundation
import os
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `OnboardingRulesTest`, `OnboardingViewModelTest` bên Android.
struct OnboardingRulesTests {
    @Test func normalizesPhone() {
        #expect(normalizePhone("0912 345 678") == "0912345678")
        #expect(normalizePhone("+84 912 345 678") == "0912345678")
        #expect(normalizePhone("0084912345678") == "0912345678")
        #expect(normalizePhone("84912345678") == "0912345678")
        #expect(normalizePhone("+65 9123 4567") == "+6591234567")
        #expect(normalizePhone("không có số") == nil)
        #expect(isValidPhone("0912345678"))
        #expect(!isValidPhone("0912"))
    }

    @Test func parsesMoney() {
        #expect(parseVnd("150.000 đ") == 150_000)
        #expect(parseVnd("") == nil)
        #expect(parseVnd("1234567890123") == nil)
    }

    @Test func laterRowOverlappingSameDayIsFlagged() {
        let rows = [
            ScheduleRow(id: 0, weekday: 1, start: "17:30", duration: 90),
            ScheduleRow(id: 1, weekday: 3, start: "17:30", duration: 90),
            ScheduleRow(id: 2, weekday: 1, start: "18:30", duration: 60),
        ]
        #expect(findOverlap(rows)?.index == 2)
        #expect(findOverlap(rows)?.other == rows[0])
        #expect(!rowsValid(rows))
        // Nối tiếp nhau (17:30–19:00 rồi 19:00) không tính là chồng.
        #expect(rowsValid([
            ScheduleRow(id: 0, weekday: 1, start: "17:30", duration: 90),
            ScheduleRow(id: 1, weekday: 1, start: "19:00", duration: 60),
        ]))
        #expect(!rowsValid([ScheduleRow(id: 0, weekday: nil)]))
        #expect(!rowsValid([ScheduleRow(id: 0, weekday: 2, start: "23:30", duration: 60)]))
    }

    @Test func firstSessionIsNearestDayEarliestTime() throws {
        // 26/11/2026 là thứ Năm.
        let today = try #require(parseIsoDate("2026-11-26"))
        let rules = [
            RuleDTO(weekday: 1, startTime: "17:30", durationMin: 90),
            RuleDTO(weekday: 6, startTime: "19:00", durationMin: 60),
            RuleDTO(weekday: 6, startTime: "08:00", durationMin: 90),
        ]
        let first = try #require(firstSession(rules, start: today, today: today))
        #expect(isoDate(first.date) == "2026-11-28")
        #expect(first.rule == rules[2])
        let monday = try #require(parseIsoDate("2026-12-07"))
        let later = try #require(firstSession(rules, start: monday, today: today))
        #expect(isoDate(later.date) == "2026-12-07")
        #expect(later.rule == rules[0])
    }

    @Test func comparesMinimumVersion() {
        #expect(isVersionBelow("0.1.0", "0.2.0"))
        #expect(isVersionBelow("1.9.9", "1.10.0"))
        #expect(!isVersionBelow("1.2.0", "1.2.0"))
        #expect(!isVersionBelow("1.2.0-beta+12", "1.1.9"))
    }

    @Test func earliestJoinOnlyWhenServerMessageMatches() {
        #expect(earliestJoin("Tháng 12 đã gửi hóa đơn. Chọn từ 01/01.", today: "2026-12-27") == "2027-01-01")
        #expect(earliestJoin("Tháng 11 đã gửi hóa đơn. Chọn từ 01/12.", today: "2026-11-30") == "2026-12-01")
        // Máy đã sang tháng khác, ngày lệch, hoặc câu khác: không đoán.
        #expect(earliestJoin("Tháng 12 đã gửi hóa đơn. Chọn từ 01/01.", today: "2027-01-01") == nil)
        #expect(earliestJoin("Tháng 12 đã gửi hóa đơn. Chọn từ 01/02.", today: "2026-12-27") == nil)
        #expect(earliestJoin("Tổng hóa đơn tháng 12 vượt giới hạn cho phép.", today: "2026-12-27") == nil)
    }
}

@MainActor
struct OnboardingModelTests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))
    private let fees = PendingFeeStore(defaults: UserDefaults(suiteName: UUID().uuidString)!)
    private let today = parseIsoDate("2026-11-23")!
    private static let oneClass = [#"{"id":"c1","name":"Toán 9A","startDate":"2026-11-23"}"#]

    private func makeModel(_ server: MockServer) -> OnboardingModel {
        let today = today
        return OnboardingModel(api: OnboardingAPI(api: server.makeClient(tokenStore: store)), plan: testPlanClient(), pendingFee: fees) { today }
    }

    @Test func unsavedOnlyWhenTypedOrScheduleChanged() async {
        let model = makeModel(FakeBackend(current: "create_class").server())
        await model.load()
        #expect(!model.hasInput)
        model.classForm.name = "Toán"
        #expect(model.hasInput)

        let schedule = makeModel(FakeBackend(current: "set_schedule", classes: Self.oneClass).server())
        await schedule.load()
        #expect(schedule.classItem != nil)
        #expect(!schedule.hasInput)
        schedule.rows[0].weekday = 2
        #expect(schedule.hasInput)
    }

    @Test func startStepAppliesOnlyToFirstLoad() async throws {
        let server = FakeBackend(current: "add_students").server()
        let model = OnboardingModel(
            api: OnboardingAPI(api: server.makeClient(tokenStore: store)), plan: testPlanClient(), pendingFee: fees, startStep: .setSchedule
        ) { today }
        await model.load()
        #expect(model.step == .setSchedule)
        await model.load()
        #expect(model.step == .addStudents)
    }

    @Test func feeFieldTakesPastedAmountAndRefusesOverMax() {
        let model = makeModel(FakeBackend(current: "create_class").server())
        model.setAmount("500.000,00")
        #expect(model.classForm.amount == "500000")
        for tooMuch in ["1000000001", "10000000000", String(repeating: "9", count: 30)] {
            model.setAmount(tooMuch)
            #expect(model.classForm.amount == "500000")
        }
        model.setAmount("1.000.000.000")
        #expect(model.classForm.amount == "1000000000")
    }

    @Test func retryAfterServerErrorReusesClassIdAndKey() async throws {
        let attempts = OSAllocatedUnfairLock(initialState: 0)
        let server = FakeBackend(current: "create_class").server { request in
            guard request.url?.path == "/v1/classes", request.httpMethod == "POST" else { return nil }
            return attempts.withLock { n in
                n += 1
                return n == 1 ? .error(503, "SERVICE_UNAVAILABLE") : Stub(status: 201, json: #"{"id":"c1","name":"Toán 9A","startDate":"2026-11-23"}"#)
            }
        }
        let model = makeModel(server)
        await model.load()
        model.classForm = ClassForm(name: " Toán 9A ", subject: "Toán", grade: 9, feeType: FeeTypes.perSession, amount: "150000")

        await model.createClass()
        #expect(model.message != nil)
        #expect(model.step == .createClass)
        await model.createClass()

        let creates = server.requests.filter { $0.url?.path == "/v1/classes" && $0.httpMethod == "POST" }
        try #require(creates.count == 2)
        #expect(creates[0].value(forHTTPHeaderField: "Idempotency-Key") == creates[1].value(forHTTPHeaderField: "Idempotency-Key"))
        let first = creates[0].jsonObject, second = creates[1].jsonObject
        #expect(first["id"] as? String == second["id"] as? String)
        #expect(second["name"] as? String == "Toán 9A")
        #expect(second["mode"] as? String == "offline")
        #expect(second["startDate"] as? String == "2026-11-23")
        let patches = server.requests.filter { $0.httpMethod == "PATCH" && ($0.url?.path ?? "").hasPrefix("/v1/classes/") }
        let fee = try #require(patches.first)
        let feeBody = fee.jsonObject
        #expect(feeBody["feeType"] as? String == "per_session")
        #expect(feeBody["feeAmount"] as? Int == 150_000)
        #expect(model.step == .addStudents)
        // PATCH /onboarding/steps bắt buộc Idempotency-Key.
        let stepRequest = try #require(server.requests(to: "onboarding/steps/create_class").first)
        #expect(stepRequest.value(forHTTPHeaderField: "Idempotency-Key") != nil)
    }

    @Test func lostResponseThenEditedFormDoesNotCreateSecondClass() async throws {
        let attempts = OSAllocatedUnfairLock(initialState: 0)
        // Lần 1 server đã tạo lớp nhưng mất phản hồi (503); lần 2 cùng id, body khác → CONFLICT_STALE.
        let server = FakeBackend(current: "create_class").server { request in
            guard request.url?.path == "/v1/classes", request.httpMethod == "POST" else { return nil }
            return attempts.withLock { n in
                n += 1
                return n == 1 ? .error(503, "SERVICE_UNAVAILABLE") : .error(409, "CONFLICT_STALE")
            }
        }
        let model = makeModel(server)
        await model.load()
        model.classForm = ClassForm(name: "Toán 9A", subject: "Toán", grade: 9, feeType: FeeTypes.perSession, amount: "150000")
        await model.createClass()
        model.classForm.name = "Toán 9B"
        await model.createClass()

        let creates = server.requests.filter { $0.url?.path == "/v1/classes" && $0.httpMethod == "POST" }
        try #require(creates.count == 2)
        let firstId = creates[0].jsonObject["id"] as? String
        #expect(firstId == creates[1].jsonObject["id"] as? String)
        let patches = server.requests.filter { $0.httpMethod == "PATCH" && ($0.url?.path ?? "").hasPrefix("/v1/classes/") }
        #expect(patches.map { $0.url?.lastPathComponent } == [firstId])
        #expect(model.step == .addStudents)
    }

    @Test func enrollmentOverPlanOpensDialogAndFreesForm() async {
        let server = FakeBackend(current: "add_students", classes: Self.oneClass).server { request in
            request.url?.path == "/v1/classes/c1/enrollments" ? .error(402, "PLAN_LIMIT_EXCEEDED") : nil
        }
        let model = makeModel(server)
        await model.load()

        model.adder.name = "Nguyễn Văn Nam"
        await model.adder.add(guardian: "Phụ huynh của Nguyễn Văn Nam")

        #expect(model.gate.dialog?.limit.kind == .student)
        #expect(model.message == nil)
        #expect(!model.adder.enrollFailed)
        #expect(!model.adder.busy)
        #expect(model.adder.added.isEmpty)
    }

    @Test func readOnlyClassEnrollmentShowsReadOnlyMessage() async {
        let server = FakeBackend(current: nil).server { request in
            request.url?.path == "/v1/classes/c7/enrollments" ? .error(402, "READONLY_PLAN_LIMIT") : nil
        }
        let adder = StudentAdder(api: OnboardingAPI(api: server.makeClient(tokenStore: store)))
        adder.classId = { "c7" }
        var messages: [String] = []
        adder.onMessage = { messages.append($0) }

        adder.name = "Lê Chi"
        await adder.add(guardian: "Phụ huynh của Lê Chi")

        #expect(messages == [String(localized: "classSettings.readOnly")])
        #expect(!adder.enrollFailed)
        #expect(!adder.busy)
        #expect(adder.added.isEmpty)
    }

    @Test func reopeningWithExistingClassOnlyRecordsStep() async {
        let server = FakeBackend(current: "create_class", classes: Self.oneClass).server()
        let model = makeModel(server)
        await model.load()

        let creates = server.requests.filter { $0.url?.path == "/v1/classes" && $0.httpMethod == "POST" }
        let recorded = server.requests(to: "onboarding/steps/create_class")
        #expect(creates.isEmpty)
        #expect(recorded.count == 1)
    }

    @Test func courseFeeWaitsForScheduleThenIsSaved() async throws {
        let server = FakeBackend(current: "set_schedule", classes: Self.oneClass).server()
        fees.set(classId: "c1", amount: 3_000_000)
        let model = makeModel(server)
        await model.load()

        // Mặc định một hàng "T2 · 17:30 · 90 phút".
        #expect(model.rows.map(\.weekday) == [1])
        await model.saveSchedule()

        let rulesRequest = try #require(server.requests(to: "classes/c1/schedule-rules").first)
        let rules = rulesRequest.jsonObject
        #expect((rules["rules"] as? [[String: Any]])?.first?["startTime"] as? String == "17:30")
        let feePatches = server.requests(to: "classes/c1").filter { $0.httpMethod == "PATCH" }
        let fee = try #require(feePatches.first).jsonObject
        #expect(fee["feeType"] as? String == "course")
        #expect(fee["feeAmount"] as? Int == 3_000_000)
        #expect(fees.get(classId: "c1") == nil)
        #expect(model.finished)
    }

    /// [T06a] Nhập thủ công: không qua onboarding, ghi danh thẳng vào lớp đang mở.
    @Test func adderOutsideOnboardingEnrollsIntoGivenClass() async throws {
        let server = FakeBackend(current: nil).server()
        let adder = StudentAdder(api: OnboardingAPI(api: server.makeClient(tokenStore: store)))
        adder.classId = { "c7" }

        adder.name = "Lê Chi"
        await adder.add(guardian: "Phụ huynh của Lê Chi")

        #expect(server.requests(to: "classes/c7/enrollments").count == 1)
        #expect(adder.added == [AddedStudent(name: "Nguyễn Văn Nam", phone: nil)])
        #expect(adder.idle)
    }

    /// [T06a] Từ danh bạ: nháp chuẩn hóa số, bỏ trùng; lưu lần lượt, dừng ở em trùng tên rồi chạy tiếp được.
    @Test func contactDraftsSaveInTurnAndPauseOnDuplicate() async throws {
        let duplicate = OSAllocatedUnfairLock(initialState: true)
        let server = FakeBackend(current: nil).server { request in
            guard request.url?.path == "/v1/students", request.httpMethod == "POST",
                  duplicate.withLock({ $0 }) else { return nil }
            return .error(409, "STUDENT_POSSIBLE_DUPLICATE")
        }
        let adder = StudentAdder(api: OnboardingAPI(api: server.makeClient(tokenStore: store)))
        adder.classId = { "c7" }
        let gate = PlanGate(client: testPlanClient())
        adder.gate = gate
        let model = AddStudentModel(adder: adder, gate: gate)
        model.addDrafts([contact("Lê Chi", "+84 912 345 678"), contact("Lê Chi", "0912345678"), contact("  "), contact("Trần Bình")])
        #expect(model.drafts.map(\.name) == ["Lê Chi", "Trần Bình"])
        #expect(model.drafts.first?.phone == "0912345678")

        await model.saveAll { "Phụ huynh của \($0)" }
        #expect(adder.name == "Lê Chi")
        #expect(model.drafts.map(\.name) == ["Trần Bình"])
        #expect(!model.savingAll)

        duplicate.withLock { $0 = false }
        adder.duplicates = nil
        await model.saveAll { "Phụ huynh của \($0)" }
        #expect(adder.added.count == 2)
        #expect(server.requests(to: "classes/c7/enrollments").count == 2)
        #expect(model.drafts.isEmpty)
    }

    // MARK: [T06a] Từ danh bạ — lọc trùng, thứ tự và nguồn

    private func addStudentModel(_ server: MockServer) -> (StudentAdder, AddStudentModel) {
        let adder = StudentAdder(api: OnboardingAPI(api: server.makeClient(tokenStore: store)))
        adder.classId = { "c7" }
        let gate = PlanGate(client: testPlanClient())
        adder.gate = gate
        return (adder, AddStudentModel(adder: adder, gate: gate))
    }

    /// Android: `lien he thanh nhap, so duoc chuan hoa, so nuoc ngoai giu nguyen`.
    @Test func contactDraftsNormalizePhonesAndKeepForeign() {
        let (_, model) = addStudentModel(FakeBackend(current: nil).server())
        model.addDrafts([contact("Lê Chi", "+84 912 345 678"), contact("Trần Bình"), contact("Phạm Dũng", "gọi sau"), contact("Vũ An", "+65 9123 4567")])
        #expect(model.drafts.map(\.name) == ["Lê Chi", "Trần Bình", "Phạm Dũng", "Vũ An"])
        #expect(model.drafts.map(\.phone) == ["0912345678", nil, nil, "+6591234567"])
    }

    /// Android: `lan chon sau nam tren cung, nhap cu con nguyen`.
    @Test func laterBatchGoesOnTopAndKeepsEdits() {
        let (_, model) = addStudentModel(FakeBackend(current: nil).server())
        model.addDrafts([contact("Lê Chi", "0912345678")])
        model.drafts[0].name = "Chi (em)"
        model.addDrafts([contact("Trần Bình", "0987654321"), contact("Phạm Dũng", "0900000001")])
        #expect(model.drafts.map(\.name) == ["Trần Bình", "Phạm Dũng", "Chi (em)"])
    }

    /// Android: `chon lai lien he cu thi bao, so theo ten va so goc du da sua ten` và `trung so khac ten thi giu ca hai`.
    @Test func rePickingKnownContactReportsButSamePhoneDifferentNameKeepsBoth() {
        let (_, model) = addStudentModel(FakeBackend(current: nil).server())
        var messages: [String] = []
        model.onMessage = { messages.append($0) }
        model.addDrafts([contact("Mẹ Chi", "0912345678"), contact("Trần Bình")])
        model.drafts[0].name = "Lê Chi"

        model.addDrafts([contact("Mẹ Chi", "+84912345678")])
        #expect(messages == [String(localized: "contacts.alreadyOne \("Mẹ Chi")")])

        model.addDrafts([contact("Mẹ Chi", "0912345678"), contact("Trần Bình"), contact("Vũ An")])
        #expect(messages.last == String(localized: "contacts.alreadyMany \(2)"))
        #expect(model.drafts.map(\.name) == ["Vũ An", "Lê Chi", "Trần Bình"])

        model.addDrafts([contact("Lê An", "0912345678")])
        #expect(model.drafts.map(\.name) == ["Lê An", "Vũ An", "Lê Chi", "Trần Bình"])
    }

    /// Android: `em tu danh ba dung o form thi van la luu, sua xong luu tiep`.
    @Test func contactStudentWithBadNumberStopsInFormThenSaves() async {
        let (adder, model) = addStudentModel(FakeBackend(current: nil).server())
        model.addDrafts([contact("Lê Chi", "123")])
        await model.saveAll { "Phụ huynh của \($0)" }
        #expect(model.drafts.isEmpty)
        #expect(model.fromContacts)
        #expect(model.pendingCount == 1)
        #expect(adder.phoneError)
        #expect(!model.savingAll)

        // Xóa tên để gõ lại: chưa có tên thì báo lỗi, không mất số.
        adder.name = ""
        await model.saveAll { "Phụ huynh của \($0)" }
        #expect(adder.nameError)
        #expect(adder.phone == "123")

        adder.name = "Lê Chi"
        adder.phone = "0912345678"
        await model.saveAll { "Phụ huynh của \($0)" }
        // Máy chủ giả luôn trả tên mẫu: đếm số em đã thêm.
        #expect(adder.added.count == 1)
        #expect(!model.fromContacts)
    }

    /// Android: `nhan ra em da them va em dang o form, bo nhap roi thi chon lai duoc`.
    @Test func knowsAddedAndFormContactsAndRemovedDraftCanBePickedAgain() async {
        let (adder, model) = addStudentModel(FakeBackend(current: nil).server())
        var messages: [String] = []
        model.onMessage = { messages.append($0) }
        model.addDrafts([contact("Lê Chi", "0912345678"), contact("Trần Bình", "123")])
        await model.saveAll { $0 }
        #expect(adder.name == "Trần Bình")

        model.addDrafts([contact("Lê Chi", "0912345678"), contact("Trần Bình", "123")])
        #expect(messages.last == String(localized: "contacts.alreadyMany \(2)"))
        #expect(model.drafts.isEmpty)

        // Xóa hết ô trong form = bỏ em đó.
        adder.name = ""
        adder.phone = ""
        model.addDrafts([contact("Trần Bình", "123")])
        #expect(model.drafts.map(\.name) == ["Trần Bình"])
        model.removeDraft(model.drafts[0].id)
        model.addDrafts([contact("Trần Bình", "123")])
        #expect(model.drafts.map(\.name) == ["Trần Bình"])
    }

    /// Android: `xoa ten em khong co so thi bo nguon, luu tay xong van chon lai duoc`.
    @Test func clearingContactWithoutPhoneDropsItsSource() async {
        let offline = OSAllocatedUnfairLock(initialState: true)
        let server = FakeBackend(current: nil).server { request in
            guard request.url?.path == "/v1/students", offline.withLock({ $0 }) else { return nil }
            return Stub(failure: URLError(.notConnectedToInternet))
        }
        let (adder, model) = addStudentModel(server)
        model.addDrafts([contact("Tên từ danh bạ")])
        await model.saveAll { $0 }
        #expect(model.fromContacts)

        adder.name = "  "
        #expect(model.formSource == nil)
        #expect(!model.fromContacts)
        offline.withLock { $0 = false }
        adder.name = "Học sinh nhập tay"
        await adder.add(guardian: "Phụ huynh")
        #expect(model.addedSources.isEmpty)

        model.addDrafts([contact("Tên từ danh bạ")])
        #expect(model.drafts.map(\.name) == ["Tên từ danh bạ"])
    }

    /// Em từ danh bạ đang ở form, thêm bằng nút "Thêm học sinh" (không qua "Lưu") thì cũng tính là đã thêm.
    @Test func contactStudentAddedByFormButtonLeavesTheForm() async {
        let (adder, model) = addStudentModel(FakeBackend(current: nil).server())
        model.addDrafts([contact("Lê Chi", "123")])
        await model.saveAll { $0 }
        adder.phone = "0912345678"
        await adder.add(guardian: "Phụ huynh")

        #expect(model.addedSources == [ContactSource(name: "Lê Chi", phone: "123")])
        #expect(!model.fromContacts)
        #expect(model.pendingCount == 0)
    }

    /// Android: `nhap khong co so bi xoa ten truoc khi luu van dung o form`.
    @Test func draftRenamedToBlankStaysInFormOnEverySave() async {
        let server = FakeBackend(current: nil).server()
        let (adder, model) = addStudentModel(server)
        model.addDrafts([contact("Tên từ danh bạ"), contact("Học sinh tiếp theo")])
        model.renameDraft(model.drafts[0].id, "")

        await model.saveAll { $0 }
        await model.saveAll { $0 }

        #expect(adder.nameError)
        #expect(model.formSource == ContactSource(name: "Tên từ danh bạ", phone: nil))
        #expect(model.pendingCount == 2)
        #expect(model.drafts.map(\.name) == ["Học sinh tiếp theo"])
        #expect(model.saveStops == 2)
        #expect(server.requests(to: "students").isEmpty)
    }

    /// Android: `chi go so ma chua go ten thi luu nhap khong de len so do`.
    @Test func typedPhoneWithoutNameIsNotOverwrittenByDrafts() async {
        let (adder, model) = addStudentModel(FakeBackend(current: nil).server())
        adder.phone = "0987654321"
        model.addDrafts([contact("Lê Chi")])
        await model.saveAll { $0 }
        #expect(adder.phone == "0987654321")
        #expect(adder.nameError)
        #expect(model.drafts.map(\.name) == ["Lê Chi"])
    }

    /// Android: `mot nguoi nhieu so thi mot nhap, lay so dau va dem so khac nhau`.
    @Test func onePersonWithManyPhonesIsOneDraft() {
        let (_, model) = addStudentModel(FakeBackend(current: nil).server())
        model.addDrafts([contact("Lê Chi", "0912345678", "+84 912 345 678", "0987654321")])
        #expect(model.drafts.map(\.phone) == ["0912345678"])
        #expect(model.drafts.map(\.phoneCount) == [2])
    }

    /// Android: `doc loi hoac rong thi bao, nhap cu con nguyen`.
    @Test func emptySelectionReportsAndKeepsDrafts() {
        let (_, model) = addStudentModel(FakeBackend(current: nil).server())
        var messages: [String] = []
        model.onMessage = { messages.append($0) }
        model.addDrafts([contact("Lê Chi")])
        model.addDrafts([])
        model.addDrafts([contact("  ", "0912345678")])
        #expect(messages == Array(repeating: String(localized: "contacts.readFailed"), count: 2))
        #expect(model.drafts.map(\.name) == ["Lê Chi"])
    }

    /// Android: `vuot 200 em chi nhan toi tran ke ca em o form, bo mot em thi chon tiep`.
    @Test func pendingStudentsAreCappedAt200() {
        let (adder, model) = addStudentModel(FakeBackend(current: nil).server())
        var messages: [String] = []
        model.onMessage = { messages.append($0) }
        let limit = String(localized: "contacts.pendingLimit")
        adder.name = "Học sinh nhập tay"
        let batch = (0..<198).map { contact("Học sinh \($0)") }
        model.addDrafts(batch)
        #expect(model.canPickMore())
        model.addDrafts([batch[0], contact("Vừa đủ"), contact("Vượt trần")])
        #expect(model.pendingCount == 200)
        #expect(model.drafts.map(\.name) == ["Vừa đủ"] + batch.map(\.name))
        #expect(messages == [limit])

        #expect(!model.canPickMore())
        model.addDrafts([contact("Vượt trần")])
        #expect(model.pendingCount == 200)
        #expect(messages == [limit, limit, limit])

        model.removeDraft(model.drafts[0].id)
        #expect(model.canPickMore())
        model.addDrafts([contact("Vừa đủ lần nữa")])
        #expect(model.drafts.first?.name == "Vừa đủ lần nữa")
        #expect(messages.count == 3)
    }

    // MARK: Id hồ sơ khi chưa rõ kết quả

    /// Máy chủ giả trả `stub` cho `POST /students`; `nil` thì tạo được.
    private func studentServer(_ stub: OSAllocatedUnfairLock<Stub?>) -> MockServer {
        FakeBackend(current: nil).server { request in
            request.url?.path == "/v1/students" ? stub.withLock { $0 } : nil
        }
    }

    private func createBodies(_ server: MockServer) -> [[String: Any]] { server.requests(to: "students").map(\.jsonObject) }

    private static let timeout = Stub(failure: URLError(.timedOut))

    /// Android: `timeout roi sua cach viet va xac nhan them moi van dung cung id`.
    @Test func respellingAfterTimeoutKeepsTheSameStudentId() async {
        let stub = OSAllocatedUnfairLock<Stub?>(initialState: Self.timeout)
        let server = studentServer(stub)
        let (adder, _) = addStudentModel(server)
        adder.name = "Học sinh mẫu"
        adder.phone = "+12025550100"
        await adder.add(guardian: "Phụ huynh")

        adder.name = "  Học sinh mẫu "
        adder.phone = "001 (202) 555-0100"
        stub.withLock { $0 = Stub(status: 409, json: #"{"code":"STUDENT_POSSIBLE_DUPLICATE","message":"","requestId":"t","details":{"candidates":[{"id":"ho-so-khac","fullName":"Học sinh mẫu"}]}}"#) }
        await adder.add(guardian: "Phụ huynh")
        #expect(adder.duplicates?.map(\.id) == ["ho-so-khac"])

        stub.withLock { $0 = .error(409, "CONFLICT_STALE") }
        await adder.confirmNew()
        let ids = createBodies(server).compactMap { $0["id"] as? String }
        #expect(ids.count >= 3 && Set(ids).count == 1)
        #expect(server.requests(to: "classes/c7/enrollments").map { $0.jsonObject["studentId"] as? String } == [ids.first])
    }

    /// Android: `mat phan hoi tao ho so thi dung lai dung id trong danh sach trung`.
    @Test func duplicateListContainingOwnIdMeansAlreadyCreated() async throws {
        let stub = OSAllocatedUnfairLock<Stub?>(initialState: Self.timeout)
        let server = studentServer(stub)
        let (adder, _) = addStudentModel(server)
        adder.name = "Học sinh mẫu"
        await adder.add(guardian: "Phụ huynh")
        let sent = try #require(createBodies(server).first?["id"] as? String)

        stub.withLock { $0 = Stub(status: 409, json: #"{"code":"STUDENT_POSSIBLE_DUPLICATE","message":"","requestId":"t","details":{"candidates":[{"id":"\#(sent)","fullName":"Học sinh mẫu"}]}}"#) }
        await adder.add(guardian: "Phụ huynh")

        #expect(adder.duplicates == nil)
        #expect(server.requests(to: "classes/c7/enrollments").map { $0.jsonObject["studentId"] as? String } == [sent])
    }

    /// Android: `sua ten hoac so xoa id da luu ke ca khi go lai nhu cu` và `tao em A het gio … doi sang em B thi tao id moi`.
    @Test func editingNameOrPhoneDropsTheStudentIdEvenWhenTypedBack() async {
        let edits: [(StudentAdder) -> Void] = [
            { $0.name = "Học sinh khác"; $0.name = "Học sinh mẫu" },
            { $0.phone = "+12025550101"; $0.phone = "+12025550100" },
            { $0.name = "Học sinh B"; $0.phone = "+12025550101" },
        ]
        for edit in edits {
            let stub = OSAllocatedUnfairLock<Stub?>(initialState: Self.timeout)
            let server = studentServer(stub)
            let (adder, _) = addStudentModel(server)
            adder.name = "Học sinh mẫu"
            adder.phone = "+12025550100"
            await adder.add(guardian: "Phụ huynh")
            let before = createBodies(server).compactMap { $0["id"] as? String }
            edit(adder)
            stub.withLock { $0 = nil }
            await adder.add(guardian: "Phụ huynh")
            let after = createBodies(server).compactMap { $0["id"] as? String }
            #expect(!before.isEmpty && !after.isEmpty && !before.contains(after.last ?? ""))
        }
    }

    @Test func addedStudentIsEnrolledWithNormalizedPhone() async throws {
        let server = FakeBackend(current: "add_students", classes: Self.oneClass).server()
        let model = makeModel(server)
        await model.load()

        model.adder.name = "Nguyễn Văn Nam"
        model.adder.phone = "+84 912 345 678"
        await model.adder.add(guardian: "Phụ huynh của Nguyễn Văn Nam")

        let posts = server.requests(to: "students").filter { $0.httpMethod == "POST" }
        let create = try #require(posts.first).jsonObject
        let guardian = (create["guardians"] as? [[String: Any]])?.first
        #expect(guardian?["phone"] as? String == "0912345678")
        #expect(guardian?["fullName"] as? String == "Phụ huynh của Nguyễn Văn Nam")
        let enrollRequest = try #require(server.requests(to: "classes/c1/enrollments").first)
        let enroll = enrollRequest.jsonObject
        #expect(enroll["studentId"] as? String == "s1")
        #expect(model.adder.added == [AddedStudent(name: "Nguyễn Văn Nam", phone: "0912345678")])
        #expect(model.adder.name.isEmpty)

        await model.finishStudents()
        #expect(model.step == .setSchedule)
    }

    @Test func possibleDuplicateLetsPickExistingProfile() async throws {
        let server = FakeBackend(current: "add_students", classes: Self.oneClass).server { request in
            guard request.url?.path == "/v1/students", request.httpMethod == "POST" else { return nil }
            return Stub(
                status: 422,
                json: #"{"code":"STUDENT_POSSIBLE_DUPLICATE","message":"","requestId":"t","details":{"candidates":[{"id":"s9","fullName":"Nguyễn Văn Nam"}]}}"#
            )
        }
        let model = makeModel(server)
        await model.load()

        model.adder.name = "Nguyễn Văn Nam"
        await model.adder.add(guardian: "Phụ huynh của Nguyễn Văn Nam")

        let candidate = StudentCandidate(id: "s9", fullName: "Nguyễn Văn Nam", dob: nil, school: nil)
        #expect(model.adder.duplicates == [candidate])
        #expect(!model.adder.busy)

        await model.adder.pickExisting(candidate)

        let enroll = try #require(server.requests(to: "classes/c1/enrollments").first)
        #expect(enroll.jsonObject["studentId"] as? String == "s9")
        #expect(model.adder.added == [AddedStudent(name: "Nguyễn Văn Nam", phone: nil)])
        #expect(model.adder.duplicates == nil)
    }

    @Test func stepFailureKeepsDataAndAllowsRetry() async throws {
        let attempts = OSAllocatedUnfairLock(initialState: 0)
        let server = FakeBackend(current: "create_class").server { request in
            guard request.url?.path == "/v1/onboarding/steps/create_class", request.httpMethod == "PATCH" else { return nil }
            return attempts.withLock { n in
                n += 1
                return n == 1 ? .error(503, "SERVICE_UNAVAILABLE") : nil
            }
        }
        let model = makeModel(server)
        await model.load()
        model.classForm = ClassForm(name: "Toán 9A", subject: "Toán", grade: 9, feeType: FeeTypes.perSession, amount: "150000")

        await model.createClass()

        let creates = server.requests(to: "classes").filter { $0.httpMethod == "POST" }
        #expect(creates.count == 1)
        #expect(model.recordFailed)
        #expect(!model.saving)
        #expect(model.step == .createClass)

        await model.retryRecord()

        #expect(!model.recordFailed)
        #expect(model.step == .addStudents)
    }

    @Test func skippingStudentStepRecordsSkipped() async throws {
        let server = FakeBackend(current: "add_students", classes: Self.oneClass).server()
        let model = makeModel(server)
        await model.load()

        #expect(model.step == .addStudents)
        await model.skip()

        let skipped = server.requests(to: "onboarding/steps/add_students").filter { $0.httpMethod == "PATCH" }
        #expect(skipped.count == 1)
        #expect(skipped.first?.jsonObject["status"] as? String == "skipped")
        #expect(model.step == .setSchedule)
    }

    @Test func reopeningWithMultipleClassesAsksWhichClass() async throws {
        let classes = [Self.oneClass[0], #"{"id":"c2","name":"Toán 9B","startDate":"2026-11-23"}"#]
        let server = FakeBackend(current: "set_schedule", classes: classes).server()
        let model = makeModel(server)
        await model.load()

        #expect(model.classChoices.map(\.id) == ["c1", "c2"])
        #expect(!model.stepLoading)
        #expect(model.classItem == nil)

        await model.chooseClass(ClassDTO(id: "c2", name: "Toán 9B", startDate: "2026-11-23"))

        #expect(model.classItem?.id == "c2")
        #expect(model.classChoices.isEmpty)
    }

    @Test func noClassShowsMessageWhenNoneExists() async throws {
        let server = FakeBackend(current: "add_students").server()
        let model = makeModel(server)
        await model.load()

        #expect(model.noClass)
        #expect(model.classItem == nil)
    }

    /// Cùng ca với `lop tieu hoc thi hoi Thong tu 29 roi moi sang buoc 2` bên Android.
    @Test func primaryAcademicClassAsksTt29BeforeStepTwo() async {
        let warningClass = #"{"id":"c1","name":"Toán 4","startDate":"2026-11-23","warnings":[{"code":"TT29_PRIMARY_ACADEMIC","acknowledged":false}]}"#
        var backend = FakeBackend(current: "create_class")
        backend.classJson = warningClass
        let model = makeModel(backend.server())
        await model.load()
        model.classForm = ClassForm(name: "Toán 4", subject: "Toán", grade: 4, feeType: FeeTypes.perSession, amount: "150000")

        await model.createClass()
        #expect(model.warning.prompt?.className == "Toán 4")
        #expect(model.step == .createClass)
        model.warning.acknowledge()
        await until { model.step == .addStudents }
        #expect(model.step == .addStudents)
        #expect(model.editClass == nil)
    }

    /// Cùng ca với `sua lop o hop Thong tu 29 thi mo man sua va van sang buoc 2` bên Android.
    @Test func editFromTt29OpensEditScreenAndStillProceeds() async {
        let id = OSAllocatedUnfairLock(initialState: "")
        let name = OSAllocatedUnfairLock(initialState: "Toán 4")
        let server = FakeBackend(current: "create_class").server { request in
            let path = request.url?.path ?? ""
            if request.httpMethod == "POST", path == "/v1/classes" {
                return Stub(status: 201, json: #"{"id":"\#(id.withLock { $0 })","name":"Toán 4","startDate":"2026-11-23","warnings":[{"code":"TT29_PRIMARY_ACADEMIC","acknowledged":false}]}"#)
            }
            if request.httpMethod == "PATCH", path.hasPrefix("/v1/classes/") {
                return Stub(status: 200, json: #"{"id":"\#(id.withLock { $0 })","name":"Toán 4","startDate":"2026-11-23","warnings":[{"code":"TT29_PRIMARY_ACADEMIC","acknowledged":false}]}"#)
            }
            if request.httpMethod == "GET", path == "/v1/classes" {
                return Stub(status: 200, json: #"{"items":[{"id":"\#(id.withLock { $0 })","name":"\#(name.withLock { $0 })","startDate":"2026-11-23"}]}"#)
            }
            return nil
        }
        let model = makeModel(server)
        await model.load()
        model.classForm = ClassForm(name: "Toán 4", subject: "Toán", grade: 4, feeType: FeeTypes.perSession, amount: "150000")

        await model.createClass()
        model.warning.answer(.edit)
        await until { model.step == .addStudents && !model.saving && !model.stepLoading }
        #expect(model.step == .addStudents)
        #expect(model.editClass == model.classItem?.id)
        let createdId = model.classItem?.id ?? ""
        id.withLock { $0 = createdId }
        model.editClassShown()
        name.withLock { $0 = "Vẽ 4" }
        model.shown()
        await until { model.classItem?.name == "Vẽ 4" }
        #expect(model.classItem?.name == "Vẽ 4")
    }

    /// Máy chủ giả trả lời ngoài luồng chính nên đếm lượt `yield` không đủ; quá 5 giây thì thôi, `#expect` sau đó báo đỏ.
    private func until(_ done: () -> Bool) async {
        let end = ContinuousClock.now + .seconds(5)
        while !done(), ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(5)) }
    }
}

/// Chọn ngày vào lớp khi tháng này đã gửi hóa đơn: cùng ca với `AddStudentViewModelTest` (phần mới) bên Android.
@MainActor
struct StudentAdderJoinTests {
    private let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))
    private let message = "Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."

    private nonisolated static func joinedOnError(_ message: String) -> Stub {
        Stub(status: 422, json: #"{"code":"VALIDATION_FAILED","message":"","requestId":"t","errors":{"joinedOn":["\#(message)"]}}"#)
    }

    private final class Messages { var list: [String] = [] }

    private func adder(_ server: MockServer) -> (adder: StudentAdder, messages: Messages) {
        let adder = StudentAdder(api: OnboardingAPI(api: server.makeClient(tokenStore: store)))
        adder.classId = { "c7" }
        adder.today = { "2026-12-27" }
        let messages = Messages()
        adder.onMessage = { messages.list.append($0) }
        return (adder, messages)
    }

    @Test func thangDaGuiHoaDonThiHoiDongYThiGuiLaiVoiNgayDoVaKhoaMoi() async throws {
        let calls = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            guard request.url?.path == "/v1/classes/c7/enrollments" else { return Stub(status: 404, json: "{}") }
            let n = calls.withLock { $0 += 1; return $0 }
            if n == 1 { return Self.joinedOnError(message) }
            return Stub(status: 201, json: #"{"joinedOn":"2027-01-01"}"#)
        }
        let (adder, messages) = adder(server)

        await adder.pickExisting(StudentCandidate(id: "s9", fullName: "Lê Chi", dob: nil, school: nil))
        #expect(adder.blocked == EnrollBlock(message: message, from: "2027-01-01"))
        #expect(!adder.busy)

        await adder.joinLater(adder.blocked)
        await adder.joinLater(adder.blocked)

        let enrolls = server.requests(to: "classes/c7/enrollments")
        try #require(enrolls.count == 2)
        #expect(enrolls[0].jsonObject["joinedOn"] as? String == nil)
        #expect(enrolls[1].jsonObject["joinedOn"] as? String == "2027-01-01")
        #expect(Set(enrolls.map { $0.value(forHTTPHeaderField: "Idempotency-Key") }).count == 2)
        #expect(messages.list == [String(localized: "studentJoin.from \("Lê Chi") \("01/01")")])
        #expect(adder.added.map(\.name) == ["Lê Chi"])
        #expect(adder.blocked == nil)
    }

    @Test func deSauThiGiuPhanDaNhapVaThemDuocEmKhac() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/classes/c7/enrollments" ? Self.joinedOnError(message) : Stub(status: 404, json: "{}")
        }
        let (adder, _) = adder(server)
        adder.name = "Lê Chi"
        adder.phone = "0912345678"
        await adder.pickExisting(StudentCandidate(id: "s9", fullName: "Lê Chi", dob: nil, school: nil))
        #expect(adder.blocked != nil)
        adder.dismissBlocked()
        #expect(adder.blocked == nil)
        #expect(adder.name == "Lê Chi")
        #expect(adder.phone == "0912345678")
        #expect(adder.idle)
        #expect(server.requests(to: "classes/c7/enrollments").count == 1)
    }

    @Test func guiLaiVanBiChanThiChiHienCauServerKhongHoiLai() async throws {
        let server = MockServer { request in
            request.url?.path == "/v1/classes/c7/enrollments" ? Self.joinedOnError(message) : Stub(status: 404, json: "{}")
        }
        let (adder, _) = adder(server)
        await adder.pickExisting(StudentCandidate(id: "s9", fullName: "Lê Chi", dob: nil, school: nil))
        #expect(adder.blocked?.from != nil)

        await adder.joinLater(adder.blocked)
        #expect(adder.blocked == EnrollBlock(message: message, from: nil))
        await adder.joinLater(adder.blocked)
        #expect(server.requests(to: "classes/c7/enrollments").count == 2)
    }

    @Test func matMangKhiGuiLaiThiThuLaiGiuNgayVaKhoa() async throws {
        let calls = OSAllocatedUnfairLock(initialState: 0)
        let server = MockServer { request in
            guard request.url?.path == "/v1/classes/c7/enrollments" else { return Stub(status: 404, json: "{}") }
            let n = calls.withLock { $0 += 1; return $0 }
            if n == 1 { return Self.joinedOnError(message) }
            if n == 2 { return Stub(status: 503, json: #"{"code":"SERVICE_UNAVAILABLE","message":"","requestId":"t"}"#) }
            return Stub(status: 201, json: #"{"joinedOn":"2027-01-01"}"#)
        }
        let (adder, _) = adder(server)
        await adder.pickExisting(StudentCandidate(id: "s9", fullName: "Lê Chi", dob: nil, school: nil))
        await adder.joinLater(adder.blocked)
        #expect(adder.enrollFailed)

        await adder.retryEnroll()
        let enrolls = server.requests(to: "classes/c7/enrollments")
        try #require(enrolls.count == 3)
        #expect(enrolls[2].jsonObject["joinedOn"] as? String == "2027-01-01")
        #expect(enrolls[1].value(forHTTPHeaderField: "Idempotency-Key") == enrolls[2].value(forHTTPHeaderField: "Idempotency-Key"))
    }

    @Test func emDaGhiDanhTuTruocVoiNgayTuongLaiCungBaoNgayVaoLop() async throws {
        let calls = OSAllocatedUnfairLock(initialState: 0)
        let responses = OSAllocatedUnfairLock(initialState: ["2027-01-01", "", "2027-01-01"])
        let server = MockServer { request in
            guard request.url?.path == "/v1/classes/c7/enrollments" else { return Stub(status: 404, json: "{}") }
            let n = calls.withLock { $0 += 1; return $0 }
            if n == 1 { return Self.joinedOnError(message) }
            let joined = responses.withLock { $0[n - 2] }
            return Stub(status: 201, json: joined.isEmpty ? "{}" : #"{"joinedOn":"\#(joined)"}"#)
        }
        let (adder, messages) = adder(server)

        await adder.pickExisting(StudentCandidate(id: "s9", fullName: "Lê Chi", dob: nil, school: nil))
        await adder.joinLater(adder.blocked)
        #expect(messages.list == [String(localized: "studentJoin.from \("Lê Chi") \("01/01")")])

        await adder.pickExisting(StudentCandidate(id: "s8", fullName: "Trần Bình", dob: nil, school: nil))
        #expect(server.requests(to: "classes/c7/enrollments")[2].jsonObject["joinedOn"] as? String == nil)
        #expect(messages.list.count == 1)

        await adder.pickExisting(StudentCandidate(id: "s9", fullName: "Lê Chi", dob: nil, school: nil))
        #expect(messages.list.last == String(localized: "studentJoin.from \("Lê Chi") \("01/01")"))
        #expect(messages.list.count == 2)
    }
}

/// Backend giả cho onboarding: tiến độ 3 bước, danh sách lớp, các lệnh ghi trả thành công.
/// Không đọc body trong handler: stream body chỉ đọc được một lần, để dành cho phần kiểm tra.
private struct FakeBackend {
    let current: String?
    var classes: [String] = []
    /// Phản hồi của `POST /classes` và `PATCH /classes/{id}` (đủ trường `ClassDTO`).
    var classJson = #"{"id":"c1","name":"Toán 9A","startDate":"2026-11-23"}"#

    private static let order = ["create_class", "add_students", "set_schedule"]

    static func onboarding(_ current: String?) -> String {
        let steps = order.map { s in
            let done = current.map { order.firstIndex(of: s)! < order.firstIndex(of: $0)! } ?? true
            return #"{"step":"\#(s)","status":"\#(done ? "done" : "pending")"}"#
        }
        let cur = current.map { #""\#($0)""# } ?? "null"
        return #"{"steps":[\#(steps.joined(separator: ","))],"currentStep":\#(cur)}"#
    }

    /// `override` trả phản hồi riêng cho request nào cần; `nil` thì dùng mặc định.
    func server(_ override: @escaping @Sendable (URLRequest) -> Stub? = { _ in nil }) -> MockServer {
        let classes = classes
        let classJson = classJson
        let current = OSAllocatedUnfairLock(initialState: current)
        return MockServer { request in
            if let stub = override(request) { return stub }
            let path = request.url?.path ?? ""
            switch (request.httpMethod ?? "GET", path) {
            case ("GET", "/v1/onboarding"):
                return Stub(status: 200, json: Self.onboarding(current.withLock { $0 }))
            case ("PATCH", let p) where p.hasPrefix("/v1/onboarding/steps/"):
                let step = String(p.dropFirst("/v1/onboarding/steps/".count))
                let next = Self.order.firstIndex(of: step).flatMap { $0 + 1 < Self.order.count ? Self.order[$0 + 1] : nil }
                current.withLock { $0 = next }
                return Stub(status: 200, json: Self.onboarding(next))
            case ("GET", "/v1/classes"):
                return Stub(status: 200, json: #"{"items":[\#(classes.joined(separator: ","))]}"#)
            case ("GET", "/v1/students"):
                return Stub(status: 200, json: #"{"items":[]}"#)
            case ("POST", "/v1/students"):
                return Stub(status: 201, json: #"{"id":"s1","fullName":"Nguyễn Văn Nam","guardians":[]}"#)
            case ("POST", "/v1/classes"):
                return Stub(status: 201, json: classJson)
            case ("PATCH", let p) where p.hasPrefix("/v1/classes/"):
                return Stub(status: 200, json: classJson)
            case ("POST", _):
                return Stub(status: 201, json: "{}")
            default:
                return Stub(status: 200, json: "{}")
            }
        }
    }
}

extension URLRequest {
    /// Body JSON bất kỳ (số, mảng); URLProtocol nhận body qua stream chứ không qua `httpBody`.
    var jsonObject: [String: Any] {
        guard let stream = httpBodyStream else { return [:] }
        stream.open()
        defer { stream.close() }
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 1024)
        while stream.hasBytesAvailable {
            let read = stream.read(&buffer, maxLength: buffer.count)
            guard read > 0 else { break }
            data.append(buffer, count: read)
        }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }
}
