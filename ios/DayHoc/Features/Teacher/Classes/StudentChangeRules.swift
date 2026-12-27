import Foundation

// Nghỉ, học lại, rời lớp, chuyển lớp (Đợt 2 phần C, D). Mọi số tiền và khoảng ngày lấy từ server; ở đây chỉ dựng câu. Ngày là chuỗi `yyyy-MM-dd`.
// Cùng ca kiểm thử với `StudentChangeRulesTest` bên Android.

enum ChangeKind: String, Encodable, Sendable {
    case pause, leave, `return`, leaveClass = "leave_class", transfer
}

/// `dd/MM`; sai định dạng thì giữ nguyên.
func dayMonth(_ iso: String) -> String { dayMonth(iso, adding: 0) }

private func dayMonth(_ iso: String, adding days: Int) -> String {
    guard let shifted = shiftIsoDate(iso, by: days) else { return iso }
    let p = shifted.split(separator: "-")
    return "\(p[2])/\(p[1])"
}

/// `yyyy-MM-dd` cộng thêm `days` ngày; sai định dạng thì trả `nil`.
func shiftIsoDate(_ iso: String, by days: Int) -> String? {
    guard let d = parseIsoDate(iso), let day = Calendar(identifier: .gregorian).date(byAdding: .day, value: days, to: d) else { return nil }
    return isoDate(day)
}

private func isoParts(_ iso: String) -> (year: String, month: String, day: Int)? {
    let p = iso.split(separator: "-")
    guard p.count == 3, p[0].count == 4, p[1].count == 2, let day = Int(p[2]) else { return nil }
    return (String(p[0]), String(p[1]), day)
}

/// "Toán 9A và Lý 9"; từ ba lớp: "A, B và C".
func joinNames(_ names: [String]) -> String {
    guard let last = names.last, names.count > 1 else { return names.first ?? "" }
    return String(localized: "names.and \(names.dropLast().joined(separator: ", ")) \(last)")
}

private func classNames(_ list: [StudentProfileEnrollmentDTO]) -> String { list.map(\.className).joined(separator: ", ") }

/// Lớp em còn học hôm nay: lịch nghỉ chưa tới ngày thì server đã ghi `leftOn` nhưng em vẫn đang học.
func currentEnrollments(_ p: StudentProfileDTO) -> [StudentProfileEnrollmentDTO] {
    p.enrollments.filter { $0.leftOn == nil || $0.leftOn == p.pendingChange?.effectiveOn }
}

/// Ngày của lịch chuyển lớp đang chờ: khóa nhắc nợ tới ngày đó (C10).
func transferDate(_ p: StudentProfileDTO) -> String? {
    p.pendingChange.flatMap { $0.kind == ChangeKind.transfer.rawValue ? $0.effectiveOn : nil }
}

/// Đặt được lệnh mới: server có hỗ trợ và không có lịch chờ.
func canChangeStatus(_ p: StudentProfileDTO) -> Bool { p.changes != nil && p.pendingChange == nil }

/// Lệnh `kind` còn hợp với hồ sơ vừa tải.
func changeAllowed(_ p: StudentProfileDTO, _ kind: ChangeKind, _ enrollmentId: String?) -> Bool {
    guard canChangeStatus(p) else { return false }
    switch kind {
    case .pause: return p.status == "active"
    case .leave: return p.status != "left"
    case .return: return p.status != "active"
    case .leaveClass:
        let list = currentEnrollments(p)
        return p.status != "left" && list.count > 1 && list.contains { $0.enrollmentId == enrollmentId }
    case .transfer:
        return p.status == "active" && currentEnrollments(p).contains { $0.enrollmentId == enrollmentId && $0.classStatus != "archived" }
    }
}

/// Dòng dưới tên lớp khi có lịch chờ; `nil` = hiện học phí.
func classRowNote(_ p: StudentProfileDTO, _ e: StudentProfileEnrollmentDTO) -> String? {
    if let left = e.leftOn { return String(localized: "class.until \(dayMonth(left, adding: -1))") }
    if let joined = e.joinedOn, joined == p.pendingChange?.effectiveOn { return String(localized: "class.from \(dayMonth(joined))") }
    return nil
}

