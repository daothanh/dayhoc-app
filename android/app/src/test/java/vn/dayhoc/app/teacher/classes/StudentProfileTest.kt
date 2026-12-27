package vn.dayhoc.app.teacher.classes

import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.onboarding.FeeTypes

private val NOW = Instant.parse("2026-12-10T02:00:00Z")

private fun sampleGuardian(id: String, status: String, invite: String? = null, expires: String = "2026-12-15T09:00:00+07:00") =
    GuardianDto(id, "PH $id", "mother", "0900000000", null, status, invite?.let { LatestInviteDto(it, expires) })

private fun enrollment(id: String, className: String, leftOn: String? = null, override: Long? = null, classFee: Long? = null, feeType: String? = null) =
    StudentProfileEnrollmentDto(id, "c-$id", className, "Toán", "offline", "active", "2026-12-01", leftOn, false, feeType, classFee, override)

private fun sampleProfile(guardians: List<GuardianDto> = emptyList(), enrollments: List<StudentProfileEnrollmentDto> = emptyList()) =
    StudentProfileDto(
        id = "s1",
        fullName = "Lê Chi",
        status = "active",
        guardians = guardians,
        enrollments = enrollments,
        receivables = StudentReceivableHistoryDto("s1", "Lê Chi", 0, 0, 0),
    )

// Cùng ca với StudentProfileTests bên iOS.
class StudentProfileRulesTest {
    @Test
    fun `nhan trang thai hoc va quan he phu huynh`() {
        assertEquals(R.string.student_status_active, studentStatusRes("active"))
        assertEquals(R.string.student_status_paused, studentStatusRes("paused"))
        assertEquals(R.string.student_status_left, studentStatusRes("left"))
        assertEquals(R.string.student_status_active, studentStatusRes("lạ"))

        assertEquals(R.string.student_relation_father, guardianRelationRes("father"))
        assertEquals(R.string.student_relation_mother, guardianRelationRes("mother"))
        assertEquals(R.string.student_relation_guardian, guardianRelationRes("guardian"))
        assertEquals(R.string.student_relation_guardian, guardianRelationRes("other"))
    }

    @Test
    fun `so ngay tu luc moi tinh tu han 7 ngay`() {
        // Hạn 15/12 09:00 (+07) → tạo 08/12 09:00; tới 10/12 09:00 (+07) là 2 ngày.
        assertEquals(2L, invitedDaysAgo(sampleGuardian("g", "invited", "i"), NOW))
        assertEquals(0L, invitedDaysAgo(sampleGuardian("g", "invited", "i", expires = "2026-12-17T08:00:00+07:00"), NOW))
        assertNull(invitedDaysAgo(sampleGuardian("g", "activated"), NOW))
        // Hạn đã qua lâu: kẹp về trần 7 ngày; hạn còn xa (lời mời tương lai): kẹp về 0.
        assertEquals(7L, invitedDaysAgo(sampleGuardian("g", "invited", "i", expires = "2026-12-05T09:00:00+07:00"), NOW))
        assertEquals(0L, invitedDaysAgo(sampleGuardian("g", "invited", "i", expires = "2027-01-01T09:00:00+07:00"), NOW))
    }

    @Test
    fun `nut moi theo trang thai phu huynh`() {
        assertEquals(InviteAction.Create("g1"), inviteActionFor(sampleGuardian("g1", "not_invited")))
        assertEquals(InviteAction.Resend("inv9"), inviteActionFor(sampleGuardian("g2", "invited", "inv9")))
        assertEquals(InviteAction.Resend("inv9"), inviteActionFor(sampleGuardian("g3", "expired", "inv9")))
        assertNull(inviteActionFor(sampleGuardian("g4", "activated")))
        assertNull(inviteActionFor(sampleGuardian("g5", "invited")))
    }

    @Test
    fun `don vi hoc phi theo cach thu`() {
        assertEquals(R.string.student_fee_unit_monthly, feeUnitRes(FeeTypes.MONTHLY))
        assertEquals(R.string.student_fee_unit_course, feeUnitRes(FeeTypes.COURSE))
        assertEquals(R.string.student_fee_unit_per_session, feeUnitRes(FeeTypes.PER_SESSION))
        assertEquals(R.string.student_fee_unit_per_session, feeUnitRes("lạ"))
    }

    @Test
    fun `ngay dd mm yyyy nhan ca ngay hoc lan thoi diem`() {
        assertEquals("01/12/2026", formatDay("2026-12-01"))
        assertEquals("01/12/2026", formatDay("2026-12-01T09:00:00+07:00"))
        assertEquals("không phải ngày", formatDay("không phải ngày"))
    }

    @Test
    fun `thoi diem UTC doi sang gio Viet Nam truoc khi lay ngay`() {
        val vn = java.time.ZoneId.of("Asia/Ho_Chi_Minh")
        assertEquals("20/12/2026", formatDay("2026-12-19T18:30:00.000Z", vn))
        assertEquals("19/12/2026", formatDay("2026-12-19", vn))
    }

