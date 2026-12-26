package vn.dayhoc.app.teacher.classes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.FeeTypes

private fun percent(p: Int, name: String = "Anh em cùng học") = FeeDiscountDto(PERCENT, name, percent = p)
private fun money(a: Long, name: String = "Học bổng") = FeeDiscountDto("amount", name, amount = a)

private fun enrolled(
    type: String = FeeTypes.PER_SESSION,
    fee: Long? = 200_000,
    rules: FeeRulesDto? = FeeRulesDto(),
    override: FeeOverrideDto? = null,
) = StudentProfileEnrollmentDto(
    "e1", "c1", "Toán 9A", "Toán", "offline", "active", "2026-09-07",
    feeType = type, classFeeAmount = fee, feeOverrideAmount = override?.feeAmount, classFeeRules = rules, feeOverride = override,
)

private fun after(e: StudentProfileEnrollmentDto, vararg d: FeeDiscountDto, amount: Long? = null) = feeAfter(e, FeeOverrideDto(amount, discounts = d.toList()))

class FeeOverrideRulesTest {
    private val str: Str = { id, args ->
        val vi = mapOf(
            R.string.student_fee_none to "Chưa đặt học phí.",
            R.string.student_fee_unit_per_session to "buổi",
            R.string.student_fee_unit_monthly to "tháng",
            R.string.student_fee_unit_course to "khóa",
            R.string.fee_override_unit_installment to "đợt",
            R.string.fee_override_own_price to "Giá riêng %s",
            R.string.fee_override_off_percent to "giảm %d%%",
            R.string.fee_override_off_amount to "giảm %s/%s",
            R.string.fee_override_off_count to "%d giảm trừ",
            R.string.fee_override_excused_on to "vắng có phép có thu",
            R.string.fee_override_unexcused_on to "vắng không phép có thu",
            R.string.fee_override_excused_off to "vắng có phép không thu",
            R.string.fee_override_unexcused_off to "vắng không phép không thu",
            R.string.fee_override_after_off to " sau giảm",
            R.string.fee_override_as_class to ", như lớp",
            R.string.fee_override_monthly_off to "Mỗi tháng trừ thêm %s",
        )
        vi.getValue(id).format(*args.toTypedArray())
    }

    @Test
    fun `D2-49 dong lop o T07 hien gia rieng, giam tru, quy tac vang khac lop`() {
        assertEquals("200.000 đ/buổi", feeText(enrolled(), str))
        val own = enrolled(override = FeeOverrideDto(150_000, chargeExcused = false, chargeUnexcused = true, discounts = listOf(percent(20))))
        assertEquals("Giá riêng 150.000 đ/buổi · giảm 20% · vắng có phép không thu", feeText(own, str))
        assertEquals("150.000 đ/buổi · giảm 20%", feeText(own, str, short = true))
        assertEquals("800.000 đ/tháng · giảm 200.000 đ/tháng", feeText(enrolled(FeeTypes.MONTHLY, 800_000, override = FeeOverrideDto(discounts = listOf(money(200_000)))), str))
        assertEquals("3.000.000 đ/khóa · giảm 200.000 đ/đợt", feeText(enrolled(FeeTypes.COURSE, 3_000_000, override = FeeOverrideDto(discounts = listOf(money(200_000)))), str))
        assertEquals("200.000 đ/buổi · 2 giảm trừ", feeText(enrolled(override = FeeOverrideDto(discounts = listOf(money(1), percent(2)))), str))
        // Quy tắc vắng chỉ có nghĩa ở lớp theo buổi.
        assertEquals("800.000 đ/tháng", feeText(enrolled(FeeTypes.MONTHLY, 800_000, override = FeeOverrideDto(chargeExcused = false)), str))
        assertEquals("Chưa đặt học phí.", feeText(enrolled(fee = null, rules = null), str))
    }

    @Test
    fun `server cu hoac lop chua co hoc phi thi khong sua duoc`() {
        assertTrue(canEditFee(enrolled()))
        assertFalse(canEditFee(enrolled(rules = null)))
        assertFalse(canEditFee(enrolled(fee = null)))
        assertFalse(canEditFee(enrolled().copy(leftOn = "2026-12-01")))
    }

