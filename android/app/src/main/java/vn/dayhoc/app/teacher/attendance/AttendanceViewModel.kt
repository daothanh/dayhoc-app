package vn.dayhoc.app.teacher.attendance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.ConnectivityMonitor
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.format.toInstantOrNull

/** Thông báo T03 hiện sau khi T04 đóng hoặc khi đồng bộ nền bỏ lô. */
sealed interface AttendanceNotice {
    /** [followUp]: học phí của một em đã nghỉ sẽ tự điều chỉnh ở kỳ sau. */
    data class Saved(val parentsToNotify: Int, val followUp: AttendanceFollowUp? = null) : AttendanceNotice

    /** Đồng bộ nền xong nhưng [count] học sinh server không ghi được. */
    data class PartlyRejected(val count: Int) : AttendanceNotice

    /**
     * Lô mới nằm trong outbox. [undoKey]: khóa lô khi lô chưa từng gửi, toast có "Hoàn tác" (A08); `null` = lô có thể đã
     * tới server, không hoàn tác. [endsAt] để mở lại T04.
     */
    data class SavedLocal(val sessionId: String, val undoKey: String?, val endsAt: String = "") : AttendanceNotice
    data class Dropped(val code: String) : AttendanceNotice
}

/** [PlanLimit]: lớp chỉ đọc vì vượt gói (`canEdit = false` khi còn hạn sửa, hoặc lô bị từ chối `READONLY_PLAN_LIMIT`). */
enum class ReadOnly { Expired, Cancelled, PlanLimit, NotYet }

/** Lỗi lưu: [code] có thì hiện thông báo riêng; [retry] = có nút "Thử lại" (lô giữ nguyên khóa). */
data class SaveError(val code: String?, val retry: Boolean)

data class AttendanceUiState(
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    /** 404: buổi không còn, hoặc không còn quyền xem. */
    val notFound: Boolean = false,
    val className: String? = null,
    val startsAt: Instant? = null,
    val rows: List<AttRow> = emptyList(),
    val expandedId: String? = null,
    /** Buổi đã điểm danh (hoặc đã có lô chờ): chỉ gửi học sinh đổi, nút "Lưu thay đổi". */
    val editMode: Boolean = false,
    val readOnly: ReadOnly? = null,
    val lastEditedAt: Instant? = null,
    val lastEditedBy: String? = null,
    val saving: Boolean = false,
    val offline: Boolean = false,
    val confirmDiscard: Boolean = false,
    val error: SaveError? = null,
    /** Mã lỗi của lô đang giữ. Lô vì gói giữ mã lỗi cả khi chờ gửi lại. */
    val failedCode: String? = null,
    val staleNotice: Boolean = false,
    /** Đã lưu, nhưng có em không ghi được hoặc lệch học phí: hộp phải đọc trước khi rời màn. */
    val followUp: AttendanceFollowUp? = null,
    /** T04 xong việc: màn đóng lại về T03. */
    val done: Boolean = false,
) {
    val counts get() = countsOf(rows)
    val dirty get() = rows.any { it.changed }
    val label get() = saveLabel(rows, editMode, offline)

    /** Lần đầu luôn lưu được (kể cả đủ mặt); chế độ sửa cần có thay đổi; lớp không có học sinh thì không lưu. */
    val canSave get() = readOnly == null && !saving && followUp == null && rows.isNotEmpty() && (!editMode || dirty || failedCode != null)
}

/**
 * [T04] Điểm danh. Một đường gửi duy nhất: lập lô (khóa, body, mốc giờ), ghi outbox trước, rồi nhờ [AttendanceSyncEngine]
 * gửi và chờ kết quả của lô đó. Lô giữ nguyên `Idempotency-Key` và body khi thử lại; đổi trạng thái thì lô mới.
 */
