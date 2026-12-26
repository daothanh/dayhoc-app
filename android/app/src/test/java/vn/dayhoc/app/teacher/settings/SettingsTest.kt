package vn.dayhoc.app.teacher.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

class SettingsRulesTest {
    @Test
    fun `them moc theo phia, ngoai khoang va trung`() {
        val now = listOf(-1, 0, 7)
        assertEquals(OffsetInput.Ok(-7), offsetInput(OffsetSide.Before, "7", now))
        assertEquals(OffsetInput.Ok(30), offsetInput(OffsetSide.After, "30", now))
        assertEquals(OffsetInput.Ok(0), offsetInput(OffsetSide.DueDay, "", listOf(3)))
        assertEquals(OffsetInput.Bad(OffsetProblem.BeforeRange), offsetInput(OffsetSide.Before, "8", now))
        assertEquals(OffsetInput.Bad(OffsetProblem.BeforeRange), offsetInput(OffsetSide.Before, "", now))
        assertEquals(OffsetInput.Bad(OffsetProblem.AfterRange), offsetInput(OffsetSide.After, "31", now))
        assertEquals(OffsetInput.Bad(OffsetProblem.AfterRange), offsetInput(OffsetSide.After, "0", now))
        assertEquals(OffsetInput.Bad(OffsetProblem.Duplicate), offsetInput(OffsetSide.After, "07", now))
        assertEquals(OffsetInput.Bad(OffsetProblem.Duplicate), offsetInput(OffsetSide.DueDay, "", now))
    }

    @Test
    fun `khung yen lang qua dem va cung ngay`() {
        val night = QuietHoursDto("22:00", "06:30")
        assertEquals(510, quietMinutes(night))
        assertTrue(overnight(night))
        val noon = QuietHoursDto("12:00", "13:30")
        assertEquals(90, quietMinutes(noon))
        assertFalse(overnight(noon))
        assertEquals(0, quietMinutes(QuietHoursDto("12:00", "12:00")))
    }

    @Test
    fun `khung chua 9 gio thi loi nhac cho`() {
        assertTrue(holdsDunning(QuietHoursDto("22:00", "09:30")))
        assertTrue(holdsDunning(QuietHoursDto("09:00", "10:00")))
        assertFalse(holdsDunning(QuietHoursDto("22:00", "09:00")))
        assertFalse(holdsDunning(QuietHoursDto("21:30", "07:00")))
        assertFalse(holdsDunning(QuietHoursDto("09:00", "09:00")))
    }

