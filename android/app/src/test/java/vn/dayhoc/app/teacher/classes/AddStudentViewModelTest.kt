package vn.dayhoc.app.teacher.classes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.AddedStudent
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi

@OptIn(ExperimentalCoroutinesApi::class)
class AddStudentViewModelTest {
    private val api = FakeOnboardingApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `them hai hoc sinh lien tiep vao dung lop`() = runTest {
        val vm = AddStudentViewModel(api, "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        vm.adder.update(name = "Trần Bình", phone = "0912345678")
        vm.adder.add("Phụ huynh của Trần Bình")
        advanceUntilIdle()

        assertEquals(listOf("c7", "c7"), api.enrollCalls.map { it.first })
        assertEquals(listOf(AddedStudent("Lê Chi", null), AddedStudent("Trần Bình", "0912345678")), vm.state.value.form.added)
        assertFalse(vm.state.value.form.busy)
    }

    @Test
    fun `het han muc goi bao loi va mo khoa form`() = runTest {
        api.enrollError = ApiError.Http(ApiError.PLAN_LIMIT_EXCEEDED, 402)
        val vm = AddStudentViewModel(api, "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertEquals(R.string.students_error_limit, vm.state.value.snack?.res)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }
}
