package vn.dayhoc.app.teacher.plan

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.network.neverLeftDevice
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack

private const val BUSY_RETRIES = 3
private const val BUSY_WAIT_MS = 2_000L

/** Server còn đang xử lý lần gửi trước cùng khóa: chờ rồi gửi lại, vẫn vậy thì ném lỗi. Bọc trong [IdempotencyKeys.run] để giữ khóa. */
suspend fun <T> waitInProgress(onWait: () -> Unit = {}, call: suspend () -> T): T {
    repeat(BUSY_RETRIES) {
        try {
            return call()
        } catch (e: ApiError.Http) {
            if (e.code != ApiError.IDEMPOTENCY_IN_PROGRESS) throw e
            onWait()
            delay(BUSY_WAIT_MS)
        }
    }
    return call()
}

/** `usage` là gói vừa tải lại; `null` = tải lại lỗi. */
sealed interface TrialResult {
    /** Đang là Pro hoặc đang thử, kể cả khi máy khác vừa bật. */
    data class Active(val usage: PlanUsageDto) : TrialResult
    data class Used(val usage: PlanUsageDto?) : TrialResult
    data class Stale(val usage: PlanUsageDto?) : TrialResult
    data class Failed(val problem: TrialProblem) : TrialResult
}

/** Đọc gói và bật dùng thử; mỗi màn một bản, giữ khóa của lệnh bật thử tới khi rõ kết quả. [onPro]: vừa có Pro. */
class PlanClient(private val api: PlanApi, private val onPro: () -> Unit) {
    private val keys = IdempotencyKeys()

    /** Có lần bật thử mất phản hồi. */
    var unsure = false
        private set

    suspend fun usage(): PlanUsageDto = apiCall { api.planUsage() }

    private suspend fun usageOrNull(): PlanUsageDto? = try {
        usage()
    } catch (e: ApiError) {
        null
    }

    /** [onWait]: server đang xử lý lần trước, app tự gửi lại. */
    suspend fun startTrial(onWait: () -> Unit = {}): TrialResult {
        var unsent = false
        return try {
            active(
                keys.run("trial", Unit) { key ->
                    waitInProgress(onWait = {
                        unsure = true
                        onWait()
                    }) {
                        apiCall {
                            try {
                                api.startTrial(key)
                            } catch (e: IOException) {
                                unsent = neverLeftDevice(e)
                                throw e
                            }
                        }
                    }
                },
            )
        } catch (e: ApiError) {
            val http = e as? ApiError.Http
            when {
                http?.httpStatus == 429 -> TrialResult.Failed(TrialProblem.RateLimited)
                // Bị chặn trước khi tới lệnh: không nói gì về lần gửi trước.
                http?.httpStatus == 401 -> TrialResult.Failed(TrialProblem.Failed)
                e.retryable -> {
                    unsure = unsure || !unsent
                    TrialResult.Failed(if (unsure) TrialProblem.Unsure else TrialProblem.Offline)
                }
                else -> {
                    unsure = false
                    refused(http?.code)
                }
            }
        }
    }

    private suspend fun refused(code: String?): TrialResult {
        if (code != ApiError.CONFLICT_STALE && code != ApiError.TRIAL_ALREADY_USED) return TrialResult.Failed(TrialProblem.Failed)
        val now = usageOrNull()
        return when {
            now?.isPro == true -> active(now)
            code == ApiError.TRIAL_ALREADY_USED -> TrialResult.Used(now)
            else -> TrialResult.Stale(now)
        }
    }

    private fun active(usage: PlanUsageDto): TrialResult {
        unsure = false
        onPro()
        return TrialResult.Active(usage)
    }
}

/** [usage] `null` = chưa kiểm tra được quyền dùng thử. */
data class PlanDialogState(val limit: PlanLimit, val usage: PlanUsageDto?, val busy: Boolean = false, val problem: TrialProblem? = null) {
    val canTry get() = usage?.canTry == true
}

data class PlanGateState(
    val dialog: PlanDialogState? = null,
    val note: SaveNote? = null,
    /** Đang tải gói để mở hộp thoại: nút của form vẫn quay. */
    val opening: Boolean = false,
    /** Lệnh lưu gần nhất mất phản hồi: rời form thì nói có thể đã được lưu. */
    val lost: Boolean = false,
)