enum BannerAction { case cancel, `return` }

struct StatusBanner: Equatable {
    let title: String
    let body: String
    let action: BannerAction?
    let warning: Bool
}

/// Banner dưới tên em ở T07 (W11, W12, W13).
func statusBanner(_ p: StudentProfileDTO) -> StatusBanner? {
    if let c = p.pendingChange { return StatusBanner(title: changeTitle(c), body: pendingBody(p, c), action: .cancel, warning: false) }
    // Server cũ: giữ như trước, chỉ có nhãn trạng thái.
    guard p.changes != nil else { return nil }
    switch p.status {
    case "paused":
        let classes = currentEnrollments(p).map(\.className)
        return StatusBanner(
            title: p.statusEffectiveOn.map { String(localized: "status.pausedTitle \(dayMonth($0))") } ?? studentStatusText(p.status),
            body: classes.isEmpty ? String(localized: "status.pausedBodyNoClass") : String(localized: "status.pausedBody \(joinNames(classes))"),
            action: .return, warning: true
        )
    case "left":
        return StatusBanner(
            title: p.statusEffectiveOn.map { String(localized: "status.leftTitle \(formatDay($0))") } ?? studentStatusText(p.status),
            body: [reasonLine(p.leftReason), String(localized: "status.leftBody")].compactMap { $0 }.joined(separator: " "),
            action: .return, warning: true
        )
    default: return nil
    }
}

private func reasonLine(_ reason: String?) -> String? {
    guard var r = reason?.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
    while r.hasSuffix(".") { r.removeLast() }
    return r.isEmpty ? nil : String(localized: "status.reason \(r)")
}

private func pendingBody(_ p: StudentProfileDTO, _ c: StudentChangeDTO) -> String {
    let until = dayMonth(c.effectiveOn, adding: -1)
    let now = switch p.status {
    case "paused": String(localized: "status.untilPaused \(until)")
    case "left": String(localized: "status.untilLeft \(until)")
    default: String(localized: "status.untilStudying \(until) \(p.fullName)")
    }
    return [reasonLine(c.reason), now].compactMap { $0 }.joined(separator: " ")
}

/// "Nghỉ hẳn từ 28/12"; loại lạ của server mới hơn vẫn đọc được.
func changeTitle(_ c: StudentChangeDTO) -> String {
    let on = dayMonth(c.effectiveOn)
    return switch ChangeKind(rawValue: c.kind) {
    case .pause: String(localized: "change.pauseFrom \(on)")
    case .leave: String(localized: "change.leaveFrom \(on)")
    case .return: String(localized: "change.returnFrom \(on)")
    case .leaveClass: String(localized: "change.leaveClassFrom \(c.fromClassName ?? "") \(on)")
    case .transfer: String(localized: "change.transferFrom \(c.toClassName ?? "") \(on)")
    case nil: String(localized: "change.otherFrom \(on)")
    }
}

