package vn.dayhoc.app.teacher.classes

import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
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

private fun guardian(id: String, status: String, invite: String? = null, expires: String = "2026-12-15T09:00:00+07:00") =
    RosterGuardianDto(id, "PH $id", status, invite?.let { LatestInviteDto(it, expires) })

private fun item(id: String, name: String, status: String, guardians: List<RosterGuardianDto>, paused: Boolean = false, fee: Boolean = false) =
    RosterItemDto(id, name, if (paused) "paused" else "active", status, guardians, if (fee) JsonObject(emptyMap()) else null)

// Cùng ca với ClassDetailTests bên iOS.
class ClassDetailRulesTest {
    @Test
    fun `nut moi theo trang thai phu huynh`() {
        assertEquals(InviteAction.Create("g1"), toStudentRow(item("s1", "Lê Chi", "not_invited", listOf(guardian("g1", "not_invited"))), NOW).action)
        assertEquals(InviteAction.NoGuardian, toStudentRow(item("s2", "An", "not_invited", emptyList()), NOW).action)
        // Hết hạn: gửi lại bằng lời mời cũ, ưu tiên hơn phụ huynh chưa mời.
        val expired = item("s3", "Nam", "expired", listOf(guardian("g2", "not_invited"), guardian("g3", "expired", "inv3")))
        assertEquals(InviteAction.Resend("inv3"), toStudentRow(expired, NOW).action)
        assertNull(toStudentRow(item("s4", "Bình", "invited", listOf(guardian("g4", "invited", "inv4"))), NOW).action)
        assertNull(toStudentRow(item("s5", "Dũng", "activated", listOf(guardian("g5", "activated"))), NOW).action)
    }

    @Test
    fun `so ngay tu luc moi tinh tu han 7 ngay`() {
        // Hạn 15/12 09:00 (+07) → tạo 08/12 09:00; tới 10/12 09:00 (+07) là 2 ngày.
        assertEquals(2L, toStudentRow(item("s", "B", "invited", listOf(guardian("g", "invited", "i"))), NOW).invitedDaysAgo)
        val fresh = guardian("g", "invited", "i", expires = "2026-12-17T08:00:00+07:00")
        assertEquals(0L, toStudentRow(item("s", "B", "invited", listOf(fresh)), NOW).invitedDaysAgo)
        assertNull(toStudentRow(item("s", "B", "activated", listOf(guardian("g", "activated"))), NOW).invitedDaysAgo)
    }

    @Test
    fun `tim bo dau va loc PH chua kich hoat`() {
        val rows = listOf(
            toStudentRow(item("1", "Nguyễn An", "activated", emptyList()), NOW),
            toStudentRow(item("2", "Trần Bình", "invited", emptyList()), NOW),
            toStudentRow(item("3", "Đỗ Hà", "not_invited", emptyList()), NOW),
        )
        assertEquals(listOf("1"), filterRows(rows, "nguyen", false).map { it.id })
        assertEquals(listOf("3"), filterRows(rows, " do ha ", false).map { it.id })
        assertEquals(listOf("2", "3"), filterRows(rows, "", true).map { it.id })
        assertTrue(filterRows(rows, "xyz", false).isEmpty())
        assertTrue(toStudentRow(item("4", "X", "activated", emptyList(), paused = true, fee = true), NOW).let { it.paused && it.customFee })
    }

