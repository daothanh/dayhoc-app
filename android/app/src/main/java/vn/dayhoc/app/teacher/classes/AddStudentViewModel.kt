package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.onboarding.StudentAdder
import vn.dayhoc.app.teacher.onboarding.StudentsForm

data class AddStudentUiState(val form: StudentsForm = StudentsForm(), val snack: Snack? = null)

/** [T06a] Nhập thủ công: thêm từng học sinh vào lớp [classId], cùng luồng với onboarding bước 2. */
class AddStudentViewModel(api: OnboardingApi, classId: String) : ViewModel() {
    private val _state = MutableStateFlow(AddStudentUiState())
    val state: StateFlow<AddStudentUiState> = _state.asStateFlow()

    val adder = StudentAdder(
        api,
        viewModelScope,
        classId = { classId },
        form = { _state.value.form },
        setForm = { change -> _state.update { it.copy(form = change(it.form)) } },
        snack = { s -> _state.update { it.copy(snack = s) } },
    )

    fun snackShown() = _state.update { it.copy(snack = null) }
}
