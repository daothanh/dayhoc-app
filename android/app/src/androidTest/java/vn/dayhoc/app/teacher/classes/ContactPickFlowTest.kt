package vn.dayhoc.app.teacher.classes

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsPickerSessionContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.plan.plan
import vn.dayhoc.app.teacher.onboarding.readPickedPhone

/** [T06a] Chọn từ danh bạ. Bộ chọn là app của máy: test thay nó bằng [FakePicker] ở tầng ActivityResult, liên hệ là dữ liệu giả. */
class ContactPickFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakePicker(
        private val missing: Set<String> = emptySet(),
        private val denied: Set<String> = emptySet(),
    ) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        val opened = mutableListOf<Intent>()
        private var code = 0
        override val activityResultRegistry get() = this

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            opened += input as Intent
            if (input.action in missing) throw ActivityNotFoundException()
            if (input.action in denied) throw SecurityException()
            code = requestCode
        }

        fun finish(result: Int, data: Intent? = null) = dispatchResult(code, result, data)
    }

    private val multi = ContactsPickerSessionContract.ACTION_PICK_CONTACTS
    private val expected = if (Build.VERSION.SDK_INT >= 37) multi else Intent.ACTION_PICK

    private fun show(vm: () -> AddStudentViewModel, picker: FakePicker, fromContacts: Boolean = true): StateRestorationTester {
        val tester = StateRestorationTester(compose)
        tester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                TeachHubTheme { AddStudentScreen(vm(), fromContacts, onDone = {}) }
            }
        }
        compose.waitForText("Họ tên học sinh *")
        return tester
    }

    @Test
    fun vao_tu_danh_ba_thi_mo_bo_chon_mot_lan_huy_thi_ve_form_dung_lai_khong_mo_nua() {
        val picker = FakePicker()
        val saved = SavedStateHandle()
        var vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID, saved)
        val tester = show({ vm }, picker)
        compose.runOnIdle {
            assertEquals(listOf(expected), picker.opened.map { it.action })
            vm.addDrafts(listOf(PickedContact("Lê Chi", listOf("0912345678"))))
            // Hệ thống dừng app lúc bộ chọn đang mở: ViewModel mới, chỉ còn trạng thái đã lưu.
            vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID, SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        }
        tester.emulateSavedInstanceStateRestore()
        compose.waitForText("TỪ DANH BẠ (1)")
        compose.runOnIdle {
            assertEquals(1, picker.opened.size)
            picker.finish(Activity.RESULT_CANCELED)
        }
        compose.onNodeWithText("Lê Chi").assertIsDisplayed()
        compose.onAllNodesWithText("Chưa lấy được liên hệ. Chọn lại hoặc gõ tay.").assertCountEquals(0)

        compose.onNodeWithText("Chọn thêm từ danh bạ").performClick()
        compose.runOnIdle { assertEquals(2, picker.opened.size) }
    }

    @Test
    fun khong_co_ung_dung_danh_ba_thi_bao_va_van_go_tay_duoc() {
        val picker = FakePicker(missing = setOf(multi, Intent.ACTION_PICK))
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, picker)
        compose.waitForText("Máy này không có ứng dụng danh bạ. Bạn vẫn có thể gõ tay.")
        // Có bộ chọn mới thì thử nó trước rồi mới tới bộ chọn một số.
        compose.runOnIdle { assertEquals(listOf(expected, Intent.ACTION_PICK).distinct(), picker.opened.map { it.action }) }
    }

    @Test
    fun doc_ket_qua_loi_thi_bao() {
        val picker = FakePicker()
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, picker)
        compose.runOnIdle { picker.finish(Activity.RESULT_OK, Intent().setData(Uri.parse("content://vn.dayhoc.khong.co/1"))) }
        compose.waitForText("Chưa lấy được liên hệ. Chọn lại hoặc gõ tay.")
    }

    @Test
    fun huy_chon_so_ke_ca_co_uri_thi_khong_doc_va_khong_bao_loi() {
        val picker = FakePicker()
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, picker, fromContacts = false)
        val phone = "+12025550100"
        compose.runOnIdle { vm.adder.update(phone = phone) }
        val choose = compose.onNodeWithContentDescription("Chọn số từ danh bạ")
        choose.performScrollTo().performClick()
        val data = Intent().setData(Uri.parse("content://vn.dayhoc.khong.co/1"))
        compose.runOnIdle { picker.finish(Activity.RESULT_CANCELED, data) }
        compose.onAllNodesWithText("Chưa có số điện thoại").assertCountEquals(0)
        compose.onNodeWithText(phone).assertIsDisplayed()

        choose.performClick()
        compose.runOnIdle { picker.finish(Activity.RESULT_OK, data) }
        compose.waitForText("Chưa có số điện thoại")
        compose.onNodeWithText(phone).assertIsDisplayed()
    }

    @Test
    fun cho_doc_so_thi_khoa_them_va_luu_doc_loi_thi_mo_lai() {
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, FakePicker(), fromContacts = false)
        val result = CompletableDeferred<String?>()
        val reading = compose.runOnIdle {
            vm.addDrafts(listOf(PickedContact("Nháp mẫu", emptyList())))
            vm.adder.update(name = "Học sinh mẫu")
            vm.viewModelScope.launch { vm.adder.pickedPhone { result.await() } }
        }

        try {
            val add = compose.onNode(hasText("Thêm học sinh") and hasClickAction())
            val save = compose.onNodeWithText("Lưu 2 học sinh")
            add.assertIsNotEnabled()
            save.assertIsNotEnabled()

            compose.runOnIdle { result.complete(null) }
            compose.waitForText("Chưa có số điện thoại")
            add.assertIsEnabled()
            save.assertIsEnabled()
        } finally {
            reading.cancel()
        }
    }

    @Test
    fun mo_bo_chon_so_bi_tu_choi_thi_bao_khong_mo_duoc_danh_ba() {
        val picker = FakePicker(denied = setOf(Intent.ACTION_PICK))
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, picker, fromContacts = false)

        compose.onNodeWithContentDescription("Chọn số từ danh bạ").performScrollTo().performClick()
        compose.waitForText("Máy này không có ứng dụng danh bạ. Bạn vẫn có thể gõ tay.")
        compose.runOnIdle { assertEquals(listOf(Intent.ACTION_PICK), picker.opened.map { it.action }) }
    }

    @Test
    fun doc_so_dien_thoai_ngoai_luong_chinh_va_theo_ten_cot() = runBlocking(Dispatchers.Main) {
        val phone = "+12025550100"
        val number = readPickedPhone {
            assertFalse(Looper.myLooper() == Looper.getMainLooper())
            MatrixCursor(arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)).apply { addRow(arrayOf("Tên mẫu", phone)) }
        }
        assertEquals(phone, number)
    }

    @Test
    fun doc_nhieu_lien_he_khi_cot_doi_thu_tu_hoac_thieu() {
        MatrixCursor(arrayOf(Phone.NUMBER, "cot_phu", Phone.LOOKUP_KEY, Phone.DISPLAY_NAME_PRIMARY)).use { cursor ->
            cursor.addRow(arrayOf("1", "thừa", "k", "Tên mẫu"))
            cursor.addRow(arrayOf("2", "thừa", "k", "Tên mẫu"))
            assertEquals(listOf(PickedContact("Tên mẫu", listOf("1", "2"))), cursor.readPickedContacts())
        }
        MatrixCursor(arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)).use { cursor ->
            cursor.addRow(arrayOf("Tên mẫu", "1"))
            cursor.addRow(arrayOf("Tên mẫu", "2"))
            val expected = listOf(PickedContact("Tên mẫu", listOf("1")), PickedContact("Tên mẫu", listOf("2")))
            assertEquals(expected, cursor.readPickedContacts())
        }
        for (column in listOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)) {
            MatrixCursor(arrayOf(column)).use { cursor ->
                cursor.addRow(arrayOf("1"))
                assertTrue(cursor.readPickedContacts().isEmpty())
            }
        }
    }

    @Test
    fun bam_luu_tu_cuoi_danh_sach_thi_cuon_len_loi_kiem_tra_tuc_thi() {
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, FakePicker(), fromContacts = false)
        compose.runOnIdle {
            vm.addDrafts(listOf(PickedContact("Sai số", listOf("123"))) + List(11) { PickedContact("Nháp $it", emptyList()) })
        }

        val name = compose.onNodeWithText("Họ tên học sinh *")
        repeat(2) {
            compose.onNodeWithText("Nháp 10").performScrollTo().assertIsDisplayed()
            name.assertIsNotDisplayed()
            compose.onNodeWithText("Lưu 12 học sinh").performClick()
            compose.onNodeWithText("Số điện thoại chưa đúng.").assertIsDisplayed()
            name.assertIsDisplayed()
        }
    }

    @Test
    fun luu_dung_o_em_sai_so_nut_van_la_luu_va_nhom_danh_ba_nam_tren_da_them() {
        val vm = AddStudentViewModel(FakeOnboardingApi(), plan(), CLASS_ID)
        show({ vm }, FakePicker(), fromContacts = false)
        compose.onNodeWithText("Chọn từ danh bạ").assertIsDisplayed()
        compose.runOnIdle {
            vm.addDrafts(listOf(PickedContact("Lê Chi", listOf("0912345678", "0987654321")), PickedContact("Trần Bình", listOf("123"))))
        }
        compose.waitForText("TỪ DANH BẠ (2)")
        compose.onAllNodesWithText("Chọn từ danh bạ").assertCountEquals(0)
        compose.onNodeWithText("Liên hệ có 2 số, đang dùng 0912345678").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Lưu 2 học sinh").performClick()
        compose.waitForText("Lưu 1 học sinh")
        compose.onNodeWithText("Trần Bình").assertIsDisplayed()

        compose.runOnIdle { vm.addDrafts(listOf(PickedContact("Vũ An", emptyList()))) }
        compose.waitForText("TỪ DANH BẠ (1)")
        val drafts = compose.onNodeWithText("TỪ DANH BẠ (1)").getUnclippedBoundsInRoot().top
        val added = compose.onNodeWithText("ĐÃ THÊM (1)").getUnclippedBoundsInRoot().top
        assertTrue(drafts < added)
    }
}