    /** Bản giả của `Resources.getString` với các chuỗi tiếng Việt của strings.xml. */
    private val str: Str = { id, args ->
        val vi = mapOf(
            R.string.classes_info to "%s · Khối %d · %s",
            R.string.classes_mode_offline to "Tại chỗ",
            R.string.classes_mode_online to "Online",
            R.string.class_settings_capacity_max to "tối đa %d HS",
            R.string.class_detail_fee_none to "Chưa đặt học phí",
            R.string.class_detail_fee_per_session to "%s/buổi",
            R.string.class_detail_fee_monthly to "%s/tháng",
            R.string.class_detail_fee_course to "%s/khóa · %d đợt",
            R.string.class_detail_rule_all to "tính tiền cả buổi vắng",
            R.string.class_detail_rule_excused to "tính tiền cả buổi vắng có phép",
            R.string.class_detail_rule_unexcused to "tính tiền buổi vắng không phép",
            R.string.class_detail_rule_none to "không tính tiền buổi vắng",
            R.string.fee_type_per_session to "Theo buổi",
            R.string.fee_type_monthly to "Theo tháng",
            R.string.fee_type_course to "Trọn khóa",
            R.string.class_settings_notify_summary to "%d/%d loại đang bật · đã tắt: %s",
            R.string.class_settings_notify_all_on to "Đang bật cả %d loại",
            R.string.class_settings_notify_all_off to "Đã tắt cả %d loại",
            R.string.notice_absence to "Vắng học",
            R.string.notice_grade to "Điểm mới",
            R.string.notice_invoice to "Hóa đơn mới",
            R.string.notice_dunning to "Nhắc nợ",
            R.string.notice_schedule to "Đổi lịch",
        )
        vi.getValue(id).format(*args.toTypedArray())
    }

    @Test
    fun `dong phu Thong tin lop va Hoc phi o tab Cai dat`() {
        val base = ClassDetailDto("c", "Toán 9A", "Toán", 9, "offline", capacity = 20, startDate = "2026-12-01")
        assertEquals("Toán · Khối 9 · Tại chỗ · tối đa 20 HS", infoLine(base, withCapacity = true, str))
        assertEquals("Toán · Khối 9 · Tại chỗ", infoLine(base, withCapacity = false, str))
        assertEquals("Toán · Khối 9 · Online", infoLine(base.copy(mode = "online", capacity = null), withCapacity = true, str))

        assertEquals("Chưa đặt học phí", feeLine(base, withType = true, str))
        val per = base.copy(feeType = FeeTypes.PER_SESSION, feeAmount = 200000, feeRules = FeeRulesDto(chargeUnexcused = false))
        assertEquals("Theo buổi · 200.000 đ/buổi · tính tiền cả buổi vắng có phép", feeLine(per, withType = true, str))
        assertEquals("200.000 đ/buổi · tính tiền cả buổi vắng có phép", feeLine(per, withType = false, str))
        assertEquals("Theo tháng · 1.500.000 đ/tháng", feeLine(base.copy(feeType = FeeTypes.MONTHLY, feeAmount = 1500000), withType = true, str))
        assertEquals(
            "Trọn khóa · 4.800.000 đ/khóa · 3 đợt",
            feeLine(base.copy(feeType = FeeTypes.COURSE, feeAmount = 4800000, feeRules = FeeRulesDto(installments = 3)), withType = true, str),
        )
    }

    @Test
    fun `tom tat thong bao cho phu huynh theo thu tu Figma`() {
        val all = NotificationSettingsDto()
        assertEquals("Đang bật cả 5 loại", noticeSummary(all, str))
        assertEquals("4/5 loại đang bật · đã tắt: Nhắc nợ", noticeSummary(all.copy(dunning = false), str))
        // Liệt kê theo thứ tự hàng ở I18, không theo thứ tự tắt.
        assertEquals("3/5 loại đang bật · đã tắt: Điểm mới, Đổi lịch", noticeSummary(all.copy(schedule = false, grade = false), str))
        val none = NotificationSettingsDto(false, false, false, false, false)
        assertEquals("Đã tắt cả 5 loại", noticeSummary(none, str))
        // Loại "Bài tập" (`homework`) đã tắt trên máy chủ không lọt vào tóm tắt (L18).
        val hidden = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<NotificationSettingsDto>("""{"homework":false}""")
        assertEquals("Đang bật cả 5 loại", noticeSummary(hidden, str))
        assertEquals(
            listOf("absence", "grade", "invoice", "dunning", "schedule"),
            ParentNotice.entries.map { it.key },
        )
    }