    @Test
    fun `D2-38 body giu truong form khong co, bo truong nhu lop`() {
        val base = FeeOverrideDto(3_000_000, deductCancelled = true, installments = 3, discounts = listOf(percent(10), money(50_000)))
        val body = feeOverrideBody(overrideAfter(base, FeeEdit("2500000", discounts = base.discounts)))
        assertEquals(
            Json.parseToJsonElement(
                """{"feeAmount":2500000,"deductCancelled":true,"installments":3,"discounts":[
                {"kind":"percent","description":"Anh em cùng học","percent":10},{"kind":"amount","description":"Học bổng","amount":50000}]}""",
            ),
            body,
        )
        // "Dùng giá của lớp": số đợt vẫn còn.
        assertEquals(Json.parseToJsonElement("""{"deductCancelled":true,"installments":3,"discounts":[],"dryRun":true}"""), feeOverrideBody(overrideAfter(base, FeeEdit()), dryRun = true))
    }

    @Test
    fun `sau giam tinh nhu server`() {
        val s = enrolled()
        assertEquals(120_000, after(s, percent(20), amount = 150_000).amount)
        assertEquals(105_000, after(s, percent(20), percent(10), amount = 150_000).amount)
        // Theo buổi: không làm tròn 1.000 đ; giảm số tiền để riêng theo tháng.
        val odd = after(s, percent(15), money(200_000), amount = 150_000)
        assertEquals(FeeAfter(150_000, 127_500, 200_000, free = false), odd)
        assertTrue(odd.odd)
        // Theo tháng: từng dòng % làm tròn tới 1.000 đ, 500 đ lên.
        val m = enrolled(FeeTypes.MONTHLY, 810_000)
        assertEquals(688_000, after(m, percent(15)).amount)
        assertEquals(FeeAfter(810_000, 0, 0, free = true), after(m, money(900_000)))
        // Trọn khóa: mỗi đợt làm tròn; một đợt thì giữ nguyên giá.
        val c = enrolled(FeeTypes.COURSE, 5_000_000, FeeRulesDto(installments = 3))
        assertEquals(1_667_000, after(c).amount)
        assertEquals(5_000_500, feeAfter(enrolled(FeeTypes.COURSE, 5_000_500), FeeOverrideDto()).amount)
        assertEquals(2_500_000, feeAfter(c, FeeOverrideDto(installments = 2)).amount)
    }

    @Test
    fun `giam 100 phan tram thi khong thu`() {
        assertTrue(after(enrolled(), percent(100)).free)
        assertTrue(after(enrolled(), percent(60), percent(60)).free)
        assertFalse(after(enrolled(), money(9_000_000)).free)
        val c = enrolled(FeeTypes.COURSE, 5_000_000, FeeRulesDto(installments = 3))
        assertTrue(after(c, percent(100)).free)
        assertFalse(after(c, money(1_667_000)).free)
    }

    @Test
    fun `dong thay doi o sheet xac nhan`() {
        val e = enrolled()
        val off = FeeOverrideDto(150_000, chargeExcused = false, discounts = listOf(percent(20)))
        assertEquals(listOf("200.000 đ/buổi → 120.000 đ/buổi sau giảm", "vắng có phép không thu"), feeChangeText(e, off, str))
        assertEquals(
            listOf("120.000 đ/buổi → 200.000 đ/buổi, như lớp", "vắng có phép không thu → vắng có phép có thu, như lớp"),
            feeChangeText(enrolled(override = off), FeeOverrideDto(), str),
        )
        assertEquals(listOf("200.000 đ/buổi → 150.000 đ/buổi"), feeChangeText(e, FeeOverrideDto(150_000), str))
        // Chỉ giảm số tiền: giá mỗi buổi không đổi.
        assertEquals(listOf("200.000 đ/buổi", "Mỗi tháng trừ thêm 200.000 đ"), feeChangeText(e, FeeOverrideDto(discounts = listOf(money(200_000))), str))
    }

    @Test
    fun `sheet xac nhan neu ca thu vua bo hoac doi`() {
        val e = enrolled(override = FeeOverrideDto(150_000, chargeUnexcused = false, discounts = listOf(money(200_000))))
        assertEquals(
            listOf("150.000 đ/buổi", "Mỗi tháng trừ thêm 200.000 đ → 0 đ", "vắng không phép không thu → vắng không phép có thu, như lớp"),
            feeChangeText(e, FeeOverrideDto(150_000), str),
        )
        assertEquals(
            listOf("150.000 đ/buổi", "Mỗi tháng trừ thêm 200.000 đ → 50.000 đ", "vắng không phép không thu"),
            feeChangeText(e, FeeOverrideDto(150_000, chargeUnexcused = false, discounts = listOf(money(50_000))), str),
        )
        // Lớp theo tháng: quy tắc vắng không có nghĩa nên không nêu.
        val m = enrolled(FeeTypes.MONTHLY, 800_000, override = FeeOverrideDto(chargeExcused = false))
        assertEquals(listOf("800.000 đ/tháng → 700.000 đ/tháng"), feeChangeText(m, FeeOverrideDto(700_000), str))
    }

