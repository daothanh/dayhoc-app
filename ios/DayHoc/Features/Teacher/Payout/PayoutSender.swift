import Foundation

enum PayoutOp: Equatable {
    case add(id: String)
    case edit(PayoutAccountDTO)
    /// `current`: tài khoản chính sẽ bị thay.
    case makePrimary(PayoutAccountDTO, current: PayoutAccountDTO?)
    /// `successor` khác `nil`: xóa tài khoản chính, tài khoản này lên thay, cần mã.
    case delete(PayoutAccountDTO, successor: PayoutAccountDTO?, last: Bool)
}

/// Một lệnh ghi: gửi lại luôn đúng `key` và nội dung cũ.
@MainActor
final class PayoutCommand {
    let op: PayoutOp
    let write: PayoutWrite
    let key = UUID().uuidString.lowercased()
    /// Có lần gửi mất phản hồi mà server có thể đã nhận.
    var maybeSent = false
    /// Server đã từ chối nhưng chưa tải lại được danh sách để đối chiếu.
    var refusal: APIError?

    init(op: PayoutOp, write: PayoutWrite) {
        self.op = op
        self.write = write
    }
}

enum SendResult: Equatable {
    case done
    /// Chắc chắn chưa làm gì: chưa rời máy hoặc phiên chưa làm mới được.
    case notSent
    case unknown
    /// Server trả lời là không làm. Kết quả thành công được lưu cùng giao dịch với khóa nên gửi lại mà bị từ chối là chưa lưu.
    case refused(APIError)
}

/// Gửi lệnh có mã xác nhận: tự kèm token, chỉ làm mới phiên khi 401 không phải do sai mã. Cùng luật với `PayoutSender` bên Android.
@MainActor
struct PayoutSender {
    let tokens: any TokenStore
    /// Làm mới phiên cho token vừa bị từ chối; ném = không được.
    let refresh: @MainActor (String) async throws -> Void
    /// Gửi đúng một lần; `nil` = xong.
    let write: @MainActor (_ write: PayoutWrite, _ key: String, _ token: String) async throws -> SendFailure?

    func send(_ command: PayoutCommand) async -> SendResult {
        var refreshed = false
        while true {
            guard let token = tokens.load()?.accessToken else { return unsure(command) }
            let failure: SendFailure?
            do {
                failure = try await write(command.write, command.key, token)
            } catch {
                // URLSession hủy giữa chừng: có thể đã gửi.
                failure = SendFailure(APIError(kind: .invalidResponse))
            }
            guard let failure else { return .done }
            if failure.maybeApplied { command.maybeSent = true }
            let error = failure.error
            guard error.kind == .http else { return unsure(command) }
            if error.code == "OTP_INVALID" || error.code == "OTP_LOCKED" { return .refused(error) }
            switch error.status {
            case 401:
                if refreshed { return unsure(command) }
                do { try await refresh(token) } catch { return unsure(command) }
                refreshed = true
            case 429: return command.maybeSent ? .unknown : .refused(error)
            // 403 bị chặn trước khi server tra khóa: không nói gì về lần gửi trước.
            case 403 where command.maybeSent: return .unknown
            default: return error.retryable || (error.code == nil && command.maybeSent) ? unsure(command) : .refused(error)
            }
        }
    }

    private func unsure(_ command: PayoutCommand) -> SendResult { command.maybeSent ? .unknown : .notSent }
}