    @Test
    fun `chi tat hoa don moi phai xac nhan`() {
        assertTrue(confirmsNotice(ParentNotice.Invoice, false))
        assertFalse(confirmsNotice(ParentNotice.Invoice, true))
        ParentNotice.entries.filter { it != ParentNotice.Invoice }.forEach {
            assertFalse(confirmsNotice(it, false))
            assertFalse(confirmsNotice(it, true))
        }
    }

    @Test
    fun `hoc phi tren the tom tat`() {
        val base = ClassDetailDto("c", "Toán 9A", "Toán", 9, "offline", startDate = "2026-12-01")
        assertNull(feeSummary(base))
        val per = feeSummary(base.copy(feeType = FeeTypes.PER_SESSION, feeAmount = 200000, feeRules = FeeRulesDto(chargeUnexcused = false)))!!
        assertTrue(per.excused && !per.unexcused)
        assertEquals(1, per.installments)
        assertEquals(3, feeSummary(base.copy(feeType = FeeTypes.COURSE, feeAmount = 4800000, feeRules = FeeRulesDto(installments = 3)))!!.installments)
    }

    @Test
    fun `sheet J06 hoc phi cu sang moi va ky ap dung`() {
        val change = FeeChangeDto(
            before = FeeSnapshotDto(FeeTypes.PER_SESSION, 200000, FeeRulesDto()),
            after = FeeSnapshotDto(FeeTypes.MONTHLY, 800000, FeeRulesDto()),
            appliesFromPeriod = "2027-01",
            overrideCount = 3,
        )
        assertEquals("Theo buổi → Theo tháng" to "200.000 đ/buổi · tính tiền cả buổi vắng → 800.000 đ/tháng", feeChangeLines(change, str))
        // Cùng kiểu: một tên; lớp chưa có học phí: "Chưa đặt học phí" ở vế cũ.
        val same = change.copy(before = FeeSnapshotDto(FeeTypes.MONTHLY, 700000))
        assertEquals("Theo tháng", feeChangeLines(same, str).first)
        assertEquals("Chưa đặt học phí → 800.000 đ/tháng", feeChangeLines(change.copy(before = FeeSnapshotDto()), str).second)
        // Kỳ dạng YYYY-MM hiện MM/YYYY, kể cả kỳ đã qua; kỳ trước qua năm.
        assertEquals("01/2027", periodLabel("2027-01"))
        assertEquals("12/2026", periodLabel("2027-01", monthsBack = 1))
        assertEquals("03/2025", periodLabel("2025-03"))
        assertEquals("abc", periodLabel("abc"))
    }

    @Test
    fun `lop chi doc khoa sua`() {
        val base = ClassDetailDto("c", "Toán 9A", "Toán", 9, "offline", startDate = "2026-12-01")
        assertTrue(editable(base))
        assertFalse(editable(base.copy(readOnly = true, readOnlyReason = "plan_limit")))
    }

    @Test
    fun `DTO doc duoc ca server cu va moi`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val base = """"id":"c1","name":"A","subject":"T","grade":9,"mode":"offline","startDate":"2026-12-01""""
        val old = json.decodeFromString<ClassDetailDto>("{$base}")
        assertNull(old.firstAttendedOn)
        assertFalse(old.readOnly)
        assertNull(old.feeChange)
        val new = json.decodeFromString<ClassDetailDto>(
            "{$base,\"firstAttendedOn\":\"2026-12-03\",\"readOnly\":true,\"readOnlyReason\":\"plan_limit\"," +
                "\"feeChange\":{\"before\":{\"feeType\":null,\"feeAmount\":null,\"feeRules\":null}," +
                "\"after\":{\"feeType\":\"monthly\",\"feeAmount\":800000,\"feeRules\":{\"deductCancelled\":true}}," +
                "\"appliesFromPeriod\":\"2027-01\",\"overrideCount\":2}}",
        )
        assertEquals("2026-12-03", new.firstAttendedOn)
        assertTrue(new.readOnly)
        assertEquals("plan_limit", new.readOnlyReason)
        assertEquals(FeeSnapshotDto("monthly", 800000, FeeRulesDto(deductCancelled = true)), new.feeChange!!.after)
        assertEquals(2, new.feeChange!!.overrideCount)

