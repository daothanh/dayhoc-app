package vn.dayhoc.app.parent

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.network.neverLeftDevice
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.Roles

enum class InvitePhase { Loading, Failed, Card, Consent, Invalid }

enum class PreviewError { Offline, RateLimited, Generic }

enum class ConnectError {
    /** Chắc chắn chưa nhận. */
    NotConnected,

    /** Mất phản hồi: có thể đã nhận, gửi lại cùng khóa mới biết. */
    Unsure,
    RateLimited,

    /** Đã nhận xong, chỉ chưa mở được vai trò Phụ huynh. */
    NotOpened,
}

/** Không chứa mã mời: mã chỉ nằm trong [InviteFlow]. */
data class InviteUiState(
    /** Đổi theo từng lời mời để màn biết phải tải lại; không phải mã mời. */
    val id: String,
    val phase: InvitePhase,
    val preview: InvitePreviewDto? = null,
    /** Đang tải xem trước. */
    val loading: Boolean = false,
    val previewError: PreviewError? = null,
    /** Đang nhận lời mời hoặc gửi đồng ý: chưa đóng được. */
    val connecting: Boolean = false,
    val error: ConnectError? = null,
    val termsVersion: String? = null,
    val consentError: ConsentError? = null,
    /** Nhận xong, vai trò Phụ huynh đã mở: tên con để báo "Đã thêm …". */
    val connected: String? = null,
)

/**
 * Lời mời từ link (E1–E6): giữ mã trong bộ nhớ → [load] khi đã đăng nhập → thẻ → [connect] → đồng ý nếu cần → nhận → mở vai trò Phụ huynh.
 * Vai trò chỉ đổi sau khi server nhận xong. Sống theo tiến trình app để lần nhận đang chạy không mất khi màn đóng; app bị tắt thì mất, bấm lại link.
 * Mã mời không được ghi log, ghi đĩa hay đưa vào [InviteUiState]. Mọi hàm chạy trên luồng của [scope] (luồng chính).
 */
