package vn.dayhoc.app.teacher.today

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.attendance.OWNER
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.OutboxState
import vn.dayhoc.app.teacher.attendance.batch

class TodayPendingTest {
    private val now = Instant.parse("2026-11-09T10:45:00Z")

    private fun s(id: String, status: String, startH: Long) = TodaySession(
        id, "Lớp $id", now.plusSeconds(startH * 3600), now.plusSeconds(startH * 3600 + 5400), SessionKind.Upcoming, null, null, null, null, status,
    )

    @Test
    fun `arrange dua buoi cho dong bo xuong nhom da diem danh va danh dau pending`() {
        val out = arrange(listOf(s("a", "planned", -3), s("b", "planned", 2), s("c", "taught", -5)), now, setOf("a"))
        assertEquals(listOf("b", "c", "a"), out.map { it.id })
        assertEquals(listOf(SessionKind.Upcoming, SessionKind.Taught, SessionKind.Taught), out.map { it.kind })
        assertEquals(listOf(false, false, true), out.map { it.pending })
    }

    @Test
    fun `khong co lo cho thi arrange nhu cu`() {
        val out = arrange(listOf(s("a", "planned", -3)), now)
        assertEquals(SessionKind.Missed, out.single().kind)
        assertEquals(false, out.single().pending)
    }

    @Test
    fun `lo het luot thu van la chua gui, chi tu choi that moi la khong nhan, chip dong bo loi giu nguyen`() {
        fun f(key: String, session: String, code: String?) = batch(key, session, state = OutboxState.Failed, errorCode = code)
        val o = outboxSessionsOf(
            listOf(
                f("k1", "5xx", "MAX_ATTEMPTS"), f("k2", "proxy", "HTTP_403"), f("k3", "no", "FORBIDDEN"), f("k4", "corrupt", "CORRUPT"),
                f("k5", "mix", "MAX_ATTEMPTS"), f("k6", "mix", "FORBIDDEN"), f("k7", "old", null),
                f("k8", "ro", ApiError.READONLY_PLAN_LIMIT),
            ),
        )
        assertEquals(setOf("5xx", "proxy"), o.waiting)
        assertEquals(setOf("no", "corrupt", "mix", "old", "ro"), o.refused)
        assertEquals(setOf("5xx", "proxy", "no", "corrupt", "mix", "old"), o.failed)
    }

    @Test
    fun `lo loi chi do lop chi doc thi cho nang cap, lo loi khac hoac lan lon thi dong bo loi`() {
        val ro = ApiError.READONLY_PLAN_LIMIT
        val o = outboxSessionsOf(
            listOf(
                batch("k1", "ro", state = OutboxState.Failed, errorCode = ro),
                batch("k2", "ro", state = OutboxState.Pending),
                batch("k3", "mix", state = OutboxState.Failed, errorCode = ro),
                batch("k4", "mix", state = OutboxState.Failed, errorCode = "FORBIDDEN"),
                batch("k5", "other", state = OutboxState.Failed, errorCode = "FORBIDDEN"),
                batch("k6", "wait", state = OutboxState.Pending),
                batch("k7", "foreign", owner = OutboxOwner("u2", "t1"), state = OutboxState.Failed, errorCode = ro),
            ),
            OWNER,
        )
        assertEquals(setOf("ro", "mix", "other", "wait"), o.pending)
        assertEquals(setOf("mix", "other"), o.failed)
        assertEquals(setOf("ro"), o.awaitingUpgrade)
        assertEquals(setOf("wait"), o.waiting)

        val out = mergePending(listOf(s("ro", "planned", -3), s("mix", "planned", -2)), o.pending, o.failed, o.awaitingUpgrade)
        assertEquals(listOf(true to false, false to true), out.map { it.awaitingUpgrade to it.syncFailed })
    }
}
