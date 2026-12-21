package vn.dayhoc.app.core.designsystem

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DhSnackbarTest {
    @Test
    fun `het 5 giay thi toast va nut an, tra null`() = runTest {
        val host = SnackbarHostState()
        val shown = async { host.showWithAction("Đã lưu", "Hoàn tác") }
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals("Hoàn tác", host.currentSnackbarData?.visuals?.actionLabel)
        advanceTimeBy(2)
        runCurrent()
        assertNull(shown.await())
        assertNull(host.currentSnackbarData)
    }

    @Test
    fun `bam nut trong 5 giay thi tra ActionPerformed`() = runTest {
        val host = SnackbarHostState()
        val shown = async { host.showWithAction("Đã lưu", "Hoàn tác") }
        advanceTimeBy(3_000)
        runCurrent()
        assertNotNull(host.currentSnackbarData)
        host.currentSnackbarData!!.performAction()
        assertEquals(SnackbarResult.ActionPerformed, shown.await())
    }
}