class AttendanceViewModel(
    private val sessionId: String,
    private val api: AttendanceApi,
    private val outbox: OutboxStore,
    private val roster: RosterCache,
    private val device: DeviceIdProvider,
    private val engine: AttendanceSyncEngine,
    private val connectivity: ConnectivityMonitor,
    /** Chủ dữ liệu (người dùng + tenant); `null` = chưa xác định: không cho lưu (đóng kín). */
    private val ownerProvider: suspend () -> OutboxOwner?,
    private val notify: (AttendanceNotice) -> Unit,
    private val onEnqueued: () -> Unit,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val collapseDelayMs: Long = 300,
    /** "Hoàn tác" (A08): khóa lô cần bỏ khi tải xong lần đầu; bỏ được thì giá trị của lô thành thay đổi chưa lưu. */
    private var undoKey: String? = null,
    /** Bỏ thẻ ở Hôm nay của việc vừa đọc ở hộp. */
    private val onFollowUpRead: suspend (AttendanceFollowUp) -> Unit = {},
) : ViewModel() {
    /** Mutation của lô vừa "Hoàn tác", giữ tới khi áp được (tải lại sau lỗi vẫn còn). */
    private var restore: List<OutboxMutation> = emptyList()

    private val _state = MutableStateFlow(AttendanceUiState())
    val state: StateFlow<AttendanceUiState> = _state.asStateFlow()

    /** Lô vừa lưu vào outbox của lần bấm Lưu hiện tại (giữ khóa khi thử lại). */
    private var enqueued: OutboxBatch? = null

    /** Lô đã lập nhưng giáo viên đổi trạng thái sau đó: xóa khi lưu lại. */
    private val superseded = mutableListOf<String>()
    private var collapseJob: Job? = null

    /** Buổi vừa tải kèm phần còn chờ gửi: lưu lại khi lần gửi nền đã bỏ bản chụp trong lúc màn này mở. */
    private var loaded: SessionAttendanceDto? = null

    /** Đóng màn sau khi đọc hộp [AttendanceUiState.followUp]; `null` = ở lại xem bản mới hơn của server. */
    private var savedNotice: AttendanceNotice? = null

    init {
        viewModelScope.launch { connectivity.online.collect { on -> _state.update { it.copy(offline = !on) } } }
        load()
    }

    fun load() {
        _state.update { it.copy(loading = true, loadFailed = false, notFound = false) }
        viewModelScope.launch {
            var fromCache = false
            val owner = ownerProvider()
            val cached = owner?.let { savedRoster(it) }
            val dto = try {
                // Đã có bản chụp thì không chờ server im lặng quá lâu.
                val fresh = if (cached == null) apiCall { api.get(sessionId) }
                else withTimeoutOrNull(ApiError.CACHE_WAIT_MS) { apiCall { api.get(sessionId) } } ?: throw ApiError.Timeout
                fresh.also {
                    if (owner != null) roster.put(sessionId, owner, Json.encodeToString(SessionAttendanceDto.serializer(), it))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Mất mạng, server lỗi: mở bằng bản chụp đã tải trước hoặc của lần mở trước (nếu có) để vẫn điểm danh được.
                if (cached == null || e !is ApiError || !e.allowsCache) {
                    _state.update { it.copy(loading = false, loadFailed = true, notFound = (e as? ApiError.Http)?.httpStatus == 404) }
                    return@launch
                }
                fromCache = true
                cached
            }
            // "Hoàn tác": chỉ bỏ lô khi đã có danh sách để hiện lại; tải lỗi thì lô vẫn nằm trong outbox, chờ gửi.
            val undoError = undoKey?.let { key ->
                undoKey = null
                try {
                    when (val r = engine.cancelPending(key)) {
                        is CancelResult.Cancelled -> null.also { restore = r.batch.mutations }
                        CancelResult.AlreadySent -> SaveError(UNDO_SENT, retry = false)
                        CancelResult.OwnerMismatch -> SaveError(OWNER_MISSING, retry = false)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SaveError(DISCARD_FAILED, retry = false)
                }
            }
            // Đọc outbox lỗi: không biết còn lô nào của buổi này, nên không cho điểm danh (tránh ghi đè mù).
            val batches = try {
                outbox.all().filter { it.owner == owner && it.sessionId == sessionId }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, loadFailed = true) }
                return@launch
            }
            loaded = dto.withMarks(batches.filter { it.state == OutboxState.Pending }.flatMap { it.mutations }.associate { it.studentId to CurrentDto(it.status, it.note) })
            val planLimited = batches.any { it.errorCode == ApiError.READONLY_PLAN_LIMIT }
            val failedCode = if (planLimited) ApiError.READONLY_PLAN_LIMIT else batches.firstOrNull { it.state == OutboxState.Failed }?.errorCode
            val readOnly = readOnlyOf(dto, clock.instant(), fromCache)
                ?: ReadOnly.PlanLimit.takeIf { fromCache && (planLimited || _state.value.readOnly == ReadOnly.PlanLimit) }
            _state.update {
                it.copy(
                    loading = false,
                    className = dto.className,
                    startsAt = toInstantOrNull(dto.startsAt),
                    rows = restoreEdits(overlayPending(rowsOf(dto.items), batches), restore),
                    editMode = dto.sessionStatus == "taught" || batches.any { b -> b.state == OutboxState.Pending } ||
                        (fromCache && dto.items.any { i -> i.status != null }),
                    readOnly = readOnly,
                    lastEditedAt = lastEdit(dto.items)?.at,
                    lastEditedBy = lastEdit(dto.items)?.by,
                    failedCode = failedCode,
                    error = undoError ?: it.error,
                )
            }
            restore = emptyList()
            // Server vừa cho sửa lại (đã nâng cấp) mà lô còn chờ vì lớp chỉ đọc: gửi luôn.
            if (!fromCache && planLimited && readOnly == null) resend()
        }
    }

    /** Không đọc được thì coi như chưa có. */
    private suspend fun savedRoster(owner: OutboxOwner): SessionAttendanceDto? = try {
        roster.get(sessionId, owner)?.let { Json.decodeFromString(SessionAttendanceDto.serializer(), it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    fun toggle(studentId: String) {
        collapseJob?.cancel()
        _state.update { s -> if (s.readOnly != null) s else s.copy(expandedId = if (s.expandedId == studentId) null else studentId) }
    }

    fun select(studentId: String, status: AttStatus) {
        if (_state.value.readOnly != null) return
        edit(studentId) { it.copy(status = status) }
        collapseJob?.cancel()
        collapseJob = viewModelScope.launch {
            delay(collapseDelayMs)
            _state.update { s -> if (s.expandedId == studentId) s.copy(expandedId = null) else s }
        }
    }

    /** Ghi chú của hàng đang mở (tối đa [NOTE_MAX] ký tự). Đang gõ thì không tự thu hàng. */
    fun editNote(studentId: String, text: String) {
        if (_state.value.readOnly != null) return
        collapseJob?.cancel()
        edit(studentId) { it.copy(note = text.take(NOTE_MAX)) }
    }

    private fun edit(studentId: String, change: (AttRow) -> AttRow) {
        // Nội dung đổi: lô đã lập (đang chờ hoặc lỗi) không còn đúng, lần lưu sau lập lô mới.
        enqueued?.let { superseded += it.idempotencyKey }
        enqueued = null
        _state.update { s ->
            s.copy(rows = s.rows.map { if (it.studentId == studentId) change(it) else it }, error = null, failedCode = null)
        }
    }

    fun save() {
        val s = _state.value
        if (!s.canSave) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val owner = ownerProvider() ?: return@launch fail(SaveError(OWNER_MISSING, retry = true))
                val existing = enqueued
                if (s.failedCode != null && existing != null) {
                    // Lô chỉ đọc được đổi khóa khi gửi lại: theo dõi lô mới.
                    val batch = engine.retryFailed(sessionId).lastOrNull { it.owner == owner } ?: existing
                    _state.update { it.copy(failedCode = null) }
                    return@launch submit(batch, fresh = false)
                }
                val batch = existing ?: run {
                    discardSuperseded(owner)
                    buildBatch(owner, s)
                }
                when {
                    s.offline -> {
                        engine.enqueue(batch)
                        enqueued = batch
                        finishLocal(batch)
                    }
                    else -> submit(batch, fresh = existing == null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OwnerMismatchException) {
                fail(SaveError(OWNER_MISSING, retry = true))
            } catch (e: Exception) {
                fail(SaveError(null, retry = true))
            }
        }
    }

    /** "Gửi lại" lô lỗi đang có trong outbox khi mở T04. */
    fun resend() {
        val s = _state.value
        if (s.failedCode == null || s.loading || s.saving) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val owner = ownerProvider() ?: return@launch fail(SaveError(OWNER_MISSING, retry = true))
                // Đổi trạng thái và đọc lại trong cùng một lần giữ khóa: không flush nào chen vào giữa.
                val planLimited = s.failedCode == ApiError.READONLY_PLAN_LIMIT
                val batch = engine.retryFailed(sessionId).lastOrNull {
                    it.owner == owner && (!planLimited || it.errorCode == ApiError.READONLY_PLAN_LIMIT)
                }
                if (!planLimited) _state.update { it.copy(failedCode = null) }
                if (batch == null) {
                    _state.update { it.copy(saving = false) }
                    if (planLimited) load()
                    return@launch
                }
                enqueued = batch
                submit(batch, fresh = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OwnerMismatchException) {
                fail(SaveError(OWNER_MISSING, retry = true))
            } catch (e: Exception) {
                fail(SaveError(null, retry = true))
            }
        }
    }

    private fun fail(e: SaveError) = _state.update { it.copy(saving = false, error = e) }

    /** [fresh]: lô chưa có trong outbox, ghi và gửi trong cùng một lần giữ khóa của engine. */
    private suspend fun submit(batch: OutboxBatch, fresh: Boolean) {
        val key = batch.idempotencyKey
        val report = if (fresh) engine.enqueueAndFlush(batch) else engine.flush(own = key)
        enqueued = batch
        when (val o = report.outcomes[key]) {
            is BatchOutcome.Synced -> {
                if (batch.errorCode == ApiError.READONLY_PLAN_LIMIT) {
                    _state.update { it.copy(failedCode = null, readOnly = it.readOnly.takeUnless { reason -> reason == ReadOnly.PlanLimit }) }
                }
                val applied = applyResults(_state.value.rows, batch.mutations, o.result.results)
                val followUp = o.followUp
                enqueued = null
                if (applied.staleCount == 0) {
                    val notice = AttendanceNotice.Saved(o.result.parentsToNotify, followUp?.takeIf { it.brief })
                    if (followUp == null || followUp.brief) {
                        if (followUp != null) dropCard(followUp)
                        notify(notice)
                        _state.update { it.copy(saving = false, done = true) }
                    } else {
                        savedNotice = notice
                        _state.update { it.copy(saving = false, followUp = followUp) }
                    }
                } else {
                    // Server có bản mới hơn cho một số học sinh: hiện bản của server, ở lại để giáo viên xem.
                    _state.update { it.copy(saving = false, rows = applied.rows, editMode = true, staleNotice = true, followUp = followUp) }
                }
            }
            is BatchOutcome.Kept -> if (o.network) finishLocal(batch) else fail(SaveError(null, retry = true))
            is BatchOutcome.Failed -> failed(o.code)
            is BatchOutcome.Deleted -> {
                enqueued = null
                _state.update { s ->
                    // Chỉ xem: buổi đã hủy hoặc quá hạn sửa; các mục server đã nhận trước khi từ chối vẫn được áp.
                    val rows = o.result?.let { applyResults(s.rows, batch.mutations, it.results).rows } ?: s.rows
                    s.copy(
                        saving = false, rows = rows, expandedId = null,
                        failedCode = null,
                        readOnly = when (o.code) {
                            EDIT_WINDOW_CLOSED -> ReadOnly.Expired
                            "SESSION_CANCELLED" -> ReadOnly.Cancelled
                            else -> s.readOnly
                        },
                        error = SaveError(o.code, retry = false),
                    )
                }
            }
            // Engine không báo gì cho lô này (chủ đổi, lô bị bỏ…): đọc lại outbox để biết lô đang ở đâu.
            null -> when (val now = outbox.all().firstOrNull { it.idempotencyKey == key }) {
                null -> {
                    enqueued = null
                    notify(AttendanceNotice.Saved(0))
                    _state.update { it.copy(saving = false, done = true) }
                }
                else -> if (now.state == OutboxState.Failed) {
                    failed(now.errorCode)
                } else {
                    finishLocal(batch)
                }
            }
        }
    }

    /** Lô bị từ chối, nằm lại outbox `failed`. Lớp chỉ đọc: khóa sửa (lô vẫn giữ, rời màn không hỏi bỏ). */
    private fun failed(code: String?) = _state.update {
        val plan = code == ApiError.READONLY_PLAN_LIMIT
        it.copy(
            saving = false, failedCode = code, error = SaveError(code, retry = false),
            readOnly = if (plan) ReadOnly.PlanLimit else it.readOnly, expandedId = if (plan) null else it.expandedId,
        )
    }

    /** Màn hiện lại (có thể vừa bật Pro ở màn Gói): lớp đang khóa vì gói thì tải lại; mở khóa rồi thì lô chờ tự gửi. */
    fun shown() {
        val s = _state.value
        if (s.readOnly == ReadOnly.PlanLimit && !s.loading && !s.saving) load()
    }

    private fun finishLocal(batch: OutboxBatch) {
        if (batch.errorCode == ApiError.READONLY_PLAN_LIMIT) {
            onEnqueued()
            _state.update { it.copy(saving = false) }
            return
        }
        // Hỏi trước khi hẹn gửi: lần gửi vừa hẹn có thể đang chờ mạng khi toast hiện.
        val undoable = batch.idempotencyKey.takeIf(engine::neverAttempted)
        onEnqueued()
        notify(AttendanceNotice.SavedLocal(sessionId, undoable))
        _state.update { it.copy(saving = false, done = true) }
    }

    private suspend fun buildBatch(owner: OutboxOwner, s: AttendanceUiState): OutboxBatch {
        val now = formatIso(clock.instant(), clock.zone)
        val shown = loaded
        if (shown != null && savedRoster(owner) == null) roster.put(sessionId, owner, Json.encodeToString(SessionAttendanceDto.serializer(), shown))
        return OutboxBatch(
            idempotencyKey = newId(),
            sessionId = sessionId,
            owner = owner,
            deviceId = device.get(),
            deviceTime = now,
            mutations = buildMutations(s.rows, s.editMode, newId, now),
            markSessionTaught = true,
            createdAt = clock.millis(),
        )
    }

    /** Lô cũ bị thay (đổi trạng thái sau lỗi) và lô lỗi của buổi này: bỏ để không gửi lại nội dung cũ. */
    private suspend fun discardSuperseded(owner: OutboxOwner) {
        val failed = outbox.all().filter { it.owner == owner && it.sessionId == sessionId && it.state == OutboxState.Failed }
        engine.exclusive { (superseded + failed.map { it.idempotencyKey }).forEach { outbox.remove(it) } }
        superseded.clear()
    }

    /** Đã đọc hộp: lưu xong hẳn thì đóng màn. */
    fun followUpRead() {
        val read = _state.value.followUp ?: return
        val notice = savedNotice
        savedNotice = null
        if (notice != null) notify(notice)
        _state.update { it.copy(followUp = null, saving = notice != null) }
        viewModelScope.launch {
            // Bỏ thẻ trước khi về Hôm nay; "Mở Công nợ" đóng màn ngay nên không được hủy giữa chừng.
            withContext(NonCancellable) { dropCard(read) }
            if (notice != null) _state.update { it.copy(saving = false, done = true) }
        }
    }

    /** Lỗi thì thẻ còn ở Hôm nay, bấm "Đã hiểu" là xong. */
    private suspend fun dropCard(f: AttendanceFollowUp) = try {
        onFollowUpRead(f)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Unit
    }

    fun staleNoticeShown() = _state.update { it.copy(staleNotice = false) }
    fun errorShown() = _state.update { it.copy(error = null) }
    fun askDiscard() = _state.update { if (it.saving) it else it.copy(confirmDiscard = true) }
    fun stay() = _state.update { it.copy(confirmDiscard = false) }

    /** Bỏ mọi lô của màn (lô vừa lưu và lô bị thay khi đổi trạng thái); xóa lỗi thì ở lại và báo, không nuốt. */
    fun discard() {
        if (_state.value.saving) return
        _state.update { it.copy(confirmDiscard = false, saving = true) }
        viewModelScope.launch {
            try {
                val keys = superseded + listOfNotNull(enqueued?.idempotencyKey)
                engine.exclusive { keys.forEach { outbox.remove(it) } }
                superseded.clear()
                enqueued = null
                _state.update { it.copy(saving = false, done = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(SaveError(DISCARD_FAILED, retry = false))
            }
        }
    }

    /**
     * "Bỏ điểm danh này" (đã xác nhận): xóa lô lỗi của buổi (chủ hiện tại) khỏi outbox rồi tải lại bản của server.
     * Xóa lỗi thì giữ lô và báo, không nuốt.
     */
    fun discardFailed() {
        val s = _state.value
        if (s.failedCode == null || s.loading || s.saving) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val owner = ownerProvider() ?: return@launch fail(SaveError(OWNER_MISSING, retry = false))
                // Đọc và xóa trong cùng một lần giữ khóa: không flush nào chen vào giữa.
                engine.exclusive {
                    outbox.all().filter {
                        it.owner == owner && it.sessionId == sessionId &&
                            (it.state == OutboxState.Failed || it.errorCode == ApiError.READONLY_PLAN_LIMIT)
                    }
                        .forEach { outbox.remove(it.idempotencyKey) }
                }
                enqueued = null
                _state.update { it.copy(saving = false, failedCode = null) }
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(SaveError(DISCARD_FAILED, retry = false))
            }
        }
    }

    companion object {
        const val OWNER_MISSING = "OWNER_MISSING"
        const val DISCARD_FAILED = "DISCARD_FAILED"
        const val UNDO_SENT = "UNDO_SENT"
    }
}