    @Test
    fun `chi khoa moi khi moi lop dang hoc cua em deu chi xem`() {
        val one = sampleProfile(enrollments = listOf(enrollment("e1", "Toán 9A")))
        val two = sampleProfile(enrollments = listOf(enrollment("e1", "Toán 9A"), enrollment("e2", "Lý 9")))
        val withPast = sampleProfile(enrollments = listOf(enrollment("e1", "Toán 9A"), enrollment("e0", "Cũ", leftOn = "2026-11-01")))
        assertTrue(allClassesReadOnly(one, setOf("c-e1")))
        assertTrue(allClassesReadOnly(two, setOf("c-e1", "c-e2")))
        assertFalse(allClassesReadOnly(two, setOf("c-e1")))
        assertTrue(allClassesReadOnly(withPast, setOf("c-e1")))
        assertFalse(allClassesReadOnly(sampleProfile(), setOf("c-e1")))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentProfileViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun api() = FakeClassesApi().apply {
        profile = sampleProfile(
            guardians = listOf(sampleGuardian("g1", "not_invited"), sampleGuardian("g2", "expired", "inv2")),
            enrollments = listOf(enrollment("e1", "Toán 9A", classFee = 200000, feeType = FeeTypes.PER_SESSION)),
        )
    }

    @Test
    fun `tai ho so khi mo man`() = runTest {
        val api = api()
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Lê Chi", s.profile!!.fullName)
        assertEquals(listOf("s1"), api.profileIds)
        assertTrue(api.calls.contains("profile:s1"))
        assertEquals(false, s.loading)
        assertEquals(false, s.failed)
    }

    @Test
    fun `moi tao link roi mo chia se va tai lai`() = runTest {
        val api = api()
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertEquals(CreateInviteRequest("g1"), api.bodies.last())
        assertEquals(ShareInvite("Lê Chi", "https://dayhoc.app/i#t=abc", "7K3QZ9XM"), vm.state.value.share)
        assertEquals(R.string.class_detail_invite_created, vm.state.value.snack!!.res)
        assertNull(vm.state.value.invitingGuardianId)
        assertEquals(2, api.calls.count { it == "profile:s1" })
    }

    @Test
    fun `gui lai link het han dung loi moi cu`() = runTest {
        val api = api()
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.profile!!.guardians[1])
        advanceUntilIdle()
        assertTrue("resend:inv2" in api.calls)
        assertTrue(api.bodies.none { it is CreateInviteRequest })
    }

    @Test
    fun `phu huynh da kich hoat thi khong lam gi`() = runTest {
        val api = api()
        api.profile = sampleProfile(guardians = listOf(sampleGuardian("g9", "activated")))
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertTrue(api.calls.none { it.startsWith("invite:") || it.startsWith("resend:") })
        assertNull(vm.state.value.share)
    }

    @Test
    fun `phu huynh vua kich hoat o may khac thi tai lai`() = runTest {
        val api = api()
        api.fail = { if (it == "invite:s1") ApiError.Http(ApiError.CONFLICT_STALE, 409) else null }
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertEquals(R.string.class_detail_invite_stale, vm.state.value.snack!!.res)
        assertNull(vm.state.value.share)
        assertEquals(2, api.calls.count { it == "profile:s1" })

        api.fail = { if (it == "invite:s1") api.conflict("family_access_ended") else null }
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertEquals(Snack(R.string.invite_family_ended, args = listOf(vm.state.value.profile!!.fullName)), vm.state.value.snack)
    }

    @Test
    fun `loi mang khi moi thi bao chung, khong chia se`() = runTest {
        val api = api()
        api.fail = { if (it == "invite:s1") ApiError.Network else null }
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertEquals(R.string.error_network, vm.state.value.snack!!.res)
        assertNull(vm.state.value.share)
        assertEquals(1, api.calls.count { it == "profile:s1" })
    }

    @Test
    fun `moi lai sau loi mang dung lai khoa`() = runTest {
        val api = api()
        api.fail = { if (it == "invite:s1") ApiError.Network else null }
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        api.fail = { null }
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertEquals(2, api.inviteKeys.size)
        assertEquals(1, api.inviteKeys.distinct().size)
    }

    @Test
    fun `loi lan dau thi hien trang thai loi, lam moi sau khi co du lieu thi giu du lieu`() = runTest {
        val api = FakeClassesApi()
        api.fail = { if (it == "profile:s1") ApiError.Network else null }
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.profile)

        api.profile = sampleProfile()
        api.fail = { null }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(false, vm.state.value.failed)
        assertEquals("Lê Chi", vm.state.value.profile!!.fullName)

        api.fail = { if (it == "profile:s1") ApiError.Network else null }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(R.string.today_refresh_failed, vm.state.value.snack!!.res)
        assertEquals("Lê Chi", vm.state.value.profile!!.fullName)
    }

    @Test
    fun `moi lop deu chi xem thi khoa moi va khong goi api, con lop mo hoac loi tai lop thi de nhu cu`() = runTest {
        fun cls(id: String, ro: Boolean) = ClassDto(id, "Lớp $id", "Toán", 9, "offline", readOnly = ro)
        val api = api().apply {
            profile = sampleProfile(
                guardians = listOf(sampleGuardian("g1", "not_invited")),
                enrollments = listOf(enrollment("e1", "Toán 9A"), enrollment("e2", "Lý 9")),
            )
            page = { ClassPageDto(listOf(cls("c-e1", true), cls("c-e2", true)), 2) }
        }
        val vm = StudentProfileViewModel(api, "s1") { NOW }
        advanceUntilIdle()
        assertTrue(vm.state.value.inviteLocked)
        vm.invite(vm.state.value.profile!!.guardians[0])
        advanceUntilIdle()
        assertTrue(api.calls.none { it.startsWith("invite:") })

        api.page = { ClassPageDto(listOf(cls("c-e1", true), cls("c-e2", false)), 2) }
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.inviteLocked)

        api.page = { ClassPageDto(listOf(cls("c-e1", true), cls("c-e2", true)), 2) }
        api.fail = { if (it == "list:active") ApiError.Network else null }
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.inviteLocked)
    }
}
