package vn.dayhoc.app.teacher.classes

import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

private val NOW = Instant.parse("2026-12-10T02:00:00Z")

private fun guardian(id: String, status: String, invite: String? = null) =
    RosterGuardianDto(id, "PH $id", status, invite?.let { LatestInviteDto(it, "2026-12-15T09:00:00+07:00") }, "mother")

private fun item(id: String, vararg guardians: RosterGuardianDto) = RosterItemDto(id, "Em $id", "active", "not_invited", guardians.toList())

private fun tenStudents() = RosterDto((1..10).map { item("s$it", guardian("g$it", "not_invited")) })

private fun row(student: String, state: LinkState, guardian: String = "g$student") =
    LinkRow(Invitee(student, "Em $student", guardian, "PH", "mother", InviteState.NotInvited, null, InviteAction.Create(guardian)), state)

class InviteAllRulesTest {
    @Test
    fun `chia nhom, em hai phu huynh la hai dong`() {
        val p = invitePlan(
            RosterDto(
                listOf(
                    item("1", guardian("a", "not_invited"), guardian("b", "expired", "ib")),
                    item("2", guardian("c", "invited", "ic")),
                    item("3", guardian("d", "activated")),
                    item("4"),
                ),
            ),
            NOW,
        )
        assertEquals(listOf("a", "b"), p.toCreate.map { it.guardianId })
        assertEquals(listOf(InviteAction.Create("a"), InviteAction.Resend("ib")), p.toCreate.map { it.action })
        assertEquals(listOf("c"), p.invited.map { it.guardianId })
        assertEquals(2L, p.invited[0].invitedDaysAgo)
        assertEquals(InviteAction.Resend("ic"), p.invited[0].action)
        assertEquals(1, p.activated)
        assertEquals(listOf("4" to "Em 4"), p.noGuardian)
    }

    @Test
    fun `link chua chia se tinh ca dong chua ro, moi em mot ten`() {
        val invite = ShareInvite("x", "u", "c")
        val rows = listOf(
            row("1", LinkState.Ready(invite)), row("1", LinkState.Ready(invite), "g1b"), row("2", LinkState.Ready(invite, ShareWay.Copied)),
            row("3", LinkState.Unsure), row("4", LinkState.Failed), row("5", LinkState.NotCreated),
        )
        assertEquals(3, unshared(rows).size)
        assertEquals(listOf("Em 1", "Em 3"), studentNames(unshared(rows)))
        assertEquals(listOf("3", "4", "5"), rows.filter { canRetry(it.state) }.map { it.who.studentId })
    }

