package vn.dayhoc.app.teacher.grades

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import vn.dayhoc.app.R
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.network.sendOnce
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.onboarding.Snack

/** Vì sao lần lưu gần nhất chưa xong; chưa rõ kết quả là [GradeEntryUiState.unsure]. */
enum class EntryProblem {
    /** Chắc chắn chưa tới máy chủ. */
    Network,

    /** Máy chủ từ chối, thử lại sau. */
    Later,

    /** Quá 500 em hoặc 1 MB một lần lưu. */
    TooBig,
    ReadOnly,
    Archived,
}

data class GradeEntryUiState(
    val item: GradeItemDto,
    /** Thang giáo viên đang thấy; tải lại không đổi khi còn ô chưa lưu. */
    val scale: Double = item.scale,
    /** `null` = chưa có gì để hiện. */
    val cells: List<GradeCell>? = null,
    /** Lúc tải [cells] từ máy chủ. */
    val loadedAt: Instant = Instant.EPOCH,
    /** [cells] là bản lưu trên máy: chỉ xem. */
    val fromCache: Boolean = false,
    val loading: Boolean = true,
    val failed: Boolean = false,
    /** Lần tải gần nhất không có mạng. */
    val offline: Boolean = false,
    val saving: Boolean = false,
    /** Lần gửi trước mất phản hồi, chưa biết máy chủ đã lưu chưa. */
    val unsure: Boolean = false,
    val problem: EntryProblem? = null,
    /** Thang cũ khi vừa bị đổi ở máy khác, tới khi lưu xong. */
    val scaleFrom: Double? = null,
    /** Tên các em vừa rời lớp, ô đã bị bỏ. */
    val left: List<String> = emptyList(),
    val conflicts: List<GradeConflict> = emptyList(),
    /** Đang ở màn chọn ([T20c]). */
    val resolving: Boolean = false,
    val savedSoFar: SavedSoFar? = null,
    /** Đầu điểm đã bị xóa. */
    val gone: Boolean = false,
    val snack: Snack? = null,
) {
    val dirty get() = cells.orEmpty().any { it.dirty }
    val unsaved get() = dirty || unsure

    /** Lớp chỉ xem ngay từ lúc tải. */
    val locked get() = lockedRows(cells.orEmpty().map { it.row })

    /** Lớp thành chỉ xem lúc đang nhập: chỉ gửi lại được lệnh chưa rõ. */
    val closed get() = problem == EntryProblem.ReadOnly || problem == EntryProblem.Archived
    val savedBefore get() = savedSoFar?.students?.size ?: 0
    val open get() = openChoices(cells.orEmpty(), conflicts)
    val nothingToSend get() = resolving && open == 0 && resolved(cells.orEmpty(), conflicts).none { it.dirty }
    val canSave get() = !saving && !gone && (unsure || !closed && dirty && !(resolving && open > 0))
}

/** Một lần lưu: gửi lại luôn đúng khóa và nội dung này. [maybeSent]: có thể đã tới máy chủ. */
@Serializable
private data class GradesCommand(val key: String, val body: JsonObject, val maybeSent: Boolean = false)

/** Phần giữ lại khi hệ thống dừng app. */
@Serializable
private data class GradesDraft(
    val item: GradeItemDto,
    val scale: Double,
    val cells: List<GradeCell>,
    val command: GradesCommand?,
    val problem: EntryProblem?,
    val scaleFrom: Double?,
    val left: List<String>,
    val conflicts: List<GradeConflict>,
    val resolving: Boolean,
    val savedSoFar: SavedSoFar?,
    val loadedAt: Long,
)

/**
 * [T20b], [T20c] Nhập điểm cả lớp. Lần gửi chưa rõ kết quả giữ nguyên khóa và nội dung tới khi máy chủ trả lời chắc chắn
 * ([settlesLostWrite]); bấm Thử lại thì gửi đúng lần đó trước, rồi mới gửi phần sửa thêm (A21).
 *
 * Nội dung đang nhập nằm ở kho mã hóa [cache], một chỗ cho mỗi người dùng và tenant: cả lớp có thể vượt giới hạn của [saved], và điểm,
 * nhận xét không được ra ngoài kho đó. [saved] chỉ đánh dấu màn này đang mở, nên chỉ lấy lại nội dung khi hệ thống dừng app (L11, A22).
 */