class InviteFlow(
    /** Tạo từ `Network.noResendRetrofit`: OkHttp tự gửi lại thì không phân biệt được chưa gửi với mất phản hồi. */
    private val api: ParentApi,
    private val memberships: MembershipStore,
    private val selectedChild: MutableStateFlow<String?>,
    private val scope: CoroutineScope,
) {
    private class Invite(val token: String?) {
        /** `Idempotency-Key` của lệnh nhận, một khóa cho cả đời lời mời (server tách khóa theo người dùng). */
        val key = UUID.randomUUID().toString()
        val stateId = UUID.randomUUID().toString()

        /** Có lần gửi mất phản hồi. */
        var unsure = false
        var accepted: Accepted? = null
    }

    /** [studentId] `null` = server chỉ còn báo là đã nhận. */
    private class Accepted(val studentId: String?, val name: String)

    private val _state = MutableStateFlow<InviteUiState?>(null)

    /** `null` = không có lời mời. */
    val state: StateFlow<InviteUiState?> = _state.asStateFlow()

    private var current: Invite? = null

    /** Link đến khi lời mời trước chưa xong. */
    private var next: Invite? = null
    private var job: Job? = null
    private val consent = ConsentSender(api)

    /** Link hệ thống đưa tới; không phải link mời thì bỏ qua. */
    fun open(link: String?) {
        parseInviteLink(link)?.let { receive(it.token) }
    }

    /** [token] `null` = link mời hỏng. */
    fun receive(token: String?) {
        val s = _state.value
        when {
            // Chạm lại đúng link đang mở: giữ thẻ và khóa.
            s != null && token == current?.token -> load()
            s != null && (s.connecting || s.connected != null) -> next = Invite(token)
            else -> {
                forget()
                start(Invite(token))
            }
        }
    }

    private fun start(invite: Invite) {
        current = invite
        _state.value = InviteUiState(invite.stateId, if (invite.token == null) InvitePhase.Invalid else InvitePhase.Loading)
    }

    /** Tải xem trước: khi thẻ hiện (đã đăng nhập) và "Thử lại". */
    fun load() {
        val token = current?.token ?: return
        val s = _state.value ?: return
        if (s.loading || s.phase != InvitePhase.Loading && s.phase != InvitePhase.Failed) return
        _state.value = s.copy(loading = true)
        job = scope.launch {
            try {
                val preview = apiCall { api.previewInvite(InviteTokenRequest(token)) }
                edit { it.copy(phase = InvitePhase.Card, preview = preview, loading = false, previewError = null) }
            } catch (e: ApiError) {
                val error = when {
                    e.isOffline() -> PreviewError.Offline
                    e is ApiError.Http && e.httpStatus == 429 -> PreviewError.RateLimited
                    else -> PreviewError.Generic
                }
                edit { it.copy(phase = if (e.inviteUnusable()) InvitePhase.Invalid else InvitePhase.Failed, loading = false, previewError = error) }
            }
        }
    }

    /** "Kết nối", cả khi thử lại. */
    fun connect() {
        val invite = current ?: return
        val s = _state.value ?: return
        if (s.phase != InvitePhase.Card || s.connecting) return
        _state.value = s.copy(connecting = true, error = null)
        job = scope.launch { accept(invite) }
    }

    /** P01a "Đồng ý & tiếp tục": ghi nhận xong thì nhận lời mời luôn. */
    fun agree() {
        val invite = current ?: return
        val s = _state.value ?: return
        val version = s.termsVersion ?: return
        if (s.phase != InvitePhase.Consent || s.connecting) return
        _state.value = s.copy(connecting = true, consentError = null)
        job = scope.launch {
            val failure = consent.send(version)
            if (failure == null) {
                edit { it.copy(phase = InvitePhase.Card, termsVersion = null) }
                accept(invite)
            } else {
                edit { it.copy(connecting = false, consentError = failure.error, termsVersion = failure.termsVersion ?: version) }
            }
        }
    }

    /** Lùi ở P01a: về thẻ, không báo lỗi. */
    fun declineConsent() = edit {
        if (it.phase != InvitePhase.Consent || it.connecting) it else it.copy(phase = InvitePhase.Card, termsVersion = null, consentError = null)
    }

    /** "Để sau", ✕, hoặc đã mở xong không gian phụ huynh: bỏ lời mời. Đang kết nối thì chưa đóng. */
    fun close() {
        if (_state.value?.connecting == true) return
        forget()
        next?.let {
            next = null
            start(it)
        }
    }

    /** Hết phiên: giữ lời mời cho lần đăng nhập sau, bỏ những gì thuộc về người vừa rời đi. Gọi được từ mọi luồng. */
    fun sessionEnded() {
        scope.launch {
            val invite = current ?: return@launch
            if (invite.accepted != null) {
                edit { it.copy(connecting = false) }
                close()
                return@launch
            }
            job?.cancel()
            edit {
                if (it.connecting) invite.unsure = true
                it.copy(
                    phase = if (it.phase == InvitePhase.Consent) InvitePhase.Card else it.phase,
                    loading = false, connecting = false, error = null, termsVersion = null, consentError = null,
                )
            }
        }
    }

    private fun forget() {
        val left = current
        val opened = _state.value?.connected != null
        job?.cancel()
        current = null
        _state.value = null
        // Có thể đã có vai trò Phụ huynh mà app chưa biết: tải lại để chip vai trò thấy, không đổi vai trò đang mở.
        if (left != null && !opened && (left.unsure || left.accepted != null)) {
            scope.launch {
                try {
                    memberships.load()
                } catch (e: ApiError) {
                    // Lần mở app sau tải lại.
                }
            }
        }
    }

    private suspend fun accept(invite: Invite) {
        try {
            val accepted = invite.accepted ?: send(invite).also { invite.accepted = it }
            openParent(accepted)
            edit { it.copy(connecting = false, connected = accepted.name) }
        } catch (e: ApiError) {
            val needed = consent.needed(e)
            edit {
                when {
                    needed?.termsVersion != null ->
                        it.copy(phase = InvitePhase.Consent, connecting = false, termsVersion = needed.termsVersion, consentError = null)
                    invite.accepted == null && e.inviteUnusable() -> it.copy(phase = InvitePhase.Invalid, connecting = false)
                    else -> it.copy(
                        connecting = false,
                        error = when {
                            invite.accepted != null -> ConnectError.NotOpened
                            e is ApiError.Http && e.httpStatus == 429 -> ConnectError.RateLimited
                            invite.unsure -> ConnectError.Unsure
                            else -> ConnectError.NotConnected
                        },
                    )
                }
            }
        }
    }

    private suspend fun send(invite: Invite): Accepted {
        var unsent = false
        try {
            val dto = apiCall {
                try {
                    api.acceptInvite(invite.key, InviteTokenRequest(invite.token.orEmpty()))
                } catch (e: IOException) {
                    unsent = neverLeftDevice(e)
                    throw e
                }
            }
            return Accepted(dto.studentId, dto.studentName)
        } catch (e: ApiError) {
            val http = e as? ApiError.Http
            // Khóa này đã nhận xong từ trước, server chỉ không phát lại nội dung nữa.
            if (http?.code == ApiError.CONFLICT_STALE) return Accepted(null, _state.value?.preview?.studentGivenName.orEmpty())
            // 401, 429 bị chặn trước khi xét lệnh.
            if (e.retryable && !unsent && http?.httpStatus != 401 && http?.httpStatus != 429) invite.unsure = true
            throw e
        }
    }

    private suspend fun openParent(accepted: Accepted) {
        fun parent() = memberships.state.value.items.firstOrNull { it.role == Roles.PARENT }
        try {
            memberships.load()
        } catch (e: ApiError) {
            if (parent() == null) throw e
        }
        val role = parent() ?: throw ApiError.InvalidResponse
        accepted.studentId?.let { selectedChild.value = it }
        memberships.select(role)
    }

    private inline fun edit(change: (InviteUiState) -> InviteUiState) = _state.update { it?.let(change) }
}
