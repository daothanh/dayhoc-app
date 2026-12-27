import SwiftUI

/// Nội dung màn nhập mã (Figma M08), chưa gồm App Bar và nút gửi. `title`: việc cần mã. `busy`: đang gửi lệnh, khóa mọi thao tác.
struct OtpForm: View {
    let title: LocalizedStringKey
    /// Dòng dưới tiêu đề: thứ sẽ bị đổi, và cách VoiceOver đọc.
    var subtitle: (text: String, spoken: String)?
    let otp: OtpEntry
    let busy: Bool
    let onCode: (String) -> Void
    let onSendCode: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingPage) {
            Text(title).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
            if let subtitle {
                Text(subtitle.text).dhText(TeachHubTokens.Typo.bodyBold).foregroundStyle(colors.onSurface)
                    .accessibilityLabel(subtitle.spoken)
            }
            if otp.sending {
                note("login.sending")
            } else if otp.sentHere, let email = otp.email {
                note("otp.sentTo \(email)")
            }
            DhOtpField(
                code: Binding(get: { otp.code }, set: { onCode($0) }),
                length: OtpEntry.codeLength,
                locked: !otp.inputEnabled && !otp.codeRejected,
                error: otp.codeRejected,
                enabled: otp.inputEnabled && !busy
            )
            if otp.lockedFor > 0 {
                let body = String(localized: "otp.lockedActionBody")
                DhInfoBanner(title: "otp.lockedTitle", description: body, warning: true)
                    .accessibilityElement(children: .combine)
                    .announced(body)
            }
            if let failureText {
                Text(failureText)
                    .dhText(TeachHubTokens.Typo.caption)
                    .foregroundStyle(colors.error)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .announced(failureText)
                    .id(failureText)
            }
            resend.frame(maxWidth: .infinity)
        }
    }

    /// Chờ lâu (chạm giới hạn gửi) thì nói số phút; còn dưới một phút thì chỉ đếm ngược.
    private var limited: Bool { otp.failure == .sendLimited && otp.resendIn > OtpEntry.resendAfterSec }

    private var failureText: String? {
        switch otp.failure {
        case .wrong(let left): String(localized: "otp.invalidAttempts \(left)")
        case .expired: String(localized: "otp.expired")
        case .tooMany: String(localized: "otp.tooMany")
        case .sendFailed: String(localized: "otp.sendFailed")
        case .sendLimited: limited ? String(localized: "otp.sendLimited \(waitMinutes(otp.resendIn))") : nil
        case nil: nil
        }
    }

    @ViewBuilder private var resend: some View {
        if otp.sending || otp.failure == .tooMany || limited {
            EmptyView()
        } else if otp.lockedFor > 0 {
            countdown("otp.retryIn \(mmss(otp.lockedFor))")
        } else if otp.resendIn > 0 {
            countdown("otp.resendIn \(mmss(otp.resendIn))")
        } else {
            DhTextButton(
                title: otp.failure == .expired ? "otp.sendNew" : otp.failure == .sendFailed ? "retry" : "login.resend", action: onSendCode
            )
            .disabled(busy)
        }
    }

    private func note(_ key: LocalizedStringKey) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurfaceVariant)
    }

    private func countdown(_ key: LocalizedStringKey) -> some View {
        Text(key).dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
    }
}
