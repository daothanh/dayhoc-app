import SwiftUI

/// Màn đẩy [T06a] Nhập thủ công đang mở. Mỗi lần mở là một `id` mới (form mới).
struct AddStudentRoute: Identifiable, Hashable {
    let id = UUID()
    let classId: String
}

/// [T06a] Sheet Thêm học sinh: Nhập thủ công · Chọn từ danh bạ · Nhập từ Excel theo mẫu.
struct AddStudentSheet: View {
    let onManual: () -> Void
    let onComingSoon: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
            Text("classDetail.addStudentTitle").dhText(TeachHubTokens.Typo.h2)
            DhListRow(title: "addStudent.manual", onTap: onManual) { DhChevron() }
            // shortcut: danh bạ nhiều liên hệ và nhập Excel chưa làm (cần API nhập hàng loạt); báo "sắp có".
            DhListRow(title: "addStudent.contacts", onTap: onComingSoon) { DhChevron() }
            DhListRow(title: "addStudent.excel", subtitle: String(localized: "addStudent.excelHint"), onTap: onComingSoon) { DhChevron() }
        }
        .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
        .padding(.top, TeachHubTokens.Dimens.spacingSection)
        .padding(.bottom, TeachHubTokens.Dimens.spacingSection)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Giữ `StudentAdder` suốt đời của màn (NavigationStack dựng lại nội dung điểm đến khi cha cập nhật).
struct AddStudentHost: View {
    let onDone: () -> Void
    @State private var adder: StudentAdder

    init(app: AppModel, classId: String, onDone: @escaping () -> Void, onMessage: @escaping (String) -> Void) {
        self.onDone = onDone
        let adder = StudentAdder(api: OnboardingAPI(api: app.api))
        adder.classId = { classId }
        adder.onMessage = onMessage
        _adder = State(initialValue: adder)
    }

    var body: some View {
        AddStudentView(adder: adder, onDone: onDone)
    }
}

/// [T06a] Nhập thủ công: họ tên + SĐT phụ huynh, thêm từng em; "Xong" về lại T06 (T06 tự tải lại roster khi hiện).
struct AddStudentView: View {
    @Bindable var adder: StudentAdder
    let onDone: () -> Void

    var body: some View {
        // Đang tạo / ghi danh dở: chưa cho rời màn, kẻo học viên đã tạo mà không vào lớp.
        let locked = adder.busy || adder.enrollFailed
        VStack(spacing: 0) {
            DhAppBar(title: "classDetail.addStudentTitle", onBack: { if !locked { onDone() } }, leading: { EmptyView() }, trailing: { EmptyView() })
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    StudentEntryFields(adder: adder)
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
            }
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 8) {
                    if adder.enrollFailed {
                        Notice(message: "onboarding.studentNotEnrolled") { await adder.retryEnroll() }
                    }
                    DhBottomActionBar {
                        DhPrimaryButton(
                            title: adder.added.isEmpty ? "addStudent.done" : "addStudent.doneCount \(adder.added.count)",
                            identifier: "addStudent.done",
                            action: onDone
                        )
                        .disabled(locked)
                    }
                }
            }
        }
        .dhScreen()
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .studentDuplicateAlert(adder)
    }
}
