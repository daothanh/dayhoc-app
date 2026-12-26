package vn.dayhoc.app.core.push

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakePushApi : PushApi {
    val registered = mutableListOf<PushRegisterRequest>()
    val unregistered = mutableListOf<PushUnregisterRequest>()
    var fail = false
    override suspend fun register(body: PushRegisterRequest) {
        if (fail) throw IOException("x")
        registered += body
    }
    override suspend fun unregister(body: PushUnregisterRequest) {
        if (fail) throw IOException("x")
        unregistered += body
    }
}

class PushTest {
    private val api = FakePushApi()
    private var user: String? = "u1"
    private var token: String? = "t1"
    private var deleted = 0
    private val registrar = PushRegistrar(api, { user }, { token }, { deleted++ })

    @Test
    fun `kenh la hoac thieu roi ve general`() {
        assertEquals("attendance", PushChannels.resolve("attendance"))
        assertEquals("billing", PushChannels.resolve("billing"))
        assertEquals("general", PushChannels.resolve(null))
        assertEquals("general", PushChannels.resolve("promo"))
    }

    @Test
    fun `chi mo man thong bao khi co notificationId`() {
        assertEquals(PushTap("n1", "invoice_issued"), pushTap(mapOf("notificationId" to "n1", "type" to "invoice_issued")::get))
        assertEquals(PushTap("n1", null), pushTap(mapOf("notificationId" to "n1")::get))
        assertNull(pushTap(mapOf("notificationId" to " ")::get))
        assertNull(pushTap(mapOf("type" to "absence")::get))
    }

    @Test
    fun `quyen chi xin tren API 33 khi chua cap va chua tung xin`() {
        assertTrue(shouldAskNotificationPermission(33, granted = false, alreadyAsked = false))
        assertFalse(shouldAskNotificationPermission(32, false, false))
        assertFalse(shouldAskNotificationPermission(34, true, false))
        assertFalse(shouldAskNotificationPermission(34, false, true))
    }

    @Test
    fun `register khong goi lai cung nguoi cung token`() = runTest {
        registrar.register()
        registrar.register()
        assertEquals(listOf(PushRegisterRequest("u1", "t1", "android")), api.registered)
        token = "t2"
        registrar.register()
        assertEquals(listOf("t1", "t2"), api.registered.map { it.deviceToken })
    }

    @Test
    fun `chua dang nhap thi khong register, loi thi im lang va thu lai lan sau`() = runTest {
        user = null
        registrar.register()
        assertTrue(api.registered.isEmpty())
        user = "u1"
        api.fail = true
        registrar.register()
        api.fail = false
        registrar.register()
        assertEquals(1, api.registered.size)
    }

    @Test
    fun `unregister goi server roi xoa token, loi server van xoa token`() = runTest {
        registrar.register()
        api.fail = true
        registrar.unregister()
        assertEquals(1, deleted)
        api.fail = false
        registrar.register() // last đã reset nên đăng ký lại
        registrar.unregister()
        assertEquals(listOf(PushUnregisterRequest("u1", "t1")), api.unregistered)
        assertEquals(2, deleted)
    }
}
