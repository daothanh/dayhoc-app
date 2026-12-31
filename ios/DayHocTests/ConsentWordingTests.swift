import SwiftUI
import Testing
import UIKit
@testable import DayHoc

/// Nhãn "Lý do cá nhân" đọc được trọn ở màn hẹp và chữ lớn, cùng ca với `ConsentWordingTest` và `AttendanceNoteFlowsTest` bên Android.
@MainActor struct ConsentWordingTests {
    private func render(_ view: some View, _ width: CGFloat, _ size: DynamicTypeSize) throws -> CGImage {
        try #require(ImageRenderer(content: view.environment(\.dynamicTypeSize, size).frame(width: width)).cgImage)
    }

    private func pixels(_ image: CGImage) throws -> Data { try #require(image.dataProvider?.data) as Data }

    private func reasons(_ first: String, _ width: CGFloat, _ size: DynamicTypeSize) throws -> Data {
        try pixels(render(
            DhSegmented(options: [first] + [AbsenceReason.family, .other].map { String(localized: $0.label) }, selectedIndex: 0, wrap: true, onSelect: { _ in })
                .padding(.vertical, 10).padding(.horizontal, TeachHubTokens.Dimens.spacingPage),
            width, size
        ))
    }

    /// Chữ bị cắt thành "…" thì đổi chữ cuối không đổi hình.
    @Test(arguments: [320, 360, 375, 390] as [CGFloat], [DynamicTypeSize.large, .xLarge, .xxLarge, .xxxLarge, .accessibility5])
    func reasonIsNotCutInPicker(width: CGFloat, size: DynamicTypeSize) throws {
        let label = String(localized: AbsenceReason.sick.label)
        #expect(label == "Lý do cá nhân")
        #expect(try reasons(label, width, size) != reasons(label.dropLast() + "m", width, size))
    }

    /// Không đủ chỗ một dòng thì lý do xuống dòng, hàng cao lên; bị cắt thì hàng cao như khi rộng.
    @Test(arguments: [320, 360, 375] as [CGFloat], [DynamicTypeSize.large, .xxLarge, .accessibility5])
    func parentReasonWrapsInAttendanceRow(width: CGFloat, size: DynamicTypeSize) throws {
        #expect(try render(row(note: nil), width, size).height > render(row(note: nil), 2000, size).height)
    }

    /// Có cả báo vắng và ghi chú: ghi chú nằm ở dòng riêng, không chen vào dòng lý do.
    @Test(arguments: [DynamicTypeSize.large, .accessibility5])
    func parentReasonAndNoteBothShow(size: DynamicTypeSize) throws {
        #expect(try render(row(note: "Học bù"), 375, size).height > render(row(note: nil), 375, size).height)
    }

    /// Có lề trang như trên màn T04.
    private func row(note: String?) -> some View {
        StudentRow(row: AttRow(studentId: "s1", name: "An", status: .excused, note: note, parentReported: true, parentReason: "sick"),
                   expanded: false, enabled: true, onToggle: {}, onSelect: { _ in }, onNote: { _ in })
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
    }
}