    @Test
    fun `body gui du truong ke ca tat`() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals("""{"enabled":false,"offsetsDays":[3]}""", json.encodeToString(DunningSettingsDto(false, listOf(3))))
        assertEquals("""{"start":"21:30","end":"07:00"}""", json.encodeToString(QuietHoursDto("21:30", "07:00")))
    }

    @Test
    fun `loi luu`() {
        assertEquals(SaveError.Unknown, saveError(ApiError.Network))
        assertEquals(SaveError.Unknown, saveError(ApiError.Http("", 503)))
        assertEquals(SaveError.RateLimited, saveError(ApiError.Http("RATE_LIMITED", 429)))
        assertEquals(SaveError.Failed, saveError(ApiError.Http("VALIDATION_FAILED", 422)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val api = FakeSettingsApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `tai, sua moc, luu, bam hai lan chi gui mot`() = runTest {
        val vm = DunningViewModel(api)
        advanceUntilIdle()
        assertFalse(vm.state.value.dirty)
        vm.save()
        advanceUntilIdle()
        assertTrue(api.puts.isEmpty())

        vm.add(-3)
        vm.add(-3)
        vm.remove(7)
        assertEquals(listOf(-3, -1, 0, 3), vm.state.value.draft!!.offsetsDays)
        vm.save()
        vm.save()
        // Đang lưu thì form khóa.
        vm.setEnabled(false)
        advanceUntilIdle()
        assertEquals(listOf<Any>(DunningSettingsDto(true, listOf(-3, -1, 0, 3))), api.puts)
        assertEquals(api.dunning, vm.state.value.done)
        assertFalse(vm.state.value.dirty)
        vm.doneShown()
        assertNull(vm.state.value.done)
    }

    @Test
    fun `it nhat mot moc, nhieu nhat sau`() = runTest {
        api.dunning = DunningSettingsDto(true, listOf(3))
        val vm = DunningViewModel(api)
        advanceUntilIdle()
        vm.remove(3)
        assertEquals(listOf(3), vm.state.value.draft!!.offsetsDays)
        (4..10).forEach(vm::add)
        assertEquals(6, vm.state.value.draft!!.offsetsDays.size)
    }

    @Test
    fun `loi tai thi thu lai duoc`() = runTest {
        api.error = ApiError.Network
        val vm = QuietHoursViewModel(api)
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        api.error = null
        vm.refresh()
        assertFalse(vm.state.value.failed)
        advanceUntilIdle()
        assertEquals(api.quiet, vm.state.value.draft)
        // Tải lại không đè nội dung đang sửa.
        vm.edit { it.copy(start = "22:00") }
        vm.refresh()
        advanceUntilIdle()
        assertEquals("22:00", vm.state.value.draft!!.start)
    }

    @Test
    fun `man hien lai thi tai lai khi chua sua`() = runTest {
        val vm = QuietHoursViewModel(api)
        advanceUntilIdle()
        // Máy khác vừa đổi.
        api.quiet = QuietHoursDto("20:00", "06:00")
        vm.refresh()
        assertEquals("vẫn hiện bản cũ lúc tải", "21:30", vm.state.value.draft!!.start)
        advanceUntilIdle()
        assertEquals(api.quiet, vm.state.value.draft)
        assertFalse(vm.state.value.dirty)
        // Lỗi thì giữ bản đang có.
        api.error = ApiError.Network
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertEquals("20:00", vm.state.value.draft!!.start)
        api.error = null
        // Bắt đầu sửa trong lúc tải lại: bản về muộn không đè.
        api.quiet = QuietHoursDto("19:00", "06:00")
        vm.refresh()
        vm.edit { it.copy(start = "23:00") }
        advanceUntilIdle()
        assertEquals("23:00", vm.state.value.draft!!.start)
        assertTrue(vm.state.value.dirty)
    }

    @Test
    fun `chua ro da luu chua thi cau canh bao theo truong hop server dang giu ban kia`() {
        val on = DunningSettingsDto(true, listOf(3))
        val off = on.copy(enabled = false)
        assertTrue(enabledOnServer(SettingUiState(on, on)))
        assertTrue(enabledOnServer(SettingUiState(on, off)))
        assertFalse(enabledOnServer(SettingUiState(off, on)))
        assertFalse("bật lại sau lần tắt chưa rõ", enabledOnServer(SettingUiState(on, on, unsure = true)))
        assertTrue(enabledOnServer(SettingUiState(off, off, unsure = true)))
    }

    @Test
    fun `gio sai dang la loi tai`() = runTest {
        api.quiet = QuietHoursDto("9h", "07:00")
        val vm = QuietHoursViewModel(api)
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
    }

    @Test
    fun `mat phan hoi thi giu noi dung, sua ve nhu cu van luu lai duoc`() = runTest {
        val vm = QuietHoursViewModel(api)
        advanceUntilIdle()
        vm.edit { it.copy(start = "22:00") }
        api.lost = true
        api.error = ApiError.Timeout
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveError.Unknown, vm.state.value.error)
        assertEquals("22:00", vm.state.value.draft!!.start)
        vm.edit { it.copy(start = "21:30") }
        assertNull(vm.state.value.error)
        assertTrue("server có thể đang giữ 22:00", vm.state.value.dirty)
        api.error = null
        vm.save()
        advanceUntilIdle()
        assertEquals("21:30", api.quiet.start)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun `server tu choi thi giu noi dung`() = runTest {
        val vm = DunningViewModel(api)
        advanceUntilIdle()
        vm.setEnabled(false)
        api.error = ApiError.Http("VALIDATION_FAILED", 422)
        vm.save()
        advanceUntilIdle()
        assertEquals(SaveError.Failed, vm.state.value.error)
        assertFalse(vm.state.value.unsure)
        assertFalse(vm.state.value.draft!!.enabled)
        assertTrue(vm.state.value.saved!!.enabled)
    }

    @Test
    fun `xem truoc moc sau khong bi moc truoc ve muon de len`() = runTest {
        val vm = DunningViewModel(api)
        advanceUntilIdle()
        val slow = CompletableDeferred<Unit>()
        api.gate = slow
        vm.openPreview(3)
        testScheduler.runCurrent()
        api.gate = null
        vm.openPreview(7)
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(PreviewState(7, DunningPreviewDto("DayHoc nhắc học phí", "mốc 7")), vm.preview.value)
        api.error = ApiError.Network
        vm.openPreview(0)
        advanceUntilIdle()
        assertTrue(vm.preview.value!!.failed)
        vm.closePreview()
        assertNull(vm.preview.value)
    }
}
