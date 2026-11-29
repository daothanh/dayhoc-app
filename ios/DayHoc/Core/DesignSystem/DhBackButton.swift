import SwiftUI

/// Nút lùi của App Bar Detail (Figma `Navigation/App Bar`): icon Solar `ic_arrow_back` trong `DhIconButton`.
/// App Bar `Modal` dùng `ic_close` (✕) và nhãn "Đóng".
struct DhBackButton: View {
    var icon = "ic_arrow_back"
    var label: LocalizedStringKey = "back"
    let action: () -> Void

    var body: some View { DhIconButton(icon: icon, label: label, action: action) }
}
