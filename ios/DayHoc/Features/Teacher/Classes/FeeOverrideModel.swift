import Foundation
import Observation

enum FeeProblem: Equatable {
    case previewFailed
    case saveFailed
    /// Mất phản hồi: bấm lại thì gửi lại cùng khóa.
    case unsure
    case rateLimited
    /// Máy khác vừa đổi học phí của em: phải tải lại.
    case conflict
    /// Server nêu lý do từ chối (vd tổng hóa đơn nháp vượt trần).
    case rejected(String)
}

/// Bản xem trước của server; bấm Lưu thì gửi đúng `after` này.
struct FeePreview: Equatable {
    let after: FeeOverrideDTO
    let result: FeeOverrideResultDTO
}

/// [T07e] Học phí riêng của em ở một lớp. Lệnh lưu thay cả bộ nên luôn dựng trên bản vừa tải (D2-38).
/// Cùng ca kiểm thử với `FeeOverrideViewModelTest` bên Android.
@Observable @MainActor
final class FeeOverrideModel {
    private(set) var studentName = ""
    /// Ghi danh trong bản tải mới nhất; `nil` = đang tải, trừ khi `failed`.
    private(set) var base: StudentProfileEnrollmentDTO?
    private(set) var failed = false
    /// Lớp chỉ đọc vì vượt gói.
    private(set) var readOnly = false
    private(set) var edit = FeeEdit()
    private(set) var showErrors = false
    /// Sheet thêm giảm trừ đang mở.
    private(set) var adding: DiscountDraft?
    private(set) var previewing = false
    private(set) var preview: FeePreview?
    private(set) var saving = false
    /// Có lần lưu mất phản hồi: thay đổi có thể đã vào server.
    private(set) var unsure = false
    private(set) var problem: FeeProblem?
    private(set) var result: EditResult?

    var dirty: Bool { base != nil && edit != feeEditOf(overrideOf(base!)) }
    var unsaved: Bool { dirty || unsure || (adding.map { !$0.name.isBlank || !$0.value.isEmpty } ?? false) }
    var locked: Bool { readOnly || previewing || saving || result != nil }
    var canPreview: Bool { base != nil && (dirty || unsure) && !locked && problem != .conflict }
    var after: FeeOverrideDTO? { base.map { overrideAfter(overrideOf($0), edit) } }

    private let source: any ClassesDataSource
    private let studentId: String
    private let enrollmentId: String
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Bản đã gửi mà mất phản hồi: tải lại thấy đúng bản này là do chính mình lưu, không phải máy khác.
    @ObservationIgnored private var lost: FeeOverrideDTO?
    @ObservationIgnored private var loading = false

    init(source: any ClassesDataSource, studentId: String, enrollmentId: String) {
        self.source = source
        self.studentId = studentId
        self.enrollmentId = enrollmentId
    }

    /// Lần đầu, "Thử lại", và "Tải lại" sau khi máy khác vừa đổi: bỏ hết phần đang nhập.
    func load() async {
        guard !loading, !saving, !previewing else { return }
        loading = true
        defer { loading = false }
        base = nil
        failed = false
        readOnly = false
        edit = FeeEdit()
        showErrors = false
        adding = nil
        preview = nil
        unsure = false
        problem = nil
        do {
            let profile = try await source.studentProfile(studentId)
            guard let e = enrollment(profile) else { return }
            let readOnly = if let classId = e.classId { try await source.get(classId).readOnly } else { false }
            lost = nil
            keys.forget("fee")
            studentName = profile.fullName
            self.readOnly = readOnly
            edit = feeEditOf(overrideOf(e))
            base = e
        } catch {
            // Màn vừa đóng: mở lại thì tải lại.
            if Task.isCancelled || gone(error) { return }
            failed = true
        }
    }

    /// `nil` = em đã rời lớp, đang chờ chuyển lớp, hoặc server chưa đủ trường: đóng form, T07 tải lại.
    private func enrollment(_ p: StudentProfileDTO) -> StudentProfileEnrollmentDTO? {
        let e = transferDate(p) == nil ? currentEnrollments(p).first { $0.enrollmentId == enrollmentId && canEditFee($0) } : nil
        if e == nil {
            previewing = false
            saving = false
            result = .unknown
        }
        return e
    }

    private func gone(_ error: any Error) -> Bool {
        guard (error as? APIError)?.status == 404 else { return false }
        previewing = false
        saving = false
        preview = nil
        result = .unknown
        return true
    }

    private func edit(_ change: (inout FeeEdit) -> Void) {
        if locked || base == nil { return }
        var e = edit
        change(&e)
        guard e != edit else { return }
        edit = e
        // Báo lỗi của nội dung cũ thì thôi; máy khác vừa đổi thì vẫn phải tải lại.
        if problem != .conflict && problem != .unsure { problem = nil }
    }

    func setAmount(_ text: String) { edit { $0.amount = amountInput(text, old: $0.amount, max: classFeeMax) } }

    func setChargeExcused(_ on: Bool) { edit { $0.chargeExcused = ruleAfter(on, classRules().chargeExcused) } }

    func setChargeUnexcused(_ on: Bool) { edit { $0.chargeUnexcused = ruleAfter(on, classRules().chargeUnexcused) } }

    private func classRules() -> FeeRulesDTO { base?.classFeeRules ?? FeeRulesDTO() }

    func removeDiscount(_ index: Int) { edit { if $0.discounts.indices.contains(index) { $0.discounts.remove(at: index) } } }

