package vn.dayhoc.app.core.localdb

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import vn.dayhoc.app.teacher.attendance.OutboxBatch
import vn.dayhoc.app.teacher.attendance.OutboxOwner

private const val PREFIX = "corrupt_test_"

/** SQLCipher và Keystore thật, với tệp, prefs và khóa riêng nên không đụng dữ liệu của app trên máy. */
@RunWith(AndroidJUnit4::class)
class LocalStoreCorruptFileTest {
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = super.getDatabasePath(PREFIX + File(name).name.removePrefix(PREFIX))
        override fun deleteDatabase(name: String) = super.deleteDatabase(PREFIX + name)
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(PREFIX + name, mode)
    }

    private fun store() = LocalStore(context, keyAlias = PREFIX + "key")

    private fun batch(key: String) = OutboxBatch(key, "s-$key", OutboxOwner("A", "t1"), "d", "t", emptyList(), true, 1)

    @After
    fun clean() = runBlocking { store().wipe("A") }

    @Test
    fun tep_hong_thi_tu_tao_lai_va_luu_duoc_diem_danh() = runBlocking {
        store().enqueue(batch("old"))
        val file = context.getDatabasePath("dayhoc_local.db")
        assertTrue(file.exists())
        listOf("-wal", "-shm").forEach { File(file.path + it).delete() }
        file.writeBytes(Random(1).nextBytes(8_192))

        val reopened = store()
        assertTrue(reopened.all().isEmpty())
        reopened.enqueue(batch("new"))
        assertEquals(listOf("new"), store().all().map { it.idempotencyKey })
    }
}
