package vn.dayhoc.app.teacher.classes

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

private fun pupil(id: String, name: String, vararg guardians: RosterGuardianDto) = RosterItemDto(id, name, "active", "not_invited", guardians.toList())

private fun parent(id: String, name: String, status: String, relation: String = "mother", daysAgo: Long = 0) = RosterGuardianDto(
    id, name, status, if (status == "not_invited") null else LatestInviteDto("i-$id", Instant.now().plus(7 - daysAgo, ChronoUnit.DAYS).toString()), relation,
)

internal fun inviteRoster() = RosterDto(
    listOf(
        pupil("s0", "Nguyễn An", parent("g0", "Nguyễn Thị Mẫu", "activated")),
        pupil("s1", "Lê Chi", parent("g1", "Lê Thị Mẫu", "not_invited")),
        pupil("s2", "Nguyễn Nam", parent("g2", "Phạm Thị Mẫu", "expired", daysAgo = 9)),
        pupil("s3", "Vũ Giang", parent("g3", "Ngô Thị Mẫu", "not_invited")),
        pupil("s4", "Đỗ Hà", parent("g4", "Đỗ Văn Mẫu", "expired", "father", 8)),
        pupil("s5", "Hoàng Em", parent("g5", "Hoàng Văn Mẫu", "not_invited", "guardian")),
        pupil("s6", "Trần Bình", parent("g6", "Trần Văn Mẫu", "invited", "father", 2)),
        pupil("s7", "Bùi Khánh"),
    ),
)

/** E2E [T06] → Mời phụ huynh cả lớp → chia sẻ → rời màn (D2-03, D2-45). */
class InviteAllFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = fakeApi().apply { roster = inviteRoster() }
    private val online = MutableStateFlow(true)

    private fun open() {
        compose.setContent { ClassesHarness(api, "detail", MutableStateFlow(null), online = online) }
        press(hasText("Mời phụ huynh cả lớp"))
        compose.waitForText("SẼ TẠO LINK (5)")
    }

    private fun press(m: SemanticsMatcher) {
        compose.waitFor(m and hasClickAction())
        compose.onNode(m and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test
    fun D2_03_45_mot_nguoi_loi_tao_lai_chi_nguoi_do_roi_man_thi_hoi() {
        open()
        compose.onNode(hasText("ĐÃ MỜI, CHƯA KÍCH HOẠT (1)")).assertExists()
        compose.onNode(hasText("CHƯA CÓ PHỤ HUYNH (1)")).assertExists()
        api.fail = { if (it == "resend:i-g4") ApiError.Http("X", 403) else null }
        press(hasText("Tạo 5 link mời"))
        compose.waitForText("ĐÃ CHIA SẺ 0/4 LINK")
        compose.onNode(hasText("Chưa tạo được link")).assertExists()
        api.fail = { null }
        api.calls.clear()
        press(hasContentDescription("Tạo lại link cho phụ huynh Đỗ Hà"))
        compose.waitForText("ĐÃ CHIA SẺ 0/5 LINK")
        compose.runOnIdle { assertEquals(listOf("resend:i-g4"), api.calls.filter { it.startsWith("resend") || it.startsWith("invite") }) }

        // Đóng bảng bằng ✕: chưa tính là đã chia sẻ.
        press(hasContentDescription("Chia sẻ link cho phụ huynh Lê Chi"))
        compose.waitForText("Gửi link cho Lê Thị Mẫu · Mẹ của Lê Chi")
        press(hasContentDescription("Đóng"))
        compose.waitGone("Gửi link cho Lê Thị Mẫu · Mẹ của Lê Chi")
        compose.onNode(hasText("ĐÃ CHIA SẺ 0/5 LINK")).assertExists()

        press(hasContentDescription("Chia sẻ link cho phụ huynh Lê Chi"))
        press(hasText("Sao chép"))
        compose.waitForText("ĐÃ CHIA SẺ 1/5 LINK")
        compose.onNode(hasText("Dán gửi trước khi sao chép link khác.")).assertExists()

        press(hasText("Xong"))
        compose.waitForText("Còn 4 link chưa chia sẻ")
        compose.onNode(hasText("Nguyễn Nam, Vũ Giang và 2 em khác", substring = true)).assertExists()
        press(hasText("Ở lại"))
        compose.waitGone("Còn 4 link chưa chia sẻ")
        press(hasContentDescription("Quay lại"))
        press(hasText("Rời màn"))
        compose.waitForText("Tìm học sinh")
    }

    @Test
    fun em_da_nghi_gia_dinh_het_quyen_xem_thi_bo_qua_va_bao_o_ket_qua() {
        open()
        val ended = ApiError.Http(ApiError.CONFLICT_STALE, 409, JsonObject(mapOf("reason" to JsonPrimitive("family_access_ended"))))
        api.fail = { if (it == "invite:s1") ended else null }
        press(hasText("Tạo 5 link mời"))
        compose.waitForText("ĐÃ CHIA SẺ 0/4 LINK")
        compose.onNode(hasText("Lê Chi đã nghỉ và gia đình không còn quyền xem. Cho em học lại rồi mời.")).assertExists()
        compose.onNode(hasContentDescription("Tạo lại link cho phụ huynh Lê Chi")).assertDoesNotExist()
    }

    @Test
    fun chia_se_het_thi_roi_man_khong_hoi() {
        api.roster = RosterDto(inviteRoster().items.filter { it.studentId in setOf("s0", "s1") })
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val chooser = instrumentation.addMonitor(IntentFilter(Intent.ACTION_CHOOSER), Instrumentation.ActivityResult(0, null), true)
        compose.setContent { ClassesHarness(api, "detail", MutableStateFlow(null), online = online) }
        press(hasText("Mời phụ huynh cả lớp"))
        press(hasText("Tạo 1 link mời"))
        press(hasContentDescription("Chia sẻ link cho phụ huynh Lê Chi"))
        press(hasText("Khác"))
        compose.waitForText("Đã chia sẻ hết link")
        compose.onNode(hasText("Đã chia sẻ")).assertExists()
        assertEquals(1, chooser.hits)
        instrumentation.removeMonitor(chooser)
        press(hasText("Xong"))
        compose.waitForText("Tìm học sinh")
    }

    @Test
    fun mat_mang_khong_tao_duoc_link_da_co_van_chia_se_duoc() {
        open()
        press(hasContentDescription("Tạo link mới cho phụ huynh Trần Bình"))
        compose.waitForText("ĐÃ CHIA SẺ 0/1 LINK")
        online.value = false
        compose.waitForText("Cần có mạng để tạo link.")
        compose.onNode(hasText("Tạo 5 link mời") and hasClickAction()).assertIsNotEnabled()
        press(hasContentDescription("Chia sẻ link cho phụ huynh Trần Bình"))
        press(hasText("Sao chép"))
        compose.waitForText("Đã chia sẻ hết link")
        // Máy có thể chặn đọc bộ nhớ tạm khi cửa sổ chưa có tiêu điểm: chỉ kiểm khi đọc được.
        compose.runOnIdle {
            val clip = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java).primaryClip
            if (clip != null) assertTrue(clip.getItemAt(0).text.contains("Trần Bình"))
        }
    }

    @Test
    fun lop_chi_doc_an_loi_vao() {
        val readOnly = fakeApi(classDetail(readOnly = true)).apply { roster = inviteRoster() }
        compose.setContent { ClassesHarness(readOnly, "detail", MutableStateFlow(null)) }
        compose.waitForText("Tất cả 8")
        compose.onAllNodesWithText("Mời phụ huynh cả lớp").assertCountEquals(0)
    }
}