    @Test
    fun `thang tinh theo muc moi noi tiep cac thang da neu`() {
        assertEquals("2027-01", nextPeriod(FeeOverrideResultDto(listOf("2026-11", "2026-12"), "2026-11")))
        assertEquals("2027-01", nextPeriod(FeeOverrideResultDto(emptyList(), "2026-12")))
        assertNull(nextPeriod(FeeOverrideResultDto()))
    }

    @Test
    fun `o giam tru`() {
        assertNull(discountOf(DiscountDraft("", value = "10")))
        assertNull(discountOf(DiscountDraft("A", value = "0")))
        assertNull(discountOf(DiscountDraft("A", value = "101")))
        assertNull(discountOf(DiscountDraft("A", percent = false)))
        assertEquals(percent(100, "A"), discountOf(DiscountDraft(" A ", value = "100")))
        assertEquals(money(200_000, "A"), discountOf(DiscountDraft("A", percent = false, value = "200000")))
    }

    @Test
    fun `phan hoi co giam tru loai la van doc duoc`() {
        val json = Json { ignoreUnknownKeys = true }
        val o = json.decodeFromString<FeeOverrideDto>("""{"feeAmount":null,"discounts":[{"kind":"voucher","description":"Lạ","code":"x"}]}""")
        assertEquals(200_000, feeAfter(enrolled(), o).amount)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FeeOverrideViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeClassesApi().apply {
        detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "offline", startDate = "2026-09-01")
        put(enrolled())
    }

    private fun FakeClassesApi.put(e: StudentProfileEnrollmentDto) {
        profile = StudentProfileDto("s1", "Trần Bình", status = "active", enrollments = listOf(e), receivables = StudentReceivableHistoryDto("s1", "Trần Bình", 0, 0, 0))
    }

    private val FeeOverrideViewModel.s get() = state.value
    private val writes get() = api.calls.filter { it.startsWith("override") }

    private fun TestScope.vm() = FeeOverrideViewModel(api, "s1", "e1").also { advanceUntilIdle() }

    private fun TestScope.previewed(): FeeOverrideViewModel = vm().also {
        it.setAmount("150.000")
        it.preview()
        advanceUntilIdle()
        assertNotNull(it.s.preview)
    }

