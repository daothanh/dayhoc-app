package vn.dayhoc.app.core.session

import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MembershipZoneTest {
    private val device = ZoneId.of("Europe/Paris")
    private fun m(tz: String?) = MembershipDto("m1", Roles.TEACHER, "Giáo viên", "t1", timezone = tz)

    @Test
    fun `chon mui gio tenant, null hoac sai thi mui gio may`() {
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"), m("Asia/Ho_Chi_Minh").zone(device))
        assertEquals(device, m(null).zone(device))
        assertEquals(device, m("Not/AZone").zone(device))
        assertEquals(device, (null as MembershipDto?).zone(device))
    }

    @Test
    fun `doc membership co va khong co timezone`() {
        val json = Json { ignoreUnknownKeys = true }
        val res = json.decodeFromString(
            MembershipsResponse.serializer(),
            """{"items":[
              {"id":"a","role":"tenant_owner","label":"GV","tenantId":"t","timezone":"Asia/Ho_Chi_Minh","studentId":null},
              {"id":"b","role":"parent","label":"PH","tenantId":null,"timezone":null,"studentId":null},
              {"id":"c","role":"tenant_owner","label":"GV cũ","tenantId":"t"}
            ],"lastMembershipId":null}""",
        )
        assertEquals("Asia/Ho_Chi_Minh", res.items[0].timezone)
        assertNull(res.items[1].timezone)
        assertNull(res.items[2].timezone)
    }
}
