package vn.dayhoc.app.shell

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.otp.OtpEntry
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.teacher.today.OutboxSessions

sealed interface DeleteStep {
    /** M04. */
    data object Warning : DeleteStep

    /** M06: còn [count] buổi chưa đồng bộ. */
    data class Unsynced(val count: Int) : DeleteStep

    /** M05: [count] `null` khi server báo còn lớp mà không đếm được. */
    data class ActiveClasses(val count: Int?) : DeleteStep
    data object HasStaff : DeleteStep

    /** M08. */
    data object Code : DeleteStep

    /** M09. */
    data class Unconfirmed(val signedIn: Boolean) : DeleteStep
}

/** M07: hỏi bỏ điểm danh của [count] buổi server không nhận. */
data class DropRequest(val sessions: Set<String>, val awaitingUpgrade: Boolean) {
    val count get() = sessions.size
}

enum class DeleteFailure { Network, Other }

data class DeleteAccountUiState(
    val step: DeleteStep = DeleteStep.Warning,
    /** Mọi vai trò đang có, tải mới từ server; `null` = chưa tải được. */
    val roles: List<String>? = null,
    /** Tải cùng [roles]: câu cảnh báo nêu đúng tài khoản sắp xóa. */
    val email: String? = null,
    /** M04: không tải được vai trò hoặc không kiểm tra được. */
    val failure: DeleteFailure? = null,
    /** Đang kiểm tra (M04), đồng bộ (M06) hoặc gửi lại lệnh xóa (M09). */
    val checking: Boolean = false,
    /** M06, M09: vừa bấm nút mà điểm danh vẫn chưa gửi được. */
    val syncFailed: Boolean = false,
    val drop: DropRequest? = null,
    /** M06, M09: số buổi vừa bị bỏ khi đồng bộ vì đã hủy hoặc quá hạn sửa; người dùng bấm tiếp mới đi tiếp. */
    val unsendable: Int = 0,
    /** M08: đang gửi lệnh xóa. Khóa lùi. */
    val deleting: Boolean = false,
    /** M08: server từ chối vì lý do khác, chưa xóa gì. */
    val rejected: Boolean = false,
) {
    val failed get() = failure != null
    val canGoBack get() = !deleting && !(step is DeleteStep.Unconfirmed && (checking || !step.signedIn))
}