        assertNull(json.decodeFromString<ScheduleRulesResultDto>("""{"rules":[],"sessionsGenerated":3,"sessionsRemoved":0}""").impact)
        val impact = json.decodeFromString<ScheduleRulesResultDto>(
            """{"rules":[],"sessionsGenerated":0,"sessionsRemoved":0,"impact":{"sessionsChanged":6,"sessionsRemoved":0,"sessionsAdded":0,""" +
                """"sessionsKept":2,"firstAffectedOn":"2026-12-16","parentsToNotify":18}}""",
        ).impact!!
        assertEquals(ScheduleImpactDto(6, 0, 0, 2, "2026-12-16", 18), impact)
        assertTrue(impact.changesAnything)
        assertFalse(ScheduleImpactDto(sessionsKept = 4).changesAnything)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClassDetailViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun api() = FakeClassesApi().apply {
        detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "offline", startDate = "2026-12-01")
        roster = RosterDto(
            listOf(
                item("s1", "Lê Chi", "not_invited", listOf(guardian("g1", "not_invited"))),
                item("s2", "An", "not_invited", emptyList()),
                item("s3", "Nam", "expired", listOf(guardian("g3", "expired", "inv3"))),
                item("s4", "Dũng", "activated", listOf(guardian("g4", "activated"))),
            ),
        )
    }

    @Test
    fun `tai lop va roster, dem PH chua kich hoat`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Toán 9A", s.detail!!.name)
        assertEquals(4, s.rows.size)
        assertEquals(3, s.notActivatedCount)
        vm.setNotActivatedOnly(true)
        assertEquals(listOf("s1", "s2", "s3"), vm.state.value.visible.map { it.id })
    }

    @Test
    fun `moi tao link roi mo chia se va tai lai`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.rows[0])
        advanceUntilIdle()
        assertEquals(CreateInviteRequest("g1"), api.bodies.last())
        assertEquals(ShareInvite("Lê Chi", "https://dayhoc.app/i#t=abc", "7K3QZ9XM"), vm.state.value.share)
        assertEquals(R.string.class_detail_invite_created, vm.state.value.snack!!.res)
        assertEquals(2, api.calls.count { it == "roster" })
        assertTrue(vm.state.value.inviting.isEmpty())

        vm.invite(vm.state.value.rows[2])
        advanceUntilIdle()
        assertTrue("resend:inv3" in api.calls)
    }

    @Test
    fun `chua co phu huynh thi bao, phu huynh vua kich hoat thi tai lai`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        vm.invite(vm.state.value.rows[1])
        assertEquals(R.string.class_detail_no_guardian, vm.state.value.snack!!.res)
        assertFalse(api.calls.any { it.startsWith("invite:") })

        api.fail = { if (it == "invite:s1") ApiError.Http(ApiError.CONFLICT_STALE, 409) else null }
        vm.invite(vm.state.value.rows[0])
        advanceUntilIdle()
        assertEquals(R.string.class_detail_invite_stale, vm.state.value.snack!!.res)
        assertNull(vm.state.value.share)
        assertEquals(2, api.calls.count { it == "roster" })

        api.fail = { if (it == "invite:s1") api.conflict("family_access_ended") else null }
        vm.invite(vm.state.value.rows[0])
        advanceUntilIdle()
        assertEquals(Snack(R.string.invite_family_ended, args = listOf(vm.state.value.rows[0].name)), vm.state.value.snack)
    }

    @Test
    fun `tat thong bao chi gui khoa doi, loi thi tra cong tac ve`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        vm.setNotice(ParentNotice.Dunning, false)
        assertFalse(vm.state.value.detail!!.notificationSettings.dunning)
        advanceUntilIdle()
        assertEquals("""{"notificationSettings":{"dunning":false}}""", api.bodies.last().toString())

        api.fail = { if (it == "notify") ApiError.Network else null }
        vm.setNotice(ParentNotice.Absence, false)
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.detail!!.notificationSettings.absence)
        assertFalse(s.detail!!.notificationSettings.dunning)
        assertEquals(R.string.error_network, s.snack!!.res)
    }

    @Test
    fun `het Pro thi bao chi xem va tra cong tac ve`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        api.fail = { if (it == "notify") ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402) else null }
        vm.setNotice(ParentNotice.Grade, false)
        advanceUntilIdle()
        assertTrue(vm.state.value.detail!!.notificationSettings.grade)
        assertEquals(R.string.class_settings_read_only, vm.state.value.snack!!.res)
    }

    @Test
    fun `moi loi mang thi bam lai dung lai khoa`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        api.fail = { if (it == "invite:s1") ApiError.Network else null }
        vm.invite(vm.state.value.rows[0])
        advanceUntilIdle()
        api.fail = { null }
        vm.invite(vm.state.value.rows[0])
        advanceUntilIdle()

        assertEquals(2, api.inviteKeys.size)
        assertEquals(1, api.inviteKeys.distinct().size)
    }

    @Test
    fun `doi nhanh hai lan, lan dau loi thi van hien gia tri sau`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        var n = 0
        api.fail = { if (it == "reminder" && n++ == 0) ApiError.Network else null }
        vm.setReminder(30)
        vm.setReminder(15)
        advanceUntilIdle()

        assertEquals(15, vm.state.value.detail!!.reminderMinutes)
        assertEquals(listOf("""{"reminderMinutes":30}""", """{"reminderMinutes":15}"""), api.bodies.map { it.toString() })
        assertEquals(R.string.error_network, vm.state.value.snack!!.res)
    }

    @Test
    fun `tai lai trong luc PATCH dang chay khong de cai dat vua doi`() = runTest {
        val api = object : FakeClassesApi() {
            override suspend fun update(id: String, key: String?, body: JsonObject): ClassDetailDto {
                delay(1_000)
                return super.update(id, key, body)
            }
        }.apply {
            detail = api().detail
            roster = api().roster
        }
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        vm.setWeeklyDigest(false)
        vm.refresh() // server (fake) vẫn trả weeklyDigest = true
        advanceUntilIdle()

        assertFalse(vm.state.value.detail!!.weeklyDigest)
        assertEquals(2, api.calls.count { it == "get" })
    }

    @Test
    fun `luu tru tu tab Cai dat`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        vm.archive()
        advanceUntilIdle()
        assertTrue("archive" in api.calls)
        assertTrue(vm.state.value.archived)
    }

    @Test
    fun `nhac lich gui so phut hoac null, ban tin tuan loi thi tra ve`() = runTest {
        val api = api()
        val vm = ClassDetailViewModel(api, "c1") { NOW }
        advanceUntilIdle()
        assertEquals(60, vm.state.value.detail!!.reminderMinutes)
        vm.setReminder(30)
        advanceUntilIdle()
        assertEquals("""{"reminderMinutes":30}""", api.bodies.last().toString())
        vm.setReminder(null)
        advanceUntilIdle()
        assertEquals("""{"reminderMinutes":null}""", api.bodies.last().toString())
        assertNull(vm.state.value.detail!!.reminderMinutes)

        api.fail = { if (it == "digest") ApiError.Network else null }
        vm.setWeeklyDigest(false)
        advanceUntilIdle()
        assertTrue(vm.state.value.detail!!.weeklyDigest)
        assertEquals(R.string.error_network, vm.state.value.snack!!.res)
    }

    @Test
    fun `server cu thieu khoa nhac lich thi mac dinh 60, null nghia la tat`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val base = """"id":"c1","name":"A","subject":"T","grade":9,"mode":"offline","startDate":"2026-12-01""""
        assertEquals(60, json.decodeFromString<ClassDetailDto>("{$base}").reminderMinutes)
        assertNull(json.decodeFromString<ClassDetailDto>("{$base,\"reminderMinutes\":null}").reminderMinutes)
    }
}
