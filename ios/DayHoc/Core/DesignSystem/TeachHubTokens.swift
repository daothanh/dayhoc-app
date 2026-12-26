// File sinh bởi tool/gen_tokens.py từ tokens/teachhub.tokens.json. Không sửa tay.
import SwiftUI

enum TeachHubTokens {
    enum Light {
        static let primary = Color(red: 189 / 255, green: 255 / 255, blue: 62 / 255)
        static let onPrimary = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let primaryContainer = Color(red: 247 / 255, green: 255 / 255, blue: 230 / 255)
        static let onPrimaryContainer = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let secondaryContainer = Color(red: 247 / 255, green: 255 / 255, blue: 230 / 255)
        static let onSecondaryContainer = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let secondary = Color(red: 79 / 255, green: 115 / 255, blue: 0 / 255)
        static let onSecondary = Color(red: 255 / 255, green: 255 / 255, blue: 255 / 255)
        static let error = Color(red: 198 / 255, green: 40 / 255, blue: 40 / 255)
        static let errorContainer = Color(red: 253 / 255, green: 236 / 255, blue: 236 / 255)
        static let onErrorContainer = Color(red: 163 / 255, green: 31 / 255, blue: 31 / 255)
        static let surface = Color(red: 255 / 255, green: 255 / 255, blue: 255 / 255)
        static let onSurface = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let onSurfaceVariant = Color(red: 82 / 255, green: 82 / 255, blue: 76 / 255)
        static let surfaceContainerLow = Color(red: 240 / 255, green: 240 / 255, blue: 235 / 255)
        static let surfaceContainerHighest = Color(red: 228 / 255, green: 228 / 255, blue: 222 / 255)
        static let outline = Color(red: 140 / 255, green: 140 / 255, blue: 132 / 255)
        static let outlineVariant = Color(red: 228 / 255, green: 228 / 255, blue: 222 / 255)
        static let inverseSurface = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let onInverseSurface = Color(red: 255 / 255, green: 255 / 255, blue: 255 / 255)
        static let surfaceTint = Color(red: 255 / 255, green: 255 / 255, blue: 255 / 255)
        static let scaffoldBackground = Color(red: 247 / 255, green: 247 / 255, blue: 244 / 255)
        static let divider = Color(red: 240 / 255, green: 240 / 255, blue: 235 / 255)
        static let buttonBorder = Color(red: 211 / 255, green: 211 / 255, blue: 203 / 255)
        static let primaryColor = Color(red: 189 / 255, green: 255 / 255, blue: 62 / 255)
        static let successColor = Color(red: 4 / 255, green: 120 / 255, blue: 87 / 255)
        static let warningColor = Color(red: 161 / 255, green: 92 / 255, blue: 7 / 255)
        static let infoColor = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let placeholderColor = Color(red: 107 / 255, green: 107 / 255, blue: 100 / 255)
        static let sectionHeaderBackground = Color(red: 240 / 255, green: 240 / 255, blue: 235 / 255)
        static let sectionHeaderForeground = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let focusRingColor = Color(red: 79 / 255, green: 115 / 255, blue: 0 / 255)
        static let mediaBackground = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let onMedia = Color(red: 255 / 255, green: 255 / 255, blue: 255 / 255)
    }
    enum Dark {
        static let primary = Color(red: 189 / 255, green: 255 / 255, blue: 62 / 255)
        static let onPrimary = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let primaryContainer = Color(red: 30 / 255, green: 38 / 255, blue: 16 / 255)
        static let onPrimaryContainer = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
        static let secondaryContainer = Color(red: 30 / 255, green: 38 / 255, blue: 16 / 255)
        static let onSecondaryContainer = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
        static let secondary = Color(red: 189 / 255, green: 255 / 255, blue: 62 / 255)
        static let onSecondary = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let error = Color(red: 239 / 255, green: 68 / 255, blue: 68 / 255)
        static let errorContainer = Color(red: 45 / 255, green: 18 / 255, blue: 18 / 255)
        static let onErrorContainer = Color(red: 252 / 255, green: 165 / 255, blue: 165 / 255)
        static let surface = Color(red: 23 / 255, green: 23 / 255, blue: 22 / 255)
        static let onSurface = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
        static let onSurfaceVariant = Color(red: 180 / 255, green: 180 / 255, blue: 172 / 255)
        static let surfaceContainerLow = Color(red: 31 / 255, green: 31 / 255, blue: 29 / 255)
        static let surfaceContainerHighest = Color(red: 42 / 255, green: 42 / 255, blue: 39 / 255)
        static let outline = Color(red: 107 / 255, green: 107 / 255, blue: 100 / 255)
        static let outlineVariant = Color(red: 52 / 255, green: 52 / 255, blue: 47 / 255)
        static let inverseSurface = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
        static let onInverseSurface = Color(red: 31 / 255, green: 31 / 255, blue: 31 / 255)
        static let surfaceTint = Color(red: 23 / 255, green: 23 / 255, blue: 22 / 255)
        static let scaffoldBackground = Color(red: 15 / 255, green: 15 / 255, blue: 14 / 255)
        static let divider = Color(red: 31 / 255, green: 31 / 255, blue: 29 / 255)
        static let buttonBorder = Color(red: 107 / 255, green: 107 / 255, blue: 100 / 255)
        static let primaryColor = Color(red: 189 / 255, green: 255 / 255, blue: 62 / 255)
        static let successColor = Color(red: 110 / 255, green: 231 / 255, blue: 183 / 255)
        static let warningColor = Color(red: 252 / 255, green: 211 / 255, blue: 77 / 255)
        static let infoColor = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
        static let placeholderColor = Color(red: 140 / 255, green: 140 / 255, blue: 132 / 255)
        static let sectionHeaderBackground = Color(red: 31 / 255, green: 31 / 255, blue: 29 / 255)
        static let sectionHeaderForeground = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
        static let focusRingColor = Color(red: 189 / 255, green: 255 / 255, blue: 62 / 255)
        static let mediaBackground = Color(red: 15 / 255, green: 15 / 255, blue: 14 / 255)
        static let onMedia = Color(red: 242 / 255, green: 242 / 255, blue: 238 / 255)
    }
    enum Dimens {
        static let cardRadius: CGFloat = 14
        static let buttonRadius: CGFloat = 14
        static let fieldRadius: CGFloat = 12
        static let controlRadius: CGFloat = 14
        static let dialogRadius: CGFloat = 20
        static let sheetRadius: CGFloat = 28
        static let tagRadius: CGFloat = 999
        static let badgeRadius: CGFloat = 999
        static let pillRadius: CGFloat = 999
        static let checkboxRadius: CGFloat = 3
        static let spacingInline: CGFloat = 4
        static let spacingControl: CGFloat = 8
        static let spacingContent: CGFloat = 12
        static let spacingSection: CGFloat = 24
        static let spacingPage: CGFloat = 16
        static let spacingPageLarge: CGFloat = 24
        static let focusRingWidth: CGFloat = 2
        static let touchTarget: CGFloat = 44
        static let toastBottomInset: CGFloat = 96
        static let buttonElevation: CGFloat = 0
        static let appBarElevation: CGFloat = 0
    }
    /// Text style DayHoc (Figma). Dựng Font ở Theme.swift.
    enum Typo {
        struct Spec {
            let fontSize: CGFloat
            let lineHeight: CGFloat
            let fontWeight: Int
            let letterSpacing: CGFloat
        }

        static let h1 = Spec(fontSize: 20, lineHeight: 28, fontWeight: 600, letterSpacing: -0.3)
        static let h2 = Spec(fontSize: 17, lineHeight: 24, fontWeight: 600, letterSpacing: -0.17)
        static let h3 = Spec(fontSize: 15, lineHeight: 22, fontWeight: 600, letterSpacing: -0.075)
        static let body = Spec(fontSize: 14, lineHeight: 20, fontWeight: 400, letterSpacing: 0)
        static let bodyBold = Spec(fontSize: 14, lineHeight: 20, fontWeight: 600, letterSpacing: 0)
        static let label = Spec(fontSize: 12, lineHeight: 16, fontWeight: 500, letterSpacing: 0)
        static let caption = Spec(fontSize: 12, lineHeight: 16, fontWeight: 400, letterSpacing: 0)
        static let button = Spec(fontSize: 15, lineHeight: 20, fontWeight: 600, letterSpacing: 0)
        static let buttonSmall = Spec(fontSize: 13, lineHeight: 18, fontWeight: 600, letterSpacing: 0)
        static let section = Spec(fontSize: 12, lineHeight: 16, fontWeight: 600, letterSpacing: 0.6)
    }
}
