package vn.dayhoc.app.teacher.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

data class SettingUiState<T : Any>(
    /** Bản server đang giữ; `null` = đang tải hoặc [failed]. */
    val saved: T? = null,
    /** Bản đang sửa. */
    val draft: T? = null,
    val failed: Boolean = false,
    val saving: Boolean = false,
    val error: SaveError? = null,
    /** Có lần gửi chưa rõ kết quả: sửa về như [saved] vẫn phải lưu lại, vì server có thể đã nhận bản khác. */
    val unsure: Boolean = false,
    /** Vừa lưu xong bản này: màn báo rồi gọi [SettingViewModel.doneShown]. */
    val done: T? = null,
) {
    val dirty: Boolean get() = draft != saved || unsure
}

/** Một cài đặt chung của tenant: tải, sửa trong form, lưu cả bản. Dùng cho T18 và T19. */
open class SettingViewModel<T : Any>(private val load: suspend () -> T, private val save: suspend (T) -> T) : ViewModel() {
    private val _state = MutableStateFlow(SettingUiState<T>())
    val state: StateFlow<SettingUiState<T>> = _state.asStateFlow()
    private var loadJob: Job? = null

    init {
        refresh()
    }

    /**
     * Mỗi lần màn hiện, và Thử lại. Đang sửa hoặc đang lưu thì giữ nguyên.
     * shortcut: hai máy cùng sửa thì bản lưu sau thắng, cần `If-Match` ở server khi có báo nhầm.
     */
    fun refresh() {
        if (loadJob?.isActive == true || _state.value.run { dirty || saving }) return
        _state.update { it.copy(failed = false) }
        loadJob = viewModelScope.launch {
            try {
                val value = load()
                _state.update { if (it.dirty || it.saving) it else it.copy(saved = value, draft = value) }
            } catch (e: ApiError) {
                _state.update { it.copy(failed = it.saved == null) }
            }
        }
    }

    fun edit(change: (T) -> T) = _state.update {
        if (it.saving || it.draft == null) it else it.copy(draft = change(it.draft), error = null)
    }

    fun save() {
        val s = _state.value
        val draft = s.draft ?: return
        if (s.saving || !s.dirty) return
        loadJob?.cancel()
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                val saved = save(draft)
                _state.update { it.copy(saved = saved, draft = saved, saving = false, unsure = false, done = saved) }
            } catch (e: ApiError) {
                val error = saveError(e)
                _state.update { it.copy(saving = false, error = error, unsure = it.unsure || error == SaveError.Unknown) }
            }
        }
    }

    fun doneShown() = _state.update { it.copy(done = null) }
}

/** [T19] */
class QuietHoursViewModel(api: SettingsApi) :
    SettingViewModel<QuietHoursDto>({ checked(apiCall { api.quietHours() }) }, { checked(apiCall { api.putQuietHours(it) }) })

/** T18b. [body] `null` = đang tải, trừ khi [failed]. */
data class PreviewState(val offset: Int, val body: DunningPreviewDto? = null, val failed: Boolean = false)

/** [T18] */
class DunningViewModel(private val api: SettingsApi) :
    SettingViewModel<DunningSettingsDto>({ apiCall { api.dunning() }.sorted() }, { apiCall { api.putDunning(it) }.sorted() }) {
    private val _preview = MutableStateFlow<PreviewState?>(null)
    val preview: StateFlow<PreviewState?> = _preview.asStateFlow()
    private var previewJob: Job? = null

    fun setEnabled(on: Boolean) = edit { it.copy(enabled = on) }

    fun add(offset: Int) = edit { if (it.offsetsDays.size >= MAX_OFFSETS || offset in it.offsetsDays) it else it.copy(offsetsDays = (it.offsetsDays + offset).sorted()) }

    fun remove(offset: Int) = edit { if (it.offsetsDays.size <= 1) it else it.copy(offsetsDays = it.offsetsDays - offset) }

    fun openPreview(offset: Int) {
        previewJob?.cancel()
        _preview.value = PreviewState(offset)
        previewJob = viewModelScope.launch {
            _preview.value = try {
                PreviewState(offset, apiCall { api.dunningPreview(offset) })
            } catch (e: ApiError) {
                PreviewState(offset, failed = true)
            }
        }
    }

    fun closePreview() {
        previewJob?.cancel()
        _preview.value = null
    }
}

private fun DunningSettingsDto.sorted() = copy(offsetsDays = offsetsDays.distinct().sorted())