class GradeEntryViewModel(
    private val api: GradesApi,
    item: GradeItemDto,
    private val cache: JsonCache,
    private val owner: suspend () -> OutboxOwner?,
    private val saved: SavedStateHandle,
    private val zone: ZoneId,
    private val encoder: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val itemId = item.id
    private val _state = MutableStateFlow(GradeEntryUiState(item))
    val state: StateFlow<GradeEntryUiState> = _state.asStateFlow()

    private var command: GradesCommand? = null
    private var me: OutboxOwner? = null
    private var job: Job? = null

    /** Bảng đang hiện lấy từ câu trả lời phát lại của lần gửi cũ, có thể cũ hơn máy chủ: phải tải lại. */
    private var replayed = false

    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val writing = Mutex()
    private var written: String? = null

    private val restored = viewModelScope.launch {
        me = owner()
        val reopened = saved.get<Boolean>(OPENED) == true
        saved[OPENED] = true
        if (reopened) restore()
        persist()
    }

    init {
        viewModelScope.launch {
            restored.join()
            for (x in changed) {
                delay(WRITE_DELAY_MS)
                persist()
            }
        }
    }

    private fun change(next: (GradeEntryUiState) -> GradeEntryUiState) {
        _state.update(next)
        changed.trySend(Unit)
    }

    private suspend fun restore() {
        val json = me?.let { cache.cached(DRAFT, it.userId, it.tenantId) }?.json?.takeIf { it.isNotEmpty() } ?: return
        val d = try {
            JSON.decodeFromString<GradesDraft>(json)
        } catch (e: IllegalArgumentException) {
            return
        }
        if (d.item.id != itemId) return
        command = d.command
        _state.value = GradeEntryUiState(
            d.item, d.scale, d.cells, Instant.ofEpochMilli(d.loadedAt), loading = false, unsure = d.command?.maybeSent == true, problem = d.problem, scaleFrom = d.scaleFrom,
            left = d.left, conflicts = d.conflicts, resolving = d.resolving, savedSoFar = d.savedSoFar,
        )
    }

    /** Ghi đúng trạng thái lúc này; không còn gì chưa lưu thì ghi rỗng để xóa nội dung cũ. */
    private suspend fun persist() = writing.withLock {
        val me = me ?: return@withLock
        val s = _state.value
        val json = if (!s.unsaved && command?.maybeSent != true || s.gone) "" else {
            val draft = GradesDraft(
                s.item, s.scale, s.cells.orEmpty(), command, s.problem, s.scaleFrom, s.left, s.conflicts, s.resolving, s.savedSoFar, s.loadedAt.toEpochMilli(),
            )
            // Cả lớp có thể tới 1 MB. Vẫn trong khóa [writing] nên lần ghi sau không bị lần này đè.
            withContext(encoder) { JSON.encodeToString(draft) }
        }
        if (json == written) return@withLock
        cache.cache(DRAFT, me.userId, me.tenantId, json)
        written = json
    }

    /** Màn hiện lên, mạng vừa đổi, bấm Thử lại. Bỏ lượt đang bay. */
    fun refresh() {
        if (busy()) return
        job?.cancel()
        job = viewModelScope.launch {
            restored.join()
            if (busy()) return@launch
            _state.update { it.copy(loading = true, failed = false) }
            val slow = launch {
                delay(ApiError.CACHE_WAIT_MS)
                if (_state.value.cells == null) showCached(offline = false)
            }
            try {
                val book = apiCall { api.gradebook(itemId) }
                slow.cancel()
                replayed = false
                change { loaded(it, book) }
                keep(book)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                slow.cancel()
                val offline = e == ApiError.Network
                if (e is ApiError.Http && e.httpStatus == 404) {
                    change { it.copy(loading = false, gone = true) }
                    return@launch
                }
                val old = _state.value
                when {
                    replayed && !old.dirty -> _state.update { it.copy(loading = false, fromCache = true, offline = offline) }
                    old.cells != null && !old.fromCache ->
                        _state.update { it.copy(loading = false, offline = offline, snack = if (offline) it.snack else Snack(R.string.today_refresh_failed)) }
                    e is ApiError && e.allowsCache && (old.cells != null || showCached(offline)) -> _state.update { it.copy(loading = false, offline = offline) }
                    else -> _state.update { it.copy(cells = null, fromCache = false, loading = false, failed = true, offline = offline) }
                }
            }
        }
    }

    private fun busy() = _state.value.run { saving || resolving || gone }

    private fun loaded(s: GradeEntryUiState, book: GradebookDto): GradeEntryUiState {
        val editing = s.unsaved
        val locked = lockedRows(book.rows)
        return s.copy(
            item = book.item,
            scale = if (editing) s.scale else book.item.scale,
            scaleFrom = s.scaleFrom.takeIf { editing },
            cells = mergeRows(s.cells.orEmpty(), book.rows, command?.takeIf { it.maybeSent }?.let { sentCells(it.body).keys }.orEmpty()),
            loadedAt = now(),
            fromCache = false,
            loading = false,
            failed = false,
            offline = false,
            problem = when {
                s.closed -> s.problem.takeIf { locked && editing }
                locked && editing -> EntryProblem.ReadOnly
                else -> s.problem
            },
        )
    }

    private suspend fun showCached(offline: Boolean): Boolean {
        val entry = me?.let { cache.cached(bookKind, it.userId, it.tenantId) } ?: return false
        val book = try {
            JSON.decodeFromString<GradebookDto>(entry.json)
        } catch (e: IllegalArgumentException) {
            return false
        }
        _state.update {
            it.copy(item = book.item, scale = book.item.scale, cells = book.rows.map(::GradeCell), loadedAt = Instant.ofEpochMilli(entry.cachedAt), fromCache = true, offline = offline)
        }
        return true
    }

    private suspend fun keep(book: GradebookDto) {
        me?.let { cache.cache(bookKind, it.userId, it.tenantId, withContext(encoder) { JSON.encodeToString(book) }) }
    }

    fun score(studentId: String, text: String) = edit(studentId, GradePart.Score) {
        it.copy(score = (it.score ?: ScoreEdit(it.row.score, "")).copy(text = decimalInput(text)))
    }

    fun comment(studentId: String, text: String) = edit(studentId, GradePart.Comment) {
        it.copy(comment = (it.comment ?: CommentEdit(it.row.comment, "")).copy(text = commentInput(text)))
    }

    private fun edit(studentId: String, part: GradePart, next: (GradeCell) -> GradeCell) = change { s ->
        if (s.saving || s.closed || s.gone || s.fromCache) return@change s
        s.copy(
            cells = s.cells?.map { if (it.id == studentId && it.row.editable) next(it) else it },
            // Sửa lại ô vừa lệch thì lựa chọn cũ không còn đúng.
            conflicts = s.conflicts.map { if (it.studentId == studentId) it.copy(choices = it.choices - part) else it },
        )
    }

    fun choose(studentId: String, part: GradePart, side: Side) = change { s ->
        if (s.saving) s else s.copy(conflicts = s.conflicts.map { if (it.studentId == studentId) it.copy(choices = it.choices + (part to side)) else it })
    }

    /** Về bảng điểm, giữ mọi ô và lựa chọn. */
    fun leaveConflicts() = change { it.copy(resolving = false) }

    /** Bỏ mọi thứ chưa lưu, kể cả lệnh chưa rõ. Gọi trước khi rời màn. */
    fun discard() {
        command = null
        _state.update { s ->
            GradeEntryUiState(s.item, cells = s.cells?.map { GradeCell(it.row) }, loadedAt = s.loadedAt, fromCache = s.fromCache, loading = s.loading, offline = s.offline)
        }
        // Màn sắp đóng: phải xóa xong dù scope bị hủy.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { persist() } }
    }

    fun snackShown() = _state.update { it.copy(snack = null) }

    /** Form sửa đầu điểm vừa lưu. */
    fun itemSaved() = _state.update { it.copy(snack = Snack(R.string.grade_form_saved)) }

    /** Trả mã học sinh đầu tiên có ô sai (chưa gửi gì), không thì `null`. */
    fun save(): String? {
        val s = _state.value
        val cells = s.cells.orEmpty()
        if (!s.canSave) return null
        // Lớp đã khóa thì chỉ gửi lại lệnh chưa rõ, ô sai không sửa được nữa và không chặn.
        if (!s.closed) cells.firstOrNull { it.error(s.scale) != null }?.let { return it.id }
        if (!s.resolving && hasQuestions(cells, s.conflicts)) {
            change { it.copy(resolving = true) }
            return null
        }
        job?.cancel()
        change {
            it.copy(
                cells = resolved(cells, it.conflicts), conflicts = emptyList(), resolving = false, left = emptyList(),
                saving = true, loading = false, problem = it.problem.takeIf { _ -> it.closed },
            )
        }
        viewModelScope.launch {
            sendAll(s.closed)
            if (replayed) refresh()
        }
        return null
    }

    /** Lệnh chưa rõ trước, rồi phần đang sửa; [closed] thì chỉ lệnh chưa rõ. */
    private suspend fun sendAll(closed: Boolean) {
        val lost = command?.takeIf { it.maybeSent }
        if (lost != null && !send(lost)) return
        val next = gradesBody(_state.value.cells.orEmpty(), _state.value.scale)
        when {
            next == null -> Unit
            closed -> return change { it.copy(saving = false) }
            tooBig(next) -> return change { it.copy(saving = false, problem = EntryProblem.TooBig) }
            // Nội dung như lần chưa gửi được thì dùng lại khóa.
            !send(command?.takeIf { it.body == next } ?: GradesCommand(UUID.randomUUID().toString(), next)) -> return
        }
        command = null
        change { it.copy(saving = false, scaleFrom = null, savedSoFar = null, snack = it.savedSoFar?.let { done -> savedSnack(done, now(), zone) } ?: it.snack) }
    }

    private suspend fun send(c: GradesCommand): Boolean {
        // Ghi trước khi gửi: app bị dừng giữa chừng thì lần này cũng là chưa rõ.
        command = c.copy(maybeSent = true)
        persist()
        var result: PutGradesResultDto? = null
        val failure = sendOnce(200) { api.putGrades(itemId, c.key, c.body).also { result = it.body() } }
        val answer = result
        if (failure == null && answer != null) {
            command = null
            // Gửi lại cùng khóa thì máy chủ phát lại nguyên câu trả lời của lần đầu.
            replayed = c.maybeSent
            change {
                val done = SavedSoFar(sentCells(c.body).keys, answer.parentsToNotify, answer.notifyAt)
                val old = it.cells.orEmpty()
                val rows = if (replayed && seesSent(old, c.body)) old.map { cell -> cell.row } else answer.rows
                it.copy(
                    item = counted(it.item, rows), cells = afterGradesSaved(old, c.body, rows),
                    loadedAt = if (replayed) it.loadedAt else now(), unsure = false, savedSoFar = it.savedSoFar?.plus(done) ?: done,
                )
            }
            if (!replayed) keep(GradebookDto(_state.value.item, answer.rows))
            return true
        }
        val error = failure?.error ?: ApiError.InvalidResponse
        if ((c.maybeSent || failure == null || failure.maybeApplied) && !settlesLostWrite(error)) {
            change { it.copy(saving = false, unsure = true) }
            return false
        }
        val http = error as? ApiError.Http
        // Máy chủ đã trả lời: lần bấm sau là lệnh mới. 401, 429 chưa tới lệnh nên giữ khóa.
        command = c.takeIf { http == null || http.retryable }
        change { refused(it.copy(saving = false, unsure = false), http) }
        return false
    }

    private fun refused(s: GradeEntryUiState, e: ApiError.Http?): GradeEntryUiState {
        val reason = e?.takeIf { it.code == ApiError.CONFLICT_STALE }?.detailString("reason")
        val scale = (e?.details?.get("scale") as? JsonPrimitive)?.doubleOrNull
        return when {
            e == null -> s.copy(problem = EntryProblem.Network)
            e.httpStatus == 404 -> s.copy(gone = true)
            s.closed -> s
            e.code == ApiError.READONLY_PLAN_LIMIT -> s.copy(problem = EntryProblem.ReadOnly)
            reason == "class_archived" -> s.copy(problem = EntryProblem.Archived)
            reason == "scale_changed" && scale != null -> s.copy(item = s.item.copy(scale = scale), scale = scale, scaleFrom = s.scale)
            reason == "cells_stale" -> {
                val found = applyConflicts(s.cells.orEmpty(), conflictsOf(e))
                // Không có gì để hỏi mà vẫn còn ô chưa lưu, hoặc câu trả lời rỗng, hỏng: phải nói là chưa lưu.
                val silent = found.conflicts.isEmpty() && found.left.isEmpty() && (found.cells == s.cells || found.cells.any { it.dirty })
                s.copy(
                    cells = found.cells, conflicts = found.conflicts, resolving = found.conflicts.isNotEmpty(), left = found.left,
                    problem = if (silent) EntryProblem.Later else s.problem,
                )
            }
            else -> s.copy(problem = EntryProblem.Later)
        }
    }

    private val bookKind get() = "gradebook/$itemId"

    private companion object {
        const val OPENED = "grade_entry_opened"
        const val DRAFT = "grade_draft"

        /** Gom các phím gõ liền nhau thành một lần ghi. */
        const val WRITE_DELAY_MS = 300L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
