/// Dấu "chưa rõ kết quả" của một lần ghi thu: ghi xuống máy TRƯỚC khi gửi, xóa khi biết chắc kết quả.
/// `bodyJson` là đúng body đã gửi, gửi lại phải y nguyên cùng `idempotencyKey`. `createdAt`: mili giây, ngay trước lần gửi đầu.
struct PaymentAttempt: Equatable, Sendable, CustomStringConvertible, CustomReflectable {
    let invoiceId: String
    let studentId: String
    let invoiceCode: String?
    let idempotencyKey: String
    let bodyJson: String
    let createdAt: Int64

    /// Body có số tiền và ghi chú: không để lọt vào log.
    var description: String { "PaymentAttempt" }
    var customMirror: Mirror { Mirror(self, children: []) }
}

/// Mọi hàm ném khi không đọc, ghi được CSDL.
protocol PaymentAttemptStore: Sendable {
    /// Chỉ dấu của đúng người dùng và tenant này, cũ trước.
    func paymentAttempts(owner: OutboxOwner, studentId: String) async throws -> [PaymentAttempt]
    /// Ném khi hóa đơn đã có dấu: chưa ghi được dấu thì không được gửi.
    func addPaymentAttempt(owner: OutboxOwner, _ attempt: PaymentAttempt) async throws
    func removePaymentAttempt(_ idempotencyKey: String) async throws
}