/// Một dòng lịch sử: tiêu đề, và "người đổi · ngày · lý do".
func historyLine(_ c: StudentChangeDTO, pendingId: String?, zone: TimeZone) -> (title: String, sub: String) {
    let title = if c.kind == ChangeKind.transfer.rawValue, let from = c.fromClassName {
        String(localized: "change.transferDone \(from) \(c.toClassName ?? "") \(dayMonth(c.effectiveOn))")
    } else {
        changeTitle(c)
    }
    func line(_ parts: String?...) -> String { parts.compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ") }
    if let at = c.cancelledAt { return (String(localized: "change.cancelled \(lowerFirst(title))"), line(c.cancelledByName, formatDay(at, zone: zone))) }
    return (
        c.id == pendingId ? String(localized: "change.scheduled \(lowerFirst(title))") : title,
        line(c.changedByName, c.createdAt.map { formatDay($0, zone: zone) }, c.reason)
    )
}

private func lowerFirst(_ s: String) -> String { s.prefix(1).lowercased() + s.dropFirst() }

/// Hộp "Hủy lịch": tiêu đề và thân.
func cancelText(_ p: StudentProfileDTO, _ c: StudentChangeDTO) -> (title: String, body: String) {
    let kind = ChangeKind(rawValue: c.kind)
    let title = switch kind {
    case .pause, .leave: String(localized: "change.cancelLeaveTitle \(p.fullName)")
    case .leaveClass: String(localized: "change.cancelLeaveClassTitle \(c.fromClassName ?? "")")
    case .return: String(localized: "change.cancelReturnTitle \(p.fullName)")
    case .transfer: String(localized: "change.cancelTransferTitle \(c.toClassName ?? "")")
    case nil: String(localized: "change.cancelOtherTitle \(p.fullName)")
    }
    if p.status == "paused" { return (title, String(localized: "change.cancelStillPaused \(p.fullName)")) }
    if p.status == "left" { return (title, String(localized: "change.cancelStillLeft \(p.fullName)")) }
    let classes = kind == .transfer ? c.fromClassName ?? "" : classNames(currentEnrollments(p))
    let still = String(localized: "change.cancelStillStudying \(p.fullName) \(classes)")
    return (title, kind == .transfer ? still + " " + String(localized: "change.cancelTransferNote") : still)
}

/// Vì sao một ngày không chọn được (C8). `message`: câu của server khi app không hiểu loại chặn.
struct DateBlock: Equatable {
    var earliestOn: String?
    var latestOn: String?
    var kind: String?
    var on: String?
    var message: String?
}

/// `nil` = lỗi này không phải do ngày.
func dateBlockOf(_ e: APIError) -> DateBlock? {
    struct Body: Decodable {
        struct Details: Decodable {
            struct By: Decodable { let kind, on: String? }
            let earliestOn, latestOn: String?
            let blockedBy: By?
        }
        let details: Details?
    }
    guard e.status == 422, let errors = e.fieldErrors["effectiveOn"] else { return nil }
    let d = e.body.flatMap { try? JSONDecoder().decode(Body.self, from: $0) }?.details
    return DateBlock(earliestOn: d?.earliestOn, latestOn: d?.latestOn, kind: d?.blockedBy?.kind, on: d?.blockedBy?.on, message: errors.first)
}

func blockText(_ b: DateBlock, date: String?, className: String?) -> String {
    if let latest = b.latestOn, let date, date > latest { return String(localized: "change.blockLatest \(dayMonth(latest))") }
    let why = switch (b.kind, b.on) {
    case ("attendance", let on?): String(localized: "change.blockAttendance \(dayMonth(on))")
    case ("issued_invoice", let on?): String(localized: "change.blockIssued \(monthNo(on))")
    case ("status_change", let on?): String(localized: "change.blockStatus \(dayMonth(on))")
    case ("class_attendance", let on?):
        className.map { String(localized: "change.blockClass \($0) \(dayMonth(on))") } ?? String(localized: "change.blockClassAny \(dayMonth(on))")
    default: b.message ?? String(localized: "change.blockOther")
    }
    guard let earliest = b.earliestOn, b.kind != nil || b.message == nil else { return why }
    // Sớm nhất còn sau ngày muộn nhất: hôm nay chưa chọn được ngày nào.
    if let latest = b.latestOn, earliest > latest { return why + " " + String(localized: "change.dateNone \(dayMonth(earliest)) \(dayMonth(latest))") }
    return why + " " + String(localized: "change.blockFrom \(dayMonth(earliest))")
}

/// Dòng gợi ý dưới ô ngày.
func dateHelper(_ kind: ChangeKind, earliestOn: String?, latestOn: String?) -> String? {
    var parts: [String] = switch kind {
    case .return: []
    case .transfer: [String(localized: "change.dateFirstNew")]
    default: [String(localized: "change.dateFirstOff")]
    }
    if let to = latestOn {
        let last = dayMonth(to)
        let range = if let from = earliestOn {
            if from == to {
                String(localized: "change.dateOnly \(last)")
            } else if from > to {
                String(localized: "change.dateNone \(dayMonth(from)) \(last)")
            } else {
                String(localized: "change.dateRange \(dayMonth(from)) \(last)")
            }
        } else {
            String(localized: "change.dateUntil \(last)")
        }
        parts.append(range)
    }
    return parts.isEmpty ? nil : parts.joined(separator: " ")
}

struct ImpactRow: Equatable {
    let title: String
    var subtitle: String?
    var amount: Int?
}

/// Khối "KHI…" (C5): lớp bị ảnh hưởng, nợ, dư, từng tháng chưa chốt. `className`: lớp rời, hoặc lớp học lại.
func impactRows(_ kind: ChangeKind, _ p: StudentProfileDTO, enrollmentId: String?, className: String?, _ i: StudentChangeImpactDTO) -> [ImpactRow] {
    let current = currentEnrollments(p)
    var rows: [ImpactRow] = []
    switch kind {
    case .leave where !i.leavingClasses.isEmpty:
        rows.append(ImpactRow(title: String(localized: "change.rowLeaveN \(i.leavingClasses.count)"), subtitle: i.leavingClasses.map(\.className).joined(separator: ", ")))
    case .pause where !current.isEmpty:
        rows.append(ImpactRow(title: String(localized: "change.rowKeepN \(current.count)"), subtitle: classNames(current)))
    case .leaveClass:
        rows.append(ImpactRow(title: String(localized: "class.leaveSub \(classNames(current.filter { $0.enrollmentId != enrollmentId }))")))
    case .return where className == nil && !current.isEmpty:
        rows.append(ImpactRow(title: String(localized: "status.returnSub \(classNames(current))")))
    default: break
    }
    let transfer = kind == .transfer
    var balance: [ImpactRow] = []
    if i.outstandingAmount > 0 {
        balance.append(ImpactRow(title: String(localized: "change.rowDebt"), subtitle: String(localized: transfer ? "change.rowKept" : "change.rowDebtSub"), amount: i.outstandingAmount))
    }
    if i.creditAmount > 0 {
        balance.append(ImpactRow(title: String(localized: "change.rowCredit"), subtitle: String(localized: transfer ? "change.rowKept" : "change.rowCreditSub"), amount: i.creditAmount))
    }
    let months = i.months.map { m in
        let sub = if m.state == "draft" {
            String(localized: "change.rowMonthDraft")
        } else if kind == .return, let className {
            String(localized: "change.rowMonthClass \(className) \(dayMonth(i.effectiveOn))")
        } else {
            String(localized: "change.rowMonthProjected")
        }
        return ImpactRow(title: String(localized: "change.rowMonth \(monthNo(m.month))"), subtitle: sub, amount: m.amount)
    }
    return transfer ? months + balance : rows + balance + months
}

/// `2026-12`, `2026-12-01` → "12"; sai định dạng thì giữ nguyên.
func monthNo(_ month: String) -> String {
    let p = month.split(separator: "-")
    return p.count >= 2 && p[1].count == 2 ? String(p[1]) : month
}

private func overrideOf(_ e: StudentProfileEnrollmentDTO) -> FeeOverrideDTO {
    e.feeOverride ?? FeeOverrideDTO(feeAmount: e.feeOverrideAmount)
}

/// Kỳ giảm số tiền: tháng, hoặc đợt với lớp trọn khóa.
private func discountUnit(_ feeType: String?) -> String {
    feeType == FeeTypes.course ? String(localized: "feeOverride.unitInstallment") : feeUnitText(FeeTypes.monthly)
}

private func ruleParts(_ e: StudentProfileEnrollmentDTO, _ o: FeeOverrideDTO) -> [String] {
    guard e.feeType == FeeTypes.perSession, let c = e.classFeeRules else { return [] }
    var parts: [String] = []
    if let on = o.chargeExcused, on != c.chargeExcused {
        parts.append(on ? String(localized: "feeOverride.excusedOn") : String(localized: "feeOverride.excusedOff"))
    }
    if let on = o.chargeUnexcused, on != c.chargeUnexcused {
        parts.append(on ? String(localized: "feeOverride.unexcusedOn") : String(localized: "feeOverride.unexcusedOff"))
    }
    return parts
}

/// Mức riêng ở lớp cũ không theo em sang lớp mới (D4): giá, cách tính buổi vắng, và giảm trừ khi `to` không giữ được hoặc giáo viên tắt `keep`.
func notCarried(_ from: StudentProfileEnrollmentDTO, to: ReturnClass?, keep: Bool) -> [String] {
    let own = overrideOf(from)
    var list: [String] = []
    if let amount = own.feeAmount {
        let price = formatVnd(amount) + "/" + feeUnitText(from.feeType ?? FeeTypes.perSession)
        list.append(String(localized: "change.noteOwnPrice \(price) \(from.className)"))
    }
    if !ruleParts(from, own).isEmpty {
        list.append(String(localized: "change.noteOwnRules \(from.className)"))
    }
    let discounts = own.discounts ?? []
    if !discounts.isEmpty, let to, !(keep && to.keepsDiscounts) {
        list.append(String(localized: "change.noteDiscounts \(from.className)"))
    }
    return list
}

/// Luật thu của tháng chuyển (D3), chỉ nói khi biết kiểu học phí của cả hai lớp; số tiền là của server.
private func transferMonthNotes(_ p: StudentProfileDTO, from: StudentProfileEnrollmentDTO, target: ReturnClass?, effectiveOn: String, today: String?) -> [String] {
    guard let fromType = from.feeType, let toType = target?.detail?.feeType, let parts = isoParts(effectiveOn) else { return [] }
    let types: Set<String> = [fromType, toType]
    var notes: [String] = []
    if types.contains(FeeTypes.monthly) {
        if types.count > 1 {
            let monthly = toType == FeeTypes.monthly ? (target?.name ?? "") : from.className
            if let today, today.prefix(7) == effectiveOn.prefix(7) {
                notes.append(String(localized: "change.noteBySessionNow \(monthly) \(p.fullName)"))
            } else {
                let ym = "\(parts.month)/\(parts.year)"
                notes.append(String(localized: "change.noteBySession \(monthly) \(ym) \(p.fullName)"))
            }
        } else if parts.day != 1 {
            // Từ ngày 1 thì cả tháng chỉ có lớp mới.
            notes.append(String(localized: "change.noteOneMonthly \(parts.month)"))
        }
    }
    if types.contains(FeeTypes.course) {
        notes.append(String(localized: "change.noteCourseTransfer"))
    }
    return notes
}

/// Các câu dưới khối "KHI…". `returning`: lớp học lại hoặc lớp chuyển tới; `missing`: ngày các buổi cũ chưa gửi được.
func impactNotes(
    _ kind: ChangeKind, _ p: StudentProfileDTO, enrollmentId: String?, effectiveOn: String,
    returning: ReturnClass?, missing: [String], today: String? = nil
) -> [String] {
    let course = classNames(currentEnrollments(p).filter { $0.feeType == FeeTypes.course && (kind != .leaveClass || $0.enrollmentId == enrollmentId) })
    let notSent = missing.isEmpty ? nil : String(localized: "change.noteMissing \(missing.map { dayMonth($0) }.joined(separator: ", "))")
    if kind == .transfer {
        guard let from = p.enrollments.first(where: { $0.enrollmentId == enrollmentId }) else { return [notSent].compactMap { $0 } }
        return [notSent].compactMap { $0 }
            + notCarried(from, to: returning, keep: true)
            + transferMonthNotes(p, from: from, target: returning, effectiveOn: effectiveOn, today: today)
            + [String(localized: "change.noteParentTold")]
    }
    var notes = [notSent].compactMap { $0 }
    switch kind {
    case .pause:
        notes.append(String(localized: "change.notePause \(dayMonth(effectiveOn, adding: 1))"))
        if !course.isEmpty { notes.append(String(localized: "change.noteCoursePause \(course)")) }
    case .leave, .leaveClass:
        if kind == .leave { notes.append(String(localized: "change.noteLeave")) }
        if !course.isEmpty { notes.append(String(localized: "change.noteCourseLeave \(course)")) }
    case .return:
        if returning?.past != nil, returning?.detail?.feeType == FeeTypes.course { notes.append(String(localized: "change.noteCourseReturn")) }
        if returning != nil { notes.append(String(localized: "change.noteReturn")) }
    case .transfer: break
    }
    return notes
}

/// "Anh em cùng học · 20%, Hỗ trợ · 200.000 đ/tháng".
func discountNames(_ discounts: [FeeDiscountDTO], feeType: String?) -> String {
    discounts.map { d in
        let value: String? = d.percent.map { "\($0)%" } ?? d.amount.map { formatVnd($0) + "/" + discountUnit(feeType) }
        return [d.description, value].compactMap { $0 }.joined(separator: " · ")
    }.joined(separator: ", ")
}

/// Giảm số tiền cố định chỉ trừ một lần cho cả hai lớp trong tháng chuyển (D4); `nil` = không có gì phải nói.
func discountCap(_ discounts: [FeeDiscountDTO], effectiveOn: String) -> String? {
    let total = discounts.reduce(0) { $0 + ($1.amount ?? 0) }
    guard total > 0, let parts = isoParts(effectiveOn), parts.day > 1 else { return nil }
    var sentences = [String(localized: "change.keepDiscountsCap \(formatVnd(total))")]
    if discounts.contains(where: { $0.percent != nil }) {
        sentences.append(String(localized: "change.keepDiscountsPercent"))
    }
    return sentences.joined(separator: " ")
}

/// Thân hộp xác nhận nghỉ hẳn, rời lớp, chuyển lớp: chỉ nêu vế có tiền. `to`: lớp chuyển tới.
func confirmBody(
    _ kind: ChangeKind, _ p: StudentProfileDTO, enrollmentId: String?, _ i: StudentChangeImpactDTO,
    to: ReturnClass? = nil, keepDiscounts: Bool = true
) -> String {
    let on = dayMonth(i.effectiveOn)
    if kind == .transfer {
        let from = p.enrollments.first { $0.enrollmentId == enrollmentId }
        var parts = [String(localized: "change.confirmTransfer \(on) \(p.fullName) \(from?.className ?? "") \(to?.name ?? "")")]
        parts += i.months.filter { $0.amount > 0 }.map {
            String(localized: "change.confirmTransferMonth \(monthNo($0.month)) \(formatVnd($0.amount))")
        }
        if let from { parts += notCarried(from, to: to, keep: keepDiscounts) }
        parts.append(String(localized: "change.confirmTransferTold"))
        return parts.joined(separator: " ")
    }
    let leaving = i.leavingClasses.map(\.className)
    let what = if kind == .leaveClass {
        String(localized: "change.confirmLeaveClass \(on) \(p.fullName) \(joinNames(currentEnrollments(p).filter { $0.enrollmentId != enrollmentId }.map(\.className)))")
    } else if leaving.isEmpty {
        String(localized: "change.confirmLeaveNoClass \(on) \(p.fullName)")
    } else {
        String(localized: "change.confirmLeave \(on) \(p.fullName) \(joinNames(leaving))")
    }
    let collect = (i.outstandingAmount > 0 ? [String(localized: "change.confirmDebt \(formatVnd(i.outstandingAmount))")] : [])
        + i.months.filter { $0.amount > 0 }.map { String(localized: "change.confirmMonth \(formatVnd($0.amount)) \(monthNo($0.month))") }
    return [
        what,
        collect.isEmpty ? nil : String(localized: "change.confirmCollect \(joinNames(collect))"),
        i.creditAmount > 0 ? String(localized: "change.confirmCredit \(formatVnd(i.creditAmount))") : nil,
    ].compactMap { $0 }.joined(separator: " ")
}

/// Ngày muộn nhất server cho là ngày mai, nên đúng ngày đó nghĩa là mới đặt lịch, chưa có hiệu lực.
func doneText(_ kind: ChangeKind, _ name: String, className: String?, _ i: StudentChangeImpactDTO) -> String {
    let on = dayMonth(i.effectiveOn)
    let planned = i.effectiveOn == i.latestOn
    return switch kind {
    case .pause: planned ? String(localized: "change.plannedPause \(name) \(on)") : String(localized: "change.donePause \(name) \(on)")
    case .return: planned ? String(localized: "change.plannedReturn \(name) \(on)") : String(localized: "change.doneReturn \(name) \(on)")
    case .transfer:
        planned ? String(localized: "change.plannedTransfer \(name) \(on) \(className ?? "")") : String(localized: "change.doneTransfer \(name) \(on) \(className ?? "")")
    case .leaveClass:
        planned ? String(localized: "change.plannedLeaveClass \(name) \(on) \(className ?? "")") : String(localized: "change.doneLeaveClass \(name) \(on) \(className ?? "")")
    default: planned ? String(localized: "change.plannedLeave \(name) \(on)") : String(localized: "change.doneLeave \(name) \(on)")
    }
}

/// Lý do nghỉ hẳn; phụ huynh không thấy.
enum LeaveReason: CaseIterable {
    case busy, fee, result, other

    var label: String {
        switch self {
        case .busy: String(localized: "change.reasonBusy")
        case .fee: String(localized: "change.reasonFee")
        case .result: String(localized: "change.reasonResult")
        case .other: String(localized: "change.reasonOther")
        }
    }
}

let changeReasonMax = 300

/// Một lớp để học lại sau khi nghỉ hẳn, hoặc để chuyển tới. `past`: đã từng học; `detail` `nil` = chưa tải được học phí của lớp.
struct ReturnClass: Equatable, Identifiable {
    let id: String
    let name: String
    let readOnly: Bool
    var past: PastEnrollmentDTO?
    var detail: ClassEditDTO?
    /// Em đang học lớp này.
    var studying = false
    var schedule: String?
    var enrolled = 0
    var capacity: Int?
    /// Lớp chưa đặt học phí nên chưa giữ được giảm trừ.
    var noFee = false

    var open: Bool { !readOnly && !studying }

    /// Lớp từng học dùng lại mức cũ, lớp chưa có học phí chưa giữ được giảm trừ (D4).
    var keepsDiscounts: Bool { past == nil && !noFee }
}

/// Lớp từng học lên trước, còn lại giữ thứ tự của server. `leaving`: lớp đang rời, không có trong danh sách.
func returnClasses(
    _ classes: [ClassListItemDTO], past: [PastEnrollmentDTO],
    leaving: String? = nil, studying: Set<String> = []
) -> [ReturnClass] {
    let all = classes.filter { $0.id != leaving }.map { c in
        ReturnClass(
            id: c.id, name: c.name, readOnly: c.readOnly, past: past.first { $0.classId == c.id },
            studying: studying.contains(c.id), schedule: scheduleLine(c.scheduleRules), enrolled: c.enrolledCount, capacity: c.capacity
        )
    }
    return all.filter { $0.past != nil } + all.filter { $0.past == nil }
}

/// Lớp em đã học thật, để chuyển tới: vào rồi rời ngay trong ngày thì server coi là lớp mới. Thiếu ghi danh cũ (server cũ) thì tin `pastEnrollments`.
func studiedClasses(_ p: StudentProfileDTO) -> [PastEnrollmentDTO] {
    (p.pastEnrollments ?? []).filter { past in
        let ended = p.enrollments.filter { $0.classId == past.classId && $0.leftOn != nil }
        let last = ended.max { lhs, rhs in
            (lhs.leftOn ?? "", lhs.joinedOn ?? "") < (rhs.leftOn ?? "", rhs.joinedOn ?? "")
        }
        guard let last, let left = last.leftOn, let joined = last.joinedOn else { return true }
        return left > joined
    }
}

/// Phụ đề của một lớp chuyển tới (W18, D6). `discounted`: em đang có giảm trừ ở lớp cũ.
func transferClassText(_ c: ReturnClass, discounted: Bool) -> String? {
    if c.studying { return String(localized: "change.classStudying") }
    if c.readOnly { return returnClassText(c) }
    let fee: String? = if c.past != nil || !c.noFee {
        returnClassText(c)
    } else if discounted {
        String(localized: "change.classNoFeeDiscount")
    } else {
        String(localized: "change.classNoFee")
    }
    let full = c.capacity.flatMap { c.enrolled >= $0 ? String(localized: "change.classFull \(c.enrolled) \($0)") : nil }
    let joined = [c.schedule, fee, full].compactMap { $0 }.joined(separator: " · ")
    return joined.isEmpty ? nil : joined
}

func returnClassText(_ c: ReturnClass) -> String? {
    if c.readOnly { return String(localized: "change.classLocked") }
    let own = c.past?.feeOverride.flatMap { $0.custom ? $0 : nil }
    let fee = c.detail.flatMap { feeText($0, own: own) }
    guard c.past != nil else { return fee }
    if own != nil {
        return fee.map { String(localized: "change.classAgainOwn \(lowerFirst($0).replacingOccurrences(of: " · ", with: ", "))") }
            ?? String(localized: "change.classAgainOwnPlain")
    }
    return fee.map { String(localized: "change.classAgain \($0)") } ?? String(localized: "change.classAgainPlain")
}

/// "Giá riêng 150.000 đ/buổi · giảm 20% · vắng có phép không thu"; `nil` = lớp chưa có học phí.
private func feeText(_ c: ClassEditDTO, own: FeeOverrideDTO?) -> String? {
    guard let type = c.feeType, let classFee = c.feeAmount else { return nil }
    let price = formatVnd(own?.feeAmount ?? classFee) + "/" + feeUnitText(type)
    var parts = [own?.feeAmount == nil ? price : String(localized: "feeOverride.ownPrice \(price)")]
    let discounts = own?.discounts ?? []
    if discounts.count == 1, let percent = discounts[0].percent {
        parts.append(String(localized: "feeOverride.offPercent \(percent)"))
    } else if discounts.count == 1, let amount = discounts[0].amount {
        parts.append(String(localized: "feeOverride.offAmount \(formatVnd(amount)) \(discountUnit(type))"))
    } else if !discounts.isEmpty {
        parts.append(String(localized: "feeOverride.offCount \(discounts.count)"))
    }
    if type == FeeTypes.perSession, let rules = c.feeRules {
        if let on = own?.chargeExcused, on != rules.chargeExcused {
            parts.append(on ? String(localized: "feeOverride.excusedOn") : String(localized: "feeOverride.excusedOff"))
        }
        if let on = own?.chargeUnexcused, on != rules.chargeUnexcused {
            parts.append(on ? String(localized: "feeOverride.unexcusedOn") : String(localized: "feeOverride.unexcusedOff"))
        }
    }
    return parts.joined(separator: " · ")
}

/// Câu của banner "Còn điểm danh chưa gửi".
func waitingText(_ kind: ChangeKind, _ waiting: [WaitingSession]) -> String {
    let what = if waiting.count == 1, let name = waiting[0].className, let date = waiting[0].date {
        String(localized: "change.waitingOne \(name) \(dayMonth(date))")
    } else {
        String(localized: "change.waitingN \(waiting.count)")
    }
    let then = if waiting.contains(where: \.planLimited) {
        String(localized: "change.waitingPlan")
    } else {
        switch kind {
        case .leaveClass: String(localized: "change.waitingLeaveClass")
        case .return: String(localized: "change.waitingReturn")
        case .transfer: String(localized: "change.waitingTransfer")
        default: String(localized: "change.waitingLeave")
        }
    }
    return what + " " + then
}