    @Test
    fun `D2-04 xem truoc khong ghi, luu dung noi dung da xem, bam hai lan chi mot`() = runTest {
        val vm = vm()
        assertFalse(vm.s.canPreview)
        vm.setAmount("150.000")
        vm.preview()
        vm.preview()
        vm.setAmount("1")
        advanceUntilIdle()
        assertEquals(listOf("override:dry"), writes)
        assertEquals(listOf<String?>(null), api.feeKeys)
        assertNull(api.profile!!.enrollments[0].feeOverride)
        assertEquals(listOf("2026-12"), vm.s.preview!!.result.refreshedPeriods)

        vm.save()
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("override:dry", "override"), writes)
        assertNotNull(api.feeKeys[1])
        assertEquals(150_000L, api.profile!!.enrollments[0].feeOverride!!.feeAmount)
        assertEquals(R.string.fee_override_done, (vm.s.result as EditResult.Done).snack.res)
    }

    @Test
    fun `D2-38 so dot lay tu ban moi nhat con nguyen`() = runTest {
        api.put(enrolled(FeeTypes.COURSE, 6_000_000, FeeRulesDto(installments = 1), FeeOverrideDto(installments = 3)))
        val vm = vm()
        assertFalse(vm.s.dirty)
        vm.setAmount("4500000")
        vm.preview()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertEquals(FeeOverrideDto(4_500_000, installments = 3), api.profile!!.enrollments[0].feeOverride)
    }

    @Test
    fun `D2-54 thang o sheet lay nguyen tu server`() = runTest {
        api.put(enrolled(override = FeeOverrideDto(discounts = listOf(percent(100)))))
        api.feeResult = { FeeOverrideResultDto(emptyList(), "2026-12") }
        val vm = vm()
        vm.removeDiscount(0)
        vm.preview()
        advanceUntilIdle()
        assertEquals(FeeOverrideResultDto(emptyList(), "2026-12"), vm.s.preview!!.result)
        assertEquals(JsonArray(emptyList()), api.feeBodies[0]["discounts"])
    }

    @Test
    fun `xem truoc loi thi khong cho luu`() = runTest {
        val vm = vm()
        vm.setAmount("150000")
        api.fail = { if (it == "override:dry") ApiError.Timeout else null }
        vm.preview()
        advanceUntilIdle()
        assertEquals(FeeProblem.PreviewFailed, vm.s.problem)
        assertNull(vm.s.preview)
        assertFalse(vm.s.unsure)
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("override:dry"), writes)

        api.fail = { if (it == "override:dry") ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("feeAmount" to JsonArray(listOf(JsonPrimitive("Vượt trần")))))) else null }
        vm.preview()
        advanceUntilIdle()
        assertEquals(FeeProblem.Rejected("Vượt trần"), vm.s.problem)

        // Server không trả tháng áp dụng: không có gì để xác nhận.
        api.fail = { null }
        api.feeResult = { FeeOverrideResultDto() }
        vm.preview()
        advanceUntilIdle()
        assertEquals(FeeProblem.PreviewFailed, vm.s.problem)
        assertNull(vm.s.preview)
    }

    @Test
    fun `mat phan hoi gui lai cung khoa, sua noi dung thi khoa moi va khong bao nham may khac`() = runTest {
        val vm = previewed()
        api.failAfter = { if (it == "override") ApiError.Timeout else null }
        vm.save()
        advanceUntilIdle()
        assertEquals(FeeProblem.Unsure, vm.s.problem)
        assertTrue(vm.s.unsure)
        assertNotNull(vm.s.preview)
        vm.save()
        advanceUntilIdle()
        assertEquals(api.feeKeys[1], api.feeKeys[2])

        // Server đã có 150.000 của lần mất phản hồi.
        api.failAfter = { null }
        vm.dismissPreview()
        vm.setAmount("160000")
        vm.preview()
        advanceUntilIdle()
        assertNotNull(vm.s.preview)
        vm.save()
        advanceUntilIdle()
        assertNotEquals(api.feeKeys[2], api.feeKeys.last())
        assertEquals(160_000L, api.profile!!.enrollments[0].feeOverride!!.feeAmount)
    }

    @Test
    fun `mat phan hoi roi may khac doi, tai lai va nhap lai so cu thi la lenh moi`() = runTest {
        val vm = previewed()
        api.failAfter = { if (it == "override") ApiError.Timeout else null }
        vm.save()
        advanceUntilIdle()
        val lostKey = api.feeKeys.last()
        api.failAfter = { null }
        api.put(enrolled(override = FeeOverrideDto(180_000)))
        vm.dismissPreview()
        vm.preview()
        advanceUntilIdle()
        assertEquals(FeeProblem.Conflict, vm.s.problem)
        vm.load()
        advanceUntilIdle()
        vm.setAmount("150000")
        vm.preview()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        // Cùng khóa thì server chỉ phát lại kết quả cũ, mức 180.000 còn nguyên mà app báo đã lưu.
        assertNotEquals(lostKey, api.feeKeys.last())
    }

    @Test
    fun `mat phan hoi roi may khac tra ve muc cu, xem lai thi la lenh moi`() = runTest {
        val vm = previewed()
        api.failAfter = { if (it == "override") ApiError.Timeout else null }
        vm.save()
        advanceUntilIdle()
        val lostKey = api.feeKeys.last()
        api.failAfter = { null }
        api.put(enrolled())
        vm.dismissPreview()
        vm.preview()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertNotEquals(lostKey, api.feeKeys.last())
    }

    @Test
    fun `cung thang ap dung ma ky duoc tinh lai khac ban xem truoc thi van bao`() = runTest {
        api.feeResult = { dry -> FeeOverrideResultDto(if (dry) listOf("2026-11", "2026-12") else listOf("2026-11"), "2026-11") }
        val vm = previewed()
        vm.save()
        advanceUntilIdle()
        assertEquals(R.string.fee_override_done_changed, (vm.s.result as EditResult.Done).snack.res)
    }

    @Test
    fun `chua ro roi tra ve nhu cu van luu duoc`() = runTest {
        val vm = previewed()
        api.failAfter = { if (it == "override") ApiError.Timeout else null }
        vm.save()
        advanceUntilIdle()
        api.failAfter = { null }
        vm.dismissPreview()
        vm.useClassFee()
        assertFalse(vm.s.dirty)
        assertTrue(vm.s.canPreview)
        vm.preview()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertNull(api.profile!!.enrollments[0].feeOverride)
    }

    @Test
    fun `thang vua chot o may khac thi bao thang that`() = runTest {
        api.feeResult = { dry -> if (dry) FeeOverrideResultDto(listOf("2026-12"), "2026-12") else FeeOverrideResultDto(emptyList(), "2027-01") }
        val vm = previewed()
        vm.save()
        advanceUntilIdle()
        val snack = (vm.s.result as EditResult.Done).snack
        assertEquals(R.string.fee_override_done_changed, snack.res)
        assertEquals(listOf("Trần Bình", "01/2027"), snack.args)
    }

    @Test
    fun `may khac vua doi thi phai tai lai`() = runTest {
        val vm = vm()
        vm.setAmount("150000")
        api.put(enrolled(override = FeeOverrideDto(discounts = listOf(percent(10)))))
        vm.preview()
        advanceUntilIdle()
        assertEquals(FeeProblem.Conflict, vm.s.problem)
        assertEquals(emptyList<String>(), writes)
        vm.setAmount("140000")
        assertFalse(vm.s.canPreview)
        vm.load()
        advanceUntilIdle()
        assertNull(vm.s.problem)
        assertEquals(FeeEdit(discounts = listOf(percent(10))), vm.s.edit)
    }

    @Test
    fun `lop chi doc thi khoa, 402 luc luu cung vay`() = runTest {
        val vm = previewed()
        api.fail = { if (it == "override") ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402) else null }
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.s.readOnly)
        assertNull(vm.s.preview)
        assertNull(vm.s.problem)

        api.fail = { null }
        api.detail = api.detail!!.copy(readOnly = true)
        val again = vm()
        again.setAmount("1")
        assertEquals(FeeEdit(), again.s.edit)
        assertFalse(again.s.canPreview)
    }

    @Test
    fun `loi luu chac chan, 429, 409 va 404`() = runTest {
        val vm = previewed()
        api.fail = { if (it == "override") ApiError.Http("X", 403) else null }
        vm.save()
        advanceUntilIdle()
        assertEquals(FeeProblem.SaveFailed, vm.s.problem)
        assertFalse(vm.s.unsure)
        assertNotNull(vm.s.preview)
        api.fail = { if (it == "override") ApiError.Http(ApiError.RATE_LIMITED, 429) else null }
        vm.save()
        advanceUntilIdle()
        assertEquals(FeeProblem.RateLimited, vm.s.problem)
        assertFalse(vm.s.unsure)
        api.fail = { if (it == "override") ApiError.Http(ApiError.CONFLICT_STALE, 409) else null }
        vm.save()
        advanceUntilIdle()
        assertEquals(FeeProblem.Conflict, vm.s.problem)
        assertNull(vm.s.preview)

        api.fail = { null }
        val left = previewed()
        api.fail = { if (it == "override") ApiError.Http("NOT_FOUND", 404) else null }
        left.save()
        advanceUntilIdle()
        assertEquals(EditResult.Unknown, left.s.result)
    }

    @Test
    fun `tai loi thi thu lai, em da roi lop thi dong man`() = runTest {
        api.fail = { ApiError.Network }
        val vm = vm()
        assertTrue(vm.s.failed)
        api.fail = { null }
        vm.load()
        advanceUntilIdle()
        assertEquals("Trần Bình", vm.s.studentName)
        assertFalse(vm.s.failed)

        api.put(enrolled().copy(leftOn = "2026-12-20"))
        vm.setAmount("5")
        vm.preview()
        advanceUntilIdle()
        assertEquals(EditResult.Unknown, vm.s.result)
    }

    @Test
    fun `form, nhap 0, gat ve giong lop, toi da nam giam tru`() = runTest {
        val vm = vm()
        vm.setAmount("0")
        vm.preview()
        advanceUntilIdle()
        assertTrue(vm.s.showErrors)
        assertEquals(emptyList<String>(), writes)
        vm.setAmount("")
        vm.setChargeExcused(false)
        assertEquals(false, vm.s.edit.chargeExcused)
        vm.setChargeExcused(true)
        assertFalse(vm.s.dirty)

        vm.openDiscount()
        vm.addDiscount()
        assertTrue(vm.s.adding!!.showErrors)
        repeat(6) {
            vm.openDiscount()
            vm.setDiscountName("G$it")
            vm.setDiscountValue("10")
            vm.addDiscount()
        }
        assertEquals(5, vm.s.edit.discounts.size)
        assertNull(vm.s.adding)
        vm.useClassFee()
        assertFalse(vm.s.dirty)
    }
}
