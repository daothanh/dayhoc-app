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
        assertNull(unsyncedPrompt({ OutboxSessions() }, { 0 }))
        assertEquals(UnsyncedPrompt(2), unsyncedPrompt({ OutboxSessions(pending = setOf("a", "b")) }, { 0 }))
    }

    @Test
    fun `AC34 con lan ghi thu chua ro thi hoi, ke ca khi khong con buoi nao`() = runTest {
        assertEquals(UnsyncedPrompt(0, attempts = 1), unsyncedPrompt({ OutboxSessions() }, { 1 }))
        assertEquals(UnsyncedPrompt(1, attempts = 2), unsyncedPrompt({ OutboxSessions(pending = setOf("a")) }, { 2 }))
    }

    @Test
    fun `khong doc duoc thi van hoi, khong sap`() = runTest {
        assertEquals(UnsyncedPrompt(null), unsyncedPrompt({ error("Keystore") }, { 0 }))
        assertEquals(UnsyncedPrompt(null), unsyncedPrompt({ OutboxSessions() }, { error("Keystore") }))
    }

    @Test
    fun `gan chu xong thi gui ngay diem danh con lai`() = runTest {
        val log = mutableListOf<String>()
        adoptThenSync(OutboxOwner("u1", "t1"), { log += "adopt ${it.userId}" }, { log += "sync" })
        assertEquals(listOf("adopt u1", "sync"), log)
    }
}