/** Hộp thoại chạm giới hạn gói và dòng báo trên nút lưu, dùng chung cho mọi form gặp 402. Bật được Pro thì gọi lại lệnh lưu của form. */
class PlanGate(private val client: PlanClient, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(PlanGateState())
    val state: StateFlow<PlanGateState> = _state.asStateFlow()

    /** Pro vừa bật từ hộp thoại này mà nội dung chưa lưu xong. */
    var autoSaving = false
        private set

    private var resume: () -> Unit = {}

    /** `true` = gói đã là Pro (vừa bật ở nơi khác): nơi gọi lưu lại ngay, không mở hộp thoại. */
    suspend fun open(limit: PlanLimit, resume: () -> Unit): Boolean {
        this.resume = resume
        _state.update { it.copy(note = null, opening = true) }
        val usage = try {
            client.usage()
        } catch (e: ApiError) {
            null
        } finally {
            _state.update { it.copy(opening = false) }
        }
        // Vừa tự lưu xong mà vẫn vượt thì hỏi, không lặp mãi.
        if (usage?.isPro == true && !autoSaving) {
            proOn(limit)
            return true
        }
        autoSaving = false
        _state.update { it.copy(dialog = PlanDialogState(limit, usage)) }
        return false
    }

    /** Nút chính của hộp thoại. */
    fun primary() {
        val d = _state.value.dialog ?: return
        when {
            d.busy -> Unit
            d.usage == null -> recheck()
            d.canTry -> start()
            else -> dismiss()
        }
    }

    private fun recheck() = whileBusy { d ->
        val usage = try {
            client.usage()
        } catch (e: ApiError) {
            null
        }
        if (usage?.isPro == true) proOnThenSave(d.limit) else show(d.copy(usage = usage))
    }

    private fun start() = whileBusy { d ->
        val waiting = { show(d.copy(busy = true, problem = TrialProblem.InProgress)) }
        when (val r = client.startTrial(waiting)) {
            is TrialResult.Active -> proOnThenSave(d.limit)
            is TrialResult.Used -> show(d.copy(usage = r.usage ?: d.usage?.let { it.copy(plan = it.plan.copy(trialAvailable = false)) }))
            is TrialResult.Stale -> show(d.copy(usage = r.usage, problem = TrialProblem.Changed.takeIf { r.usage != null }))
            is TrialResult.Failed -> show(d.copy(problem = r.problem))
        }
    }

    private fun whileBusy(block: suspend (PlanDialogState) -> Unit) {
        val d = _state.value.dialog?.copy(problem = null) ?: return
        show(d.copy(busy = true))
        scope.launch { block(d) }
    }

    private fun show(d: PlanDialogState) = _state.update { it.copy(dialog = d) }

    private fun proOn(limit: PlanLimit) {
        autoSaving = limit.kind != LimitKind.ReturnPreview
        _state.update { it.copy(dialog = null, note = SaveNote.Saving.takeIf { autoSaving }) }
    }

    private fun proOnThenSave(limit: PlanLimit) {
        proOn(limit)
        resume()
    }

    /** "Để sau", "Đã hiểu", Back, chạm ngoài. Đang bật thì khóa. */
    fun dismiss() {
        if (_state.value.dialog?.busy != false) return
        _state.update { it.copy(dialog = null, note = if (client.unsure) SaveNote.LaterUnsure else SaveNote.Later) }
    }

    /** Giáo viên sửa nội dung: dòng báo cũ hết đúng. */
    fun edited() = _state.update { if (it.note == null || it.note == SaveNote.Saving) it else it.copy(note = null) }

    /** Lưu lỗi. `false` = không phải lần lưu sau khi bật Pro, form tự báo như thường. [partly]: lớp đã tạo xong. */
    fun failed(e: ApiError, reason: Snack, partly: Boolean = false): Boolean {
        if (!autoSaving) return false
        // 401 và 429 bị chặn trước khi tới lệnh: chắc chắn chưa lưu.
        val status = (e as? ApiError.Http)?.httpStatus
        val lost = e.retryable && status != 401 && status != 429
        val why = if (status == 429) Snack(R.string.invite_rate_limited) else reason
        _state.update {
            it.copy(note = if (lost) SaveNote.Unsure else if (partly) SaveNote.ClassPartly(why) else SaveNote.Rejected(why), lost = lost)
        }
        return true
    }

    /** Đang tự lưu thì dừng lại chờ giáo viên (trùng tên, chọn ngày…): [note] thay dòng "Đang lưu". */
    fun paused(note: SaveNote? = null) = _state.update { if (it.note == SaveNote.Saving) it.copy(note = note) else it }

    /** Đã lưu xong. `true` = báo kèm "Đã bật Pro". */
    suspend fun saved(): Boolean {
        val pro = autoSaving || client.unsure && try {
            client.usage().isPro
        } catch (e: ApiError) {
            false
        }
        autoSaving = false
        _state.value = PlanGateState()
        return pro
    }
}
