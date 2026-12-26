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

    /** L16b, L16c: dấu còn sau khi mở lại app, chỉ đúng tài khoản và tenant thấy, không ghi đè được. */
    @Test
    fun dau_ghi_thu_con_sau_khi_mo_lai_va_tach_theo_chu() = runBlocking {
        val a = OutboxOwner("A", "t1")
        val mark = PaymentAttempt("i1", "s1", "TH-1", "k1", "{\"amount\":500000}", 10)
        store().addPaymentAttempt(a, mark)

        val reopened = store()
        assertEquals(listOf(mark), reopened.paymentAttempts(a, "s1"))
        assertTrue(reopened.paymentAttempts(OutboxOwner("B", "t1"), "s1").isEmpty())
        assertTrue(reopened.paymentAttempts(OutboxOwner("A", "t2"), "s1").isEmpty())
        assertTrue(runCatching { reopened.addPaymentAttempt(a, mark.copy(idempotencyKey = "k2")) }.isFailure)

        reopened.wipe("B")
        assertEquals(1, store().paymentAttemptCountOf("A"))
        store().removePaymentAttempt("k1")
        assertEquals(0, store().paymentAttemptCountOf("A"))
    }

    /** D1-16: bản lưu còn sau khi mở lại app; đăng xuất thì mất, ghi muộn của người vừa đăng xuất bị bỏ. */
    @Test
    fun ban_luu_con_sau_khi_mo_lai_va_mat_khi_dang_xuat() = runBlocking {
        val a = OutboxOwner("A", "t1")
        store().apply {
            rememberUser("A")
            adopt(a)
            enqueue(batch("k").copy(owner = OutboxOwner("B", "t1")))
            cache("schedule", "A", "t1", "{}")
            put("s1", a, "{}")
        }
        val reopened = store()
        assertEquals("{}", reopened.cached("schedule", "A", "t1")?.json)
        assertEquals("{}", reopened.get("s1", a))

        reopened.wipe("A")
        reopened.cache("schedule", "A", "t1", "muộn")
        reopened.put("s1", a, "muộn")
        assertEquals(null, reopened.cached("schedule", "A", "t1"))
        assertEquals(null, reopened.get("s1", a))
        // Điểm danh chưa gửi của người khác còn nguyên.
        assertEquals(listOf("k"), reopened.all().map { it.idempotencyKey })
        reopened.remove("k")
    }
}
