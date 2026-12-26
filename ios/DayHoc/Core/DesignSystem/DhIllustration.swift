import SwiftUI

/// Loại minh hoạ của Figma Display/Illustration; thêm loại mới bằng một glyph template trong Assets.
enum DhIllustrationType {
    case calendar
    /// Glyph lệch 4 lên trái nhường chỗ cho badge dấu cộng ở góc dưới phải.
    case calendarPlus
    /// Chuông (SF Symbol `bell`, cùng glyph với `DhBellButton`) cho Empty của Thông báo.
    case bell
    /// Sổ (SF Symbol `book.closed`) cho Empty của tab Lớp (I02). shortcut: thay bằng glyph Notebook của DS khi xuất bộ icon.
    case notebook
    /// Mũ tốt nghiệp (SF Symbol `graduationcap`) cho P05 Phụ huynh chưa kết nối lớp.
    case student
    /// Ví (glyph `nav.wallet` của Bottom Nav) cho P03 Chưa có hóa đơn.
    case wallet
    /// Lỗi, chưa rõ kết quả (M09): tông lỗi, đĩa trắng viền liền.
    case error
    /// Đang chờ (M06): đĩa trắng viền đứt.
    case pending

    fileprivate var glyph: String {
        switch self {
        case .error: "ill_error"
        case .pending: "ill_pending"
        default: "ill_calendar_blank"
        }
    }
    fileprivate var glyphShift: CGFloat { self == .calendarPlus ? -4 : 0 }
    fileprivate var hasBadge: Bool { self == .calendarPlus }
}

/// Minh hoạ 120×120 (Figma Display/Illustration): nền `primaryContainer`, đĩa `primary` 76 ở giữa,
/// glyph 40 màu `onPrimary`; `.error`, `.pending`: đĩa `surface` có viền, glyph theo tông; `.calendarPlus` thêm badge 30 nền `onPrimary` chứa dấu cộng 16 màu `primary`. Màu theo theme nên tự đổi Light/Dark.
struct DhIllustration: View {
    let type: DhIllustrationType

    @Environment(\.dhColors) private var colors

    @ViewBuilder private var glyph: some View {
        if type == .bell {
            Image(systemName: "bell").resizable().scaledToFit()
        } else if type == .notebook {
            Image(systemName: "book.closed").resizable().scaledToFit()
        } else if type == .student {
            Image(systemName: "graduationcap").resizable().scaledToFit()
        } else if type == .wallet {
            Image("nav.wallet").renderingMode(.template).resizable().scaledToFit()
        } else {
            Image(type.glyph).renderingMode(.template).resizable()
        }
    }

    @ViewBuilder private var disc: some View {
        switch type {
        case .error:
            Circle().fill(colors.surface).strokeBorder(colors.error, lineWidth: 2)
        case .pending:
            // Viền đứt 6-4, chia đều 24 nét để không lệch chỗ nối.
            let step = 2 * CGFloat.pi * 37 / 24
            Circle().fill(colors.surface)
                .strokeBorder(colors.outline, style: StrokeStyle(lineWidth: 2, dash: [step * 0.6, step * 0.4], dashPhase: step * 0.3))
        default:
            Circle().fill(colors.primary)
        }
    }

    var body: some View {
        ZStack {
            disc.frame(width: 76, height: 76)
            glyph
                .frame(width: 40, height: 40)
                .foregroundStyle(type == .error ? colors.onErrorContainer : type == .pending ? colors.onSurface : colors.onPrimary)
                .offset(x: type.glyphShift, y: type.glyphShift)
            if type.hasBadge {
                ZStack {
                    Circle().fill(colors.onPrimary)
                    Image("ill_plus").renderingMode(.template).resizable().frame(width: 16, height: 16)
                        .foregroundStyle(colors.primary)
                }
                .frame(width: 30, height: 30)
                .offset(x: 31, y: 31) // tâm badge ở (91,91) trong khung 120
            }
        }
        .frame(width: 120, height: 120)
        .background(type == .error ? colors.errorContainer : colors.primaryContainer, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.sheetRadius))
        .accessibilityHidden(true)
    }
}
