package vn.dayhoc.app.teacher.today

import kotlinx.serialization.json.Json
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionDtoTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun dto(extra: String) = json.decodeFromString<SessionDto>(
        """{"id":"s","classId":"c","className":"Toán 9A","startsAt":"2026-11-09T17:30:00+07:00","endsAt":"2026-11-09T19:00:00+07:00","status":"planned"$extra}""",
    )

    @Test
    fun `thieu isMakeup thi mac dinh false`() = assertFalse(dto("").isMakeup)

    @Test
    fun `isMakeup true va makeupOf duoc doc`() = assertTrue(dto(""","isMakeup":true,"makeupOf":"s0"""").isMakeup)
}