    @Test
    fun `loi vao o T06 dem phu huynh chua kich hoat, an khi tim hoac lop chi doc`() {
        val d = ClassDetailDto("c", "Toán", "Toán", 9, "offline", startDate = "2026-12-01")
        val rows = listOf(item("1", guardian("a", "activated"), guardian("b", "expired", "i")), item("2", guardian("c", "invited", "j")), item("3")).map { toStudentRow(it, NOW) }
        assertEquals(2, ClassDetailUiState(d, rows).inviteAllCount)
        assertEquals(0, ClassDetailUiState(d, rows, query = "a").inviteAllCount)
        assertEquals(0, ClassDetailUiState(d.copy(readOnly = true), rows).inviteAllCount)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class InviteAllViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeClassesApi().apply { roster = tenStudents() }
    private var online = true
    private val InviteAllViewModel.s get() = state.value
    private fun InviteAllViewModel.stateOf(student: String) = s.links.first { it.who.studentId == student }.state
    private val invites get() = api.calls.filter { it.startsWith("invite") || it.startsWith("resend") }

    private fun TestScope.vm() = InviteAllViewModel(api, "c1", { online }) { NOW }.also { advanceUntilIdle() }

    @Test
    fun `D2-03 em thu 4 loi thi chin link co, tao lai chi goi em thu 4`() = runTest {
        val vm = vm()
        api.fail = { if (it == "invite:s4") ApiError.Http("X", 403) else null }
        vm.createAll()
        vm.createAll()
        advanceUntilIdle()
        assertEquals((1..10).map { "invite:s$it" }, invites)
        assertEquals(9, vm.s.links.count { it.state is LinkState.Ready })
        assertEquals(LinkState.Failed, vm.stateOf("s4"))
        assertTrue(vm.s.batchRun)
        assertNull(vm.s.progress)

        api.fail = { null }
        api.calls.clear()
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(listOf("invite:s4"), invites)
        assertEquals((1..10).map { "s$it" }, vm.s.links.map { it.who.studentId })
        assertEquals(10, unshared(vm.s.links).size)
    }

    @Test
    fun `tai lai roster truoc khi tao, ai vua kich hoat thi bo qua`() = runTest {
        val vm = vm()
        api.roster = RosterDto(listOf(item("s1", guardian("g1", "activated")), item("s2", guardian("g2", "expired", "i2"))))
        vm.createAll()
        advanceUntilIdle()
        assertEquals(listOf("resend:i2"), invites)
    }

    @Test
    fun `tai lai loi thi chua tao gi`() = runTest {
        val vm = vm()
        api.fail = { ApiError.Network }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), invites)
        assertFalse(vm.s.busy)
        assertFalse(vm.s.batchRun)
        assertEquals(10, vm.s.toCreate.size)
    }

    @Test
    fun `mat phan hoi tu gui lai mot lan cung khoa, van vay thi chua ro, tao lai van cung khoa`() = runTest {
        api.roster = RosterDto(listOf(item("s1", guardian("g1", "not_invited")), item("s2", guardian("g2", "not_invited"))))
        val vm = vm()
        api.fail = { if (it == "invite:s1") ApiError.Timeout else null }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(listOf("invite:s1", "invite:s1", "invite:s2"), invites)
        assertEquals(LinkState.Unsure, vm.stateOf("s1"))
        assertTrue(vm.stateOf("s2") is LinkState.Ready)

        // 429 lúc tạo lại không xóa được chỗ chưa rõ.
        api.fail = { if (it == "invite:s1") ApiError.Http(ApiError.RATE_LIMITED, 429) else null }
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(LinkState.Unsure, vm.stateOf("s1"))
        api.fail = { null }
        vm.create(vm.s.links[0].who)
        advanceUntilIdle()
        assertTrue(vm.stateOf("s1") is LinkState.Ready)
        assertEquals(1, (api.inviteKeys.take(2) + api.inviteKeys.takeLast(2)).distinct().size)
    }

    @Test
    fun `429 va mat mang thi dung, dong con lai la chua tao`() = runTest {
        val vm = vm()
        api.fail = { if (it == "invite:s3") ApiError.Http(ApiError.RATE_LIMITED, 429) else null }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(3, invites.size)
        assertEquals(8, vm.s.links.count { it.state == LinkState.NotCreated })
        assertEquals(R.string.invite_rate_limited, vm.s.snack!!.res)

        api.calls.clear()
        api.fail = { if (it == "invite:s5") { online = false; null } else null }
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(listOf("invite:s3", "invite:s4", "invite:s5"), invites)
        assertEquals(5, vm.s.links.count { it.state == LinkState.NotCreated })
        assertEquals(5, vm.s.links.count { it.state is LinkState.Ready })
    }

    @Test
    fun `lui khi dang tao thi dung sau link hien tai`() = runTest {
        val vm = vm()
        api.fail = { if (it == "invite:s2") vm.stop(); null }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(2, invites.size)
        assertEquals(2, vm.s.links.count { it.state is LinkState.Ready })
        assertEquals(8, vm.s.links.count { it.state == LinkState.NotCreated })
        assertFalse(vm.s.busy)
    }

    @Test
    fun `409 va 402 bao dung ly do, khong co nut`() = runTest {
        val vm = vm()
        api.fail = {
            when (it) {
                "invite:s1" -> ApiError.Http(ApiError.CONFLICT_STALE, 409)
                "invite:s2" -> ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402)
                else -> null
            }
        }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(LinkState.Activated, vm.stateOf("s1"))
        assertEquals(LinkState.ReadOnly, vm.stateOf("s2"))
        assertEquals(0, vm.s.retryable.size)
    }

    @Test
    fun `em da nghi, gia dinh het quyen xem thi bo qua em do va di tiep`() = runTest {
        api.roster = RosterDto(listOf(item("s1", guardian("g1", "not_invited")), item("s2", guardian("g2", "expired", "i2")), item("s3", guardian("g3", "not_invited")), item("s4", guardian("g4", "not_invited"))))
        val vm = vm()
        api.fail = {
            when (it) {
                "invite:s1", "resend:i2" -> api.conflict("family_access_ended")
                "invite:s3" -> api.conflict("ly_do_la")
                else -> null
            }
        }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(LinkState.FamilyEnded, vm.stateOf("s1"))
        assertEquals(LinkState.FamilyEnded, vm.stateOf("s2"))
        assertEquals("lý do lạ như cũ", LinkState.Activated, vm.stateOf("s3"))
        assertTrue(vm.stateOf("s4") is LinkState.Ready)
        assertEquals("không có nút tạo lại", 0, vm.s.retryable.size)
        assertEquals(1, unshared(vm.s.links).size)
    }

    @Test
    fun `chi dong bang chia se thi chua tinh la da chia se`() = runTest {
        api.roster = RosterDto(listOf(item("s1", guardian("g1", "not_invited"))))
        val vm = vm()
        vm.createAll()
        advanceUntilIdle()
        vm.openShare("g1")
        vm.closeShare()
        assertEquals(1, unshared(vm.s.links).size)
        vm.openShare("g1")
        vm.shared("g1", ShareWay.Copied)
        vm.closeShare()
        assertEquals(0, unshared(vm.s.links).size)
        assertEquals(ShareWay.Copied, (vm.stateOf("s1") as LinkState.Ready).shared)
    }

    @Test
    fun `tao link moi cho nguoi da moi chi dung dong do, app mo lai thay o Da moi`() = runTest {
        api.roster = RosterDto(listOf(item("s1", guardian("g1", "invited", "i1")), item("s2", guardian("g2", "not_invited")), item("s3", guardian("g3", "invited", "i3"))))
        val vm = vm()
        vm.create(vm.s.invited[0])
        advanceUntilIdle()
        assertEquals(listOf("resend:i1"), invites)
        assertEquals(listOf("g3"), vm.s.invited.map { it.guardianId })
        assertEquals(listOf("g2"), vm.s.toCreate.map { it.guardianId })
        assertFalse(vm.s.batchRun)
        // Màn dựng lại từ đầu: không còn link nào, chỉ còn đường tạo mới.
        val again = vm()
        assertEquals(0, again.s.links.size)
        assertEquals(listOf("g1", "g3"), again.s.invited.map { it.guardianId })
    }

    @Test
    fun `loi tai lan dau, thu lai duoc`() = runTest {
        api.fail = { ApiError.Network }
        val vm = vm()
        assertTrue(vm.s.failed)
        api.fail = { null }
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.failed)
        assertEquals(10, vm.s.toCreate.size)
    }

    private fun TestScope.unsureS1(roster: RosterDto): InviteAllViewModel {
        api.roster = roster
        val vm = vm()
        api.fail = { if (it == "invite:s1") ApiError.Timeout else null }
        vm.createAll()
        advanceUntilIdle()
        assertEquals(LinkState.Unsure, vm.stateOf("s1"))
        api.calls.clear()
        return vm
    }

    @Test
    fun `chua ro ma 409 vi het han phat lai thi khong bao da kich hoat, tao lai bang link moi`() = runTest {
        val vm = unsureS1(RosterDto(listOf(item("s1", guardian("g1", "not_invited")))))
        // Server đã tạo link ở lần mất phản hồi.
        api.roster = RosterDto(listOf(item("s1", guardian("g1", "invited", "i1"))))
        api.fail = { if (it == "invite:s1") ApiError.Http(ApiError.CONFLICT_STALE, 409) else null }
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(LinkState.Failed, vm.stateOf("s1"))
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(listOf("invite:s1", "resend:i1"), invites)
        assertTrue(vm.stateOf("s1") is LinkState.Ready)
        assertEquals(2, api.inviteKeys.distinct().size)
    }

    @Test
    fun `chua ro ma gap loi chac chan thi van chua ro`() = runTest {
        val vm = unsureS1(RosterDto(listOf(item("s1", guardian("g1", "not_invited")))))
        for (e in listOf(ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402), ApiError.Http("FORBIDDEN", 403), ApiError.Http("NOT_FOUND", 404))) {
            api.fail = { if (it == "invite:s1") e else null }
            vm.retryAll()
            advanceUntilIdle()
            assertEquals(LinkState.Unsure, vm.stateOf("s1"))
        }
        assertEquals(1, unshared(vm.s.links).size)
        // Gia đình hết quyền xem: link lần trước có tạo ra cũng không dùng được, không còn gì để giữ.
        api.fail = { if (it == "invite:s1") api.conflict("family_access_ended") else null }
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(LinkState.FamilyEnded, vm.stateOf("s1"))
        assertEquals(0, unshared(vm.s.links).size)
    }

    @Test
    fun `tao lai tai roster truoc, khong thu hoi link may khac vua tao, nguoi da go thi bo dong`() = runTest {
        api.roster = RosterDto((1..4).map { item("s$it", guardian("g$it", "not_invited")) })
        val vm = vm()
        api.fail = { if (it.startsWith("invite")) ApiError.Http("X", 403) else null }
        vm.createAll()
        advanceUntilIdle()
        api.fail = { null }
        api.calls.clear()
        api.roster = RosterDto(
            listOf(item("s1", guardian("g1", "invited", "i1")), item("s2"), item("s3", guardian("g3", "activated")), item("s4", guardian("g4", "not_invited"))),
        )
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(listOf("roster", "invite:s4"), api.calls)
        assertEquals(listOf("s3", "s4"), vm.s.links.map { it.who.studentId })
        assertEquals(LinkState.Activated, vm.stateOf("s3"))
        assertEquals(listOf("g1"), vm.s.invitedElsewhere.map { it.guardianId })
        assertEquals(R.string.invite_all_elsewhere, vm.s.snack!!.res)

        // Bấm "Tạo link mới" sau khi đã thấy: làm theo.
        vm.create(vm.s.invitedElsewhere[0])
        advanceUntilIdle()
        assertEquals("resend:i1", api.calls.last())
        assertEquals(0, vm.s.invitedElsewhere.size)
    }

    @Test
    fun `tao lai ma khong tai duoc roster thi giu nguyen dong`() = runTest {
        val vm = unsureS1(RosterDto(listOf(item("s1", guardian("g1", "not_invited")))))
        api.fail = { ApiError.Network }
        vm.retryAll()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), invites)
        assertEquals(LinkState.Unsure, vm.stateOf("s1"))
        assertFalse(vm.s.busy)
        assertEquals(R.string.today_refresh_failed, vm.s.snack!!.res)
    }
}
