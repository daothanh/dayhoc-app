package vn.dayhoc.app.parent

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme

/** Chữ 100% và 200% ở màn rộng 360dp: khối Điểm và P20 không cắt chữ; chữ lớn thì điểm xuống dưới tên. */
class ChildGradesLargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    private val long = FamilyGradeDto("g2", "Thi thử tháng 10, đề chung của các lớp ôn thi vào 10", "mock_exam", "2026-10-31", 100.0, 2.0, 65.25, "Còn thiếu bài 4, nộp bổ sung trong tuần này.")
    private val klass = FamilyGradeClassDto("c1", "Toán 8 · HK1", "archived", 8.2, listOf(FamilyGradeDto("g1", "Kiểm tra 15 phút số 1", "test", "2026-11-05", 10.0, 1.0, 8.0), long, long.copy("g3", score = null)))

    private fun show(scale: Float, content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            TeachHubTheme { Box(Modifier.width(360.dp)) { content() } }
        }
    }

    private fun assertNothingCut() {
        val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        val results = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { nodes.forEach { it.config[SemanticsActions.GetTextLayoutResult].action!!(results) } }
        results.forEach { r ->
            val text = r.layoutInput.text.text
            val last = r.lineCount - 1
            assertFalse("$text có dấu …", r.isLineEllipsized(last))
            assertTrue("$text bị cắt chiều cao", r.getLineBottom(last) <= r.size.height + 1)
        }
    }

    private fun screen(scale: Float) {
        val vm = FamilyGradesViewModel(OneChildApi(FamilyGradesDto(listOf(klass))))
        show(scale) { ChildGradesScreen(vm, "s1", "Nguyễn Nam", "c1", "Toán 8 · HK1", "g1", MutableStateFlow(true), ZoneId.systemDefault(), {}, {}, {}) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Mới", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertNothingCut()
        val title = compose.onNodeWithText("Kiểm tra 15 phút số 1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val score = compose.onNodeWithText("8/10", useUnmergedTree = true).assertExists().getUnclippedBoundsInRoot()
        if (scale >= 1.3f) assertTrue(score.top >= title.bottom) else assertTrue(score.left >= title.right)
        // TalkBack đọc cả dòng một lần.
        compose.onNode(hasText("Kiểm tra 15 phút số 1") and hasText("8/10") and hasText("Mới")).assertExists()
    }

    @Test
    fun P20_chu_100() = screen(1f)

    @Test
    fun P20_chu_130() = screen(1.3f)

    @Test
    fun P20_chu_200() = screen(2f)

    @Test
    fun khoi_diem_chu_200() {
        val s = FamilyGradesUiState("s1", listOf(klass, klass.copy("c2", "Tiếng Anh 9 – Nhóm 2", "current", null, emptyList())), Instant.EPOCH)
        show(2f) { Column(Modifier.verticalScroll(rememberScrollState())) { GradesBlock(s, "s1", ZoneId.systemDefault(), {}, {}) } }
        // TalkBack đọc cả dòng một lần, kể cả lớp chưa có điểm nên không chạm được.
        compose.onNode(hasText("Tiếng Anh 9 – Nhóm 2") and hasText("Chưa có điểm")).assertIsDisplayed()
        assertNothingCut()
    }
}

/** Chỉ trả lời điểm. */
internal class OneChildApi(private val data: FamilyGradesDto) : ParentApi {
    override suspend fun grades(studentId: String) = data
    override suspend fun consentStatus(role: String) = error("không gọi")
    override suspend fun acceptConsent(key: String, body: ConsentRequest) = error("không gọi")
    override suspend fun students() = error("không gọi")
    override suspend fun attendance(studentId: String, week: String?) = error("không gọi")
    override suspend fun absences(studentId: String) = error("không gọi")
    override suspend fun reportAbsence(key: String, body: AbsenceRequestBody) = error("không gọi")
    override suspend fun cancelAbsence(id: String) = error("không gọi")
    override suspend fun redeemCode(key: String, body: RedeemCodeRequest) = error("không gọi")
    override suspend fun previewInvite(body: InviteTokenRequest) = error("không gọi")
    override suspend fun acceptInvite(key: String, body: InviteTokenRequest) = error("không gọi")
    override suspend fun invoices(studentId: String?, cursor: String?) = error("không gọi")
    override suspend fun invoice(id: String) = error("không gọi")
    override suspend fun paymentClaim(invoiceId: String, key: String, body: PaymentClaimBody) = error("không gọi")
}
