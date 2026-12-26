package vn.dayhoc.app.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Màn lưu xong đúng lúc push mở màn Thông báo chồng lên. */
class CloseWhenTopTest {
    @get:Rule
    val compose = createComposeRule()

    private val saved = MutableStateFlow(false)
    private lateinit var nav: NavHostController

    private fun show() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = "goc") {
                composable("goc") { Text("Gốc") }
                composable("form") { entry ->
                    val done by saved.collectAsState()
                    val close = rememberWhenTop(nav, entry) { nav.popBackStack() }
                    LaunchedEffect(done) { if (done) close() }
                    Text("Đang lưu")
                }
                composable("thong-bao") { Text("Thông báo") }
            }
        }
        compose.runOnIdle { nav.navigate("form") }
        compose.waitForIdle()
    }

    private fun route() = compose.runOnIdle { nav.currentDestination?.route }

    @Test
    fun luu_xong_khi_o_tren_cung_thi_dong() {
        show()
        compose.runOnIdle { saved.value = true }
        assertEquals("goc", route())
    }

    @Test
    fun luu_xong_khi_dang_bi_che_thi_khong_dong_man_o_tren_va_tu_dong_khi_len_lai() {
        show()
        compose.runOnIdle { nav.navigate("thong-bao") }
        compose.onNode(hasText("Thông báo")).assertExists()
        compose.runOnIdle { saved.value = true }
        assertEquals("thong-bao", route())
        compose.runOnIdle { nav.popBackStack() }
        assertEquals("goc", route())
    }

    @Test
    fun luu_xong_giua_luc_chuyen_man_roi_quay_ve_ngay_thi_van_dong() {
        show()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { nav.navigate("thong-bao") }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnUiThread { saved.value = true }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnUiThread { assertEquals("thong-bao", nav.currentDestination?.route) }
        // Màn cũ chưa kịp rời giao diện nên hiệu ứng của nó không chạy lại.
        compose.runOnUiThread { nav.popBackStack() }
        compose.mainClock.autoAdvance = true
        assertEquals("goc", route())
    }
}