/** [T16] Xóa tài khoản: cảnh báo → điểm danh chưa gửi → lớp đang hoạt động → mã → xóa. */
class DeleteAccountViewModel(
    private val loadRoles: suspend () -> List<String>,
    private val loadEmail: suspend () -> String,
    sendOtp: suspend (email: String) -> Unit,
    private val countActiveClasses: suspend () -> Int,
    /** Điểm danh chưa đồng bộ của người này ở mọi tenant. */
    private val unsynced: suspend () -> OutboxSessions,
    /** Gửi điểm danh; trả các buổi bị bỏ vì đã hủy hoặc quá hạn sửa. */
    private val sync: suspend () -> Set<String>,
    private val deletion: AccountDeletion,
    sessionExpired: StateFlow<Boolean>,
    now: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    // Lệnh trước chưa rõ kết quả: về đúng M09.
    private val _state = MutableStateFlow(
        DeleteAccountUiState(step = if (deletion.pending.value) DeleteStep.Unconfirmed(signedIn = true) else DeleteStep.Warning),
    )
    val state: StateFlow<DeleteAccountUiState> = _state.asStateFlow()

    val otp = OtpEntry(viewModelScope, { _state.value.email ?: loadEmail() }, sendOtp, now)

    /** Buổi người dùng đã đồng ý bỏ ở M07. Chỉ xóa khỏi máy khi tài khoản đã xóa xong. */
    private var dropped: Set<String> = emptySet()

    /** Buổi bị bỏ khi đồng bộ mà người dùng chưa đọc thông báo. */
    private var unsendable: Set<String> = emptySet()

    private var checkJob: Job? = null
    private var rolesJob: Job? = null

    init {
        loadRoles()
        viewModelScope.launch {
            sessionExpired.collect { expired ->
                if (expired) _state.update { if (it.step is DeleteStep.Unconfirmed) it.copy(step = DeleteStep.Unconfirmed(false)) else it }
            }
        }
    }

    private fun loadRoles() {
        if (rolesJob?.isActive == true) return
        _state.update { it.copy(failure = null) }
        rolesJob = viewModelScope.launch {
            try {
                val roles = loadRoles.invoke()
                val email = loadEmail()
                _state.update { it.copy(roles = roles, email = email) }
            } catch (e: ApiError) {
                _state.update { it.copy(failure = failureOf(e)) }
            }
        }
    }

    /** "Thử lại" ở M04. */
    fun retry() = if (_state.value.roles == null) loadRoles() else proceed()

    /** "Tiếp tục" ở M04: chỉ kiểm tra, còn điểm danh chờ gửi thì hỏi ở M06. */
    fun proceed() {
        if (_state.value.roles != null) check(flush = false)
    }

    /** "Đồng bộ ngay" ở M06. */
    fun syncNow() = check(flush = true)

    /** "Tiếp tục" ở M06 sau khi đã đọc là có buổi không gửi được. */
    fun continueWithoutUnsendable() {
        if (_state.value.checking) return
        unsendable = emptySet()
        check(flush = false)
    }

    /** "Kiểm tra lại" ở M09. */
    fun recheck() {
        if (_state.value.checking) return
        if (_state.value.unsendable > 0) unsendable = emptySet()
        runCheck {
            // Rời M09 rồi điểm danh tiếp thì gửi trước đã, vì lệnh cũ có thể xóa thật ở lần gửi lại này.
            val left = unsynced()
            if (left.pending.isNotEmpty()) unsendable += sync()
            if (attendanceSettled(flushed = true)) handle(deletion.resend())
        }
    }

    fun keepAttendance() = _state.update { it.copy(drop = null) }

    fun dropAttendance() {
        dropped = _state.value.drop?.sessions ?: return
        _state.update { it.copy(drop = null) }
        if (_state.value.step is DeleteStep.Unconfirmed) recheck() else check(flush = false)
    }

    /** Chỉ nút "Xóa tài khoản" ở M08 gọi. */
    fun delete() {
        val code = otp.state.value
        val s = _state.value
        if (s.step != DeleteStep.Code || s.deleting || !code.canSubmit) return
        _state.update { it.copy(deleting = true, rejected = false) }
        viewModelScope.launch { handle(deletion.start(code.code)) }
    }

    fun onCodeChange(input: String) {
        if (_state.value.deleting) return
        _state.update { it.copy(rejected = false) }
        otp.onCodeChange(input)
    }

    fun resendCode() {
        if (!_state.value.deleting) otp.sendCode()
    }

    /** `false` = không còn bước nào phía trước, màn tự đóng. */
    fun back(): Boolean {
        val s = _state.value
        if (!s.canGoBack) return true
        if (s.step == DeleteStep.Warning || s.step is DeleteStep.Unconfirmed) return false
        checkJob?.cancel()
        otp.close()
        _state.update { DeleteAccountUiState(roles = it.roles, email = it.email) }
        return true
    }

    private fun check(flush: Boolean) {
        if (_state.value.checking) return
        runCheck {
            if (flush) unsendable += sync()
            // Điểm danh trước, lớp sau: không để lưu trữ lớp khi còn điểm danh chưa gửi.
            if (!attendanceSettled(flush)) return@runCheck
            val classes = if (Roles.TEACHER in _state.value.roles.orEmpty()) countActiveClasses() else 0
            if (classes > 0) {
                _state.update { it.copy(step = DeleteStep.ActiveClasses(classes)) }
            } else {
                _state.update { it.copy(step = DeleteStep.Code, rejected = false) }
                otp.open()
            }
        }
    }

    private fun runCheck(block: suspend () -> Unit) {
        _state.update { it.copy(checking = true, failure = null, syncFailed = false) }
        checkJob = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Không kiểm tra được thì không đi tiếp. M09 giữ nguyên màn, bấm lại được.
                _state.update { if (it.step is DeleteStep.Unconfirmed) it else it.copy(step = DeleteStep.Warning, failure = failureOf(e)) }
            } finally {
                _state.update { it.copy(checking = false) }
            }
        }
    }

    private fun failureOf(e: Exception) =
        if (e == ApiError.Network || e == ApiError.Timeout) DeleteFailure.Network else DeleteFailure.Other

    /** `true` khi không còn điểm danh nào ngoài phần người dùng đã đồng ý bỏ; ngược lại hiện M06 hoặc M07. */
    private suspend fun attendanceSettled(flushed: Boolean): Boolean {
        val left = unsynced()
        val refused = left.failed + left.awaitingUpgrade
        if (left.waiting.isEmpty() && unsendable.isEmpty() && dropped.containsAll(refused)) return true
        val told = if (left.waiting.isEmpty()) unsendable else emptySet()
        _state.update {
            it.copy(
                step = it.step as? DeleteStep.Unconfirmed ?: DeleteStep.Unsynced((left.pending + told).size),
                unsendable = told.size,
                syncFailed = flushed && left.waiting.isNotEmpty(),
                // Chỉ hỏi bỏ khi mọi lô gửi được đã gửi xong và đã đọc buổi nào không gửi được.
                drop = if (left.waiting.isEmpty() && told.isEmpty()) DropRequest(refused, awaitingUpgrade = left.failed.isEmpty()) else null,
            )
        }
        return false
    }

    private suspend fun handle(result: DeletionResult) {
        val step = when (result) {
            // Giữ màn khóa: gốc điều hướng thấy `AccountDeletion.completed` và về Đăng nhập.
            DeletionResult.Deleted -> return
            is DeletionResult.Unconfirmed -> DeleteStep.Unconfirmed(result.signedIn)
            is DeletionResult.Blocked -> when (result.by) {
                DeletionBlock.Staff -> DeleteStep.HasStaff
                DeletionBlock.Classes -> DeleteStep.ActiveClasses(
                    try {
                        countActiveClasses().takeIf { it > 0 }
                    } catch (e: ApiError) {
                        null
                    },
                )
            }
            is DeletionResult.WrongCode, is DeletionResult.Locked, DeletionResult.Rejected -> DeleteStep.Code
        }
        if (result is DeletionResult.WrongCode) otp.rejected(result.attemptsLeft)
        if (result is DeletionResult.Locked) otp.locked(result.seconds)
        _state.update { it.copy(step = step, deleting = false, unsendable = 0, rejected = result == DeletionResult.Rejected) }
    }
}
