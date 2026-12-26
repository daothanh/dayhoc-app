package vn.dayhoc.app.core.localdb

import vn.dayhoc.app.teacher.attendance.OutboxOwner

/**
 * Dấu "chưa rõ kết quả" của một lần ghi thu: ghi xuống máy TRƯỚC khi gửi, xóa khi biết chắc kết quả.
 * [bodyJson] là đúng body đã gửi, gửi lại phải y nguyên cùng [idempotencyKey]. [createdAt]: mili giây, ngay trước lần gửi đầu.
 */
data class PaymentAttempt(
    val invoiceId: String,
    val studentId: String,
    val invoiceCode: String?,
    val idempotencyKey: String,
    val bodyJson: String,
    val createdAt: Long,
) {
    /** Body có số tiền và ghi chú: không để lọt vào log. */
    override fun toString() = "PaymentAttempt"
}

/** Mọi hàm ném khi không đọc, ghi được CSDL. */
interface PaymentAttemptStore {
    /** Chỉ dấu của đúng người dùng và tenant này, cũ trước. */
    suspend fun paymentAttempts(owner: OutboxOwner, studentId: String): List<PaymentAttempt>

    /** Ném khi hóa đơn đã có dấu: chưa ghi được dấu thì không được gửi. */
    suspend fun addPaymentAttempt(owner: OutboxOwner, attempt: PaymentAttempt)
    suspend fun removePaymentAttempt(idempotencyKey: String)
}