    /// "Dùng giá của lớp": vẫn phải xem lại rồi mới lưu.
    func useClassFee() { edit { $0 = FeeEdit() } }

    func openDiscount() {
        if locked || edit.discounts.count >= maxDiscounts { return }
        adding = DiscountDraft()
    }

    func closeDiscount() { adding = nil }

    func setDiscountName(_ name: String) { adding?.name = String(name.prefix(discountNameMax)) }

    func setDiscountPercent(_ percent: Bool) {
        if adding?.percent != percent { adding = DiscountDraft(name: adding?.name ?? "", percent: percent, value: "", showErrors: false) }
    }

    func setDiscountValue(_ text: String) {
        // Đọc `adding` ngay trong vế phải của `adding?.value =` thì Swift dừng app vì truy cập chồng nhau.
        guard var d = adding else { return }
        d.value = amountInput(text, old: d.value, max: d.percent ? 999 : discountAmountMax)
        adding = d
    }

    func addDiscount() {
        guard let d = adding else { return }
        guard let discount = discountOf(d) else {
            adding?.showErrors = true
            return
        }
        closeDiscount()
        edit { if $0.discounts.count < maxDiscounts { $0.discounts.append(discount) } }
    }

    /// "Xem thay đổi": tải lại để biết máy khác có vừa đổi không, rồi hỏi server các tháng bị ảnh hưởng. Lỗi thì không cho lưu.
    func preview() async {
        guard let base, canPreview else { return }
        if feeAmountWrong(edit) {
            showErrors = true
            return
        }
        previewing = true
        problem = nil
        do {
            let fresh = try await source.studentProfile(studentId)
            guard let e = enrollment(fresh) else { return }
            if feeChangedElsewhere(base, e, lost) {
                previewing = false
                problem = .conflict
                return
            }
            // Vừa đọc mức thật: lần lưu tới là lệnh mới, kẻo server phát lại kết quả cũ. PUT thay cả bộ nên gửi hai lần vẫn đúng.
            keys.forget("fee")
            let after = overrideAfter(overrideOf(e), edit)
            let result = try await source.putFeeOverride(enrollmentId, feeOverrideBody(after, dryRun: true), key: nil)
            previewing = false
            // Không có tháng áp dụng thì không có gì để xác nhận.
            if result.appliesFromMonth.isEmpty {
                problem = .previewFailed
            } else {
                self.base = e
                preview = FeePreview(after: after, result: result)
            }
        } catch {
            failed(error as? APIError ?? APIError(kind: .invalidResponse), saving: false)
        }
    }

    private func feeChangedElsewhere(_ base: StudentProfileEnrollmentDTO, _ fresh: StudentProfileEnrollmentDTO, _ lost: FeeOverrideDTO?) -> Bool {
        if base.feeType != fresh.feeType || base.classFeeAmount != fresh.classFeeAmount || base.classFeeRules != fresh.classFeeRules { return true }
        let freshOverride = overrideOf(fresh)
        if freshOverride == overrideOf(base) { return false }
        return lost.map { sameOverride(freshOverride, $0) } != true
    }

    func dismissPreview() { if !saving { preview = nil } }

    func save() async {
        guard let p = preview, !locked else { return }
        saving = true
        problem = nil
        let body = feeOverrideBody(p.after)
        do {
            let source = source
            let enrollmentId = enrollmentId
            let r = try await keys.run("fee", body) { try await source.putFeeOverride(enrollmentId, body, key: $0) }
            // Tháng vừa bị chốt ở máy khác: báo tháng thật theo phản hồi.
            let moved = !r.appliesFromMonth.isEmpty && r.appliesFromMonth != p.result.appliesFromMonth
            let snack = moved
                ? String(localized: "feeOverride.doneChanged \(studentName) \(periodLabel(r.appliesFromMonth))")
                : String(localized: "feeOverride.done \(studentName)")
            saving = false
            result = .done(snack)
        } catch let e as APIError {
            failed(e, saving: true, sent: p.after)
        } catch {
            saving = false
            problem = .saveFailed
        }
    }

    private func failed(_ e: APIError, saving wasSaving: Bool, sent: FeeOverrideDTO? = nil) {
        if gone(e) { return }
        // Máy khác vừa đặt lịch chuyển lớp: T07 nêu ngày được sửa lại.
        if e.reason == "pending_change" {
            previewing = false
            saving = false
            preview = nil
            result = .done(String(localized: "change.conflict \(studentName)"))
            return
        }
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        let blocked = e.status == 401 || e.status == 429
        let unsure = wasSaving && e.retryable && !blocked
        if unsure { lost = sent }
        let readOnly = e.code == readOnlyPlanLimit
        let mapped: FeeProblem? = if readOnly {
            nil
        } else if e.status == 429 {
            .rateLimited
        } else if unsure {
            .unsure
        } else if e.code == "CONFLICT_STALE" {
            .conflict
        } else if e.status == 422, let msg = e.firstFieldError {
            .rejected(msg)
        } else {
            nil
        }
        let problem = mapped ?? (wasSaving ? FeeProblem.saveFailed : FeeProblem.previewFailed)
        previewing = false
        saving = false
        self.unsure = self.unsure || unsure
        self.readOnly = self.readOnly || readOnly
        var clearPreview = readOnly || problem == .conflict
        if case .rejected = problem { clearPreview = true }
        if clearPreview { preview = nil }
        self.problem = readOnly ? nil : problem
    }
}
