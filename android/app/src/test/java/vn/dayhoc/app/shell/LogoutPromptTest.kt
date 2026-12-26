package vn.dayhoc.app.shell

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.dayhoc.app.adoptThenSync
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.today.OutboxSessions

class LogoutPromptTest {
    @Test
    fun `con buoi thi hoi, het thi dang xuat luon`() = runTest {
        assertNull(unsyncedPrompt { OutboxSessions() })
        assertEquals(UnsyncedPrompt(2), unsyncedPrompt { OutboxSessions(pending = setOf("a", "b")) })
    }

    @Test
    fun `khong doc duoc thi van hoi, khong sap`() = runTest {
        assertEquals(UnsyncedPrompt(null), unsyncedPrompt { error("Keystore") })
    }

    @Test
    fun `gan chu xong thi gui ngay diem danh con lai`() = runTest {
        val log = mutableListOf<String>()
        adoptThenSync(OutboxOwner("u1", "t1"), { log += "adopt ${it.userId}" }, { log += "sync" })
        assertEquals(listOf("adopt u1", "sync"), log)
    }
}
