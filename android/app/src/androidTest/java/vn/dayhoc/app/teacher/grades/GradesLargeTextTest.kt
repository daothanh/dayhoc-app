package vn.dayhoc.app.teacher.grades

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import vn.dayhoc.app.core.designsystem.DhTabs
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.localdb.CachedJson
import vn.dayhoc.app.core.localdb.JsonCache

private object NoGrades : GradesApi {
    override suspend fun list(classId: String) = GradeItemListDto(emptyList())
    override suspend fun create(classId: String, key: String, body: JsonObject): Response<GradeItemDto> = error("không gọi")
    override suspend fun update(id: String, key: String, body: JsonObject): Response<GradeItemDto> = error("không gọi")
    override suspend fun delete(id: String, key: String, force: Boolean?): Response<Unit> = error("không gọi")
    override suspend fun gradebook(id: String): GradebookDto = error("không gọi")
    override suspend fun putGrades(id: String, key: String, body: JsonObject): Response<PutGradesResultDto> = error("không gọi")
}

/** Chữ 130% và 200% ở màn rộng 360dp: sổ điểm và form đầu điểm không cắt chữ nào. */
class GradesLargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    private val item = GradeItemDto("g1", "Thi thử tháng 10, đề chung của các lớp ôn thi vào 10", "mock_exam", "2026-10-31", 100.0, 2.0, 19, 1, 4, scaleLocked = true)

    private fun show(scale: Float, content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            TeachHubTheme { Box(Modifier.width(360.dp)) { content() } }
        }
    }

    /** Mọi chữ tĩnh trên màn, trừ ô nhập (cuộn ngang được). */
    private fun assertNothingCut() {
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and !hasSetTextAction(), useUnmergedTree = true)
        val nodes = texts.fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        val results = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { nodes.forEach { it.config[SemanticsActions.GetTextLayoutResult].action!!(results) } }
        results.forEach { r ->
            val text = r.layoutInput.text.text
            val last = r.lineCount - 1
            assertFalse("$text có dấu …", r.isLineEllipsized(last))
            assertTrue("$text bị cắt chiều cao", r.getLineBottom(last) <= r.size.height + 1)
            for (line in 0..last) assertTrue("$text bị cắt chiều ngang", r.getLineRight(line) - r.getLineLeft(line) <= r.size.width + 1)
        }
    }

    private fun book(scale: Float) {
        show(scale) {
            LazyColumn {
                item { DhTabs(listOf("Học sinh", "Điểm", "Cài đặt"), 1, {}) }
                gradeBook(GradeBookUiState(listOf(item), loading = false), offline = false, writable = true, onRetry = {}, onOpen = {})
            }
        }
        compose.onNode(hasText(item.name)).assertExists()
        assertNothingCut()
        // Gạch chân của ba tab thẳng hàng.
        val tabs = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes()
        assertTrue(tabs.map { it.boundsInRoot.bottom }.distinct().size == 1)
    }

    private fun form(scale: Float) {
        val vm = GradeItemViewModel(NoGrades, "c1", item, LocalDate.of(2026, 11, 12))
        show(scale) { GradeItemScreen(vm, "Toán 9A", MutableStateFlow(false), onClose = {}, onDone = {}) }
        compose.onNode(hasText("Cần có mạng để lưu.")).assertExists()
        compose.onNode(hasText("Xóa đầu điểm")).assertIsNotEnabled()
        assertNothingCut()
    }

    @Test
    fun so_diem_chu_130_khong_cat_chu() = book(1.3f)

    @Test
    fun so_diem_chu_200_khong_cat_chu() = book(2f)

    @Test
    fun form_dau_diem_chu_130_khong_cat_chu() = form(1.3f)

    @Test
    fun form_dau_diem_chu_200_khong_cat_chu() = form(2f)

    private fun entry(id: String, name: String, score: Double? = null, comment: String? = null, status: String = "active", average: Double? = 7.1) =
        GradebookRowDto(id, name, status, status != "left", score, comment, willNotify = true, average)

    private val rows = listOf(
        entry("a", "Nguyễn Hoàng Bảo Ngọc Anh Thư Diệu Linh"),
        entry("b", "Phạm Dũng", 0.0, status = "paused", average = 5.5),
        entry("c", "Cao Quân", 6.0, "Cần đọc kỹ đề", status = "left"),
    )

    private fun entryTable(scale: Float) {
        val api = object : GradesApi by NoGrades {
            override suspend fun gradebook(id: String) = GradebookDto(item.copy(scale = 10.0), rows)
        }
        val vm = GradeEntryViewModel(api, item, NoCache, { null }, SavedStateHandle(), ZoneId.of("Asia/Ho_Chi_Minh"))
        show(scale) { GradeEntryScreen(vm, "Toán 9A", MutableStateFlow(true), onBack = {}, onEditItem = {}, onOpenPlan = {}) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Phạm Dũng", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { vm.score("a", "12") }
        compose.waitForIdle()
        assertNothingCut()
    }

    private fun conflicts(scale: Float) {
        val cells = listOf(GradeCell(rows[0], ScoreEdit(7.5, "7"), CommentEdit("Bài làm tốt hơn lần trước", "Trình bày sạch, cần xem lại hằng đẳng thức")))
        val s = GradeEntryUiState(item, cells = cells, conflicts = listOf(GradeConflict("a", listOf(GradePart.Score, GradePart.Comment))), resolving = true, left = listOf("Phạm Dũng", "Lê Chi"))
        show(scale) { GradeConflictScreen(s, online = true, noParents = false, onChoose = { _, _, _ -> }, onBack = {}, onSave = {}) }
        compose.onNode(hasText("Còn 2 chỗ chưa chọn")).assertExists()
        assertNothingCut()
    }

    @Test
    fun nhap_diem_chu_130_khong_cat_chu() = entryTable(1.3f)

    @Test
    fun nhap_diem_chu_200_khong_cat_chu() = entryTable(2f)

    @Test
    fun man_chon_chu_130_khong_cat_chu() = conflicts(1.3f)

    @Test
    fun man_chon_chu_200_khong_cat_chu() = conflicts(2f)
}

private object NoCache : JsonCache {
    override fun userId(): String? = null
    override suspend fun cached(kind: String, userId: String, tenantId: String): CachedJson? = null
    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) = Unit
    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) = Unit
}
