import Observation
import SwiftUI

/// Chữ của hộp thoại bỏ thay đổi có sẵn ở từng màn.
enum DiscardPrompt {
    case form, attendance, absence, payout
    /// Lệnh đã gửi mà chưa biết kết quả: không nói là sẽ không được lưu.
    case sent
    /// Link mời đã tạo mà chưa chia sẻ: server không trả lại lần hai.
    case links

    var title: LocalizedStringKey {
        switch self {
        case .form, .sent: "discardChanges.title"
        case .attendance: "attendance.discard.title"
        case .absence: "absence.discard.title"
        case .payout: "payout.discardTitle"
        case .links: "inviteAll.promptTitle"
        }
    }

    var body: LocalizedStringKey {
        switch self {
        case .form, .payout: "discardChanges.body"
        case .attendance: "attendance.discard.body"
        case .absence: "absence.discard.body"
        case .sent: "discardChanges.sentBody"
        case .links: "inviteAll.promptBody"
        }
    }

    var stay: LocalizedStringKey {
        switch self {
        case .form, .sent: "discardChanges.keep"
        case .attendance, .payout: "attendance.discard.stay"
        case .absence: "absence.discard.stay"
        case .links: "studentEdit.leaveStay"
        }
    }

    var discard: LocalizedStringKey {
        switch self {
        case .form, .sent: "discardChanges.confirm"
        case .attendance: "attendance.discard.confirm"
        case .absence: "absence.discard.confirm"
        case .payout: "payout.discardConfirm"
        case .links: "studentEdit.leaveConfirm"
        }
    }
}

/// Nội dung chưa lưu của các màn đang mở, để thứ sắp thay cả màn (nhận lời mời) hỏi trước.
@Observable @MainActor
final class UnsavedChanges {
    static let shared = UnsavedChanges()

    struct Mark: Equatable {
        /// Rời màn sẽ mất dữ liệu.
        var unsaved: Bool
        /// Đang gửi lên server.
        var saving: Bool
        var prompt = DiscardPrompt.form
    }

    private var marks: [(id: ObjectIdentifier, mark: Mark)] = []

    /// `nil` = không có gì để mất. Màn mở sau cùng được hỏi.
    var prompt: DiscardPrompt? { marks.last { $0.mark.unsaved }?.mark.prompt }

    /// Có form đang gửi: chờ xong hẵng thay màn, vì chưa biết dữ liệu có được lưu không.
    var saving: Bool { marks.contains { $0.mark.saving } }

    func set(_ mark: Mark, for id: ObjectIdentifier) {
        if let i = marks.firstIndex(where: { $0.id == id }) {
            if marks[i].mark != mark { marks[i].mark = mark }
        } else {
            marks.append((id, mark))
        }
    }

    func remove(_ id: ObjectIdentifier) { marks.removeAll { $0.id == id } }
}

extension View {
    /// Mỗi màn khai đúng một lần, tính từ state, kể cả cho sheet và hộp thoại của nó. Dấu sống tới khi màn bị bỏ hẳn:
    /// màn bị che (push mở Thông báo phủ lên) vẫn còn dữ liệu để mất.
    func reportUnsaved(_ unsaved: Bool, saving: Bool, _ prompt: DiscardPrompt = .form) -> some View {
        background(UnsavedReporter(mark: .init(unsaved: unsaved, saving: saving, prompt: prompt)))
    }
}

/// UIView vì `onDisappear` chạy cả khi màn chỉ bị che; `dismantleUIView` chỉ chạy khi màn bị bỏ.
private struct UnsavedReporter: UIViewRepresentable {
    let mark: UnsavedChanges.Mark

    final class Coordinator {}

    func makeCoordinator() -> Coordinator { Coordinator() }
    func makeUIView(context: Context) -> UIView { UIView() }

    /// Ghi sau lượt dựng giao diện này: đổi state giữa lượt thì SwiftUI bỏ qua. Giữ `coordinator` tới lúc đó để id không bị dùng lại.
    func updateUIView(_ view: UIView, context: Context) {
        let (coordinator, mark) = (context.coordinator, mark)
        DispatchQueue.main.async { UnsavedChanges.shared.set(mark, for: ObjectIdentifier(coordinator)) }
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        DispatchQueue.main.async { UnsavedChanges.shared.remove(ObjectIdentifier(coordinator)) }
    }
}
