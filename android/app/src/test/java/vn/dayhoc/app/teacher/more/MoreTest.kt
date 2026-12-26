package vn.dayhoc.app.teacher.more

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.payout.PayoutAccountDto
import vn.dayhoc.app.teacher.payout.PayoutAccountListDto
import vn.dayhoc.app.teacher.payout.PayoutApi
import vn.dayhoc.app.teacher.settings.FakeSettingsApi

private val ZONE = ZoneId.of("Asia/Ho_Chi_Minh")

@OptIn(ExperimentalCoroutinesApi::class)
class MoreTest {
    private var calls = 0
    private var reply: suspend () -> PlanUsageDto = { PlanUsageDto(PlanDto()) }
    private val api = object : MoreApi {
        override suspend fun planUsage(): PlanUsageDto { calls++; return reply() }
    }

    private var payouts: suspend () -> List<PayoutAccountDto> = { emptyList() }
    private var banks: suspend () -> List<BankDto> = { listOf(BankDto("970436", "Vietcombank")) }
    private val payoutApi = object : PayoutApi {
        override suspend fun list() = PayoutAccountListDto(payouts())
    }

    private val settings = FakeSettingsApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `ten goi va han theo mui gio cua tenant`() {
        val end = "2026-12-31T17:30:00Z"
        assertEquals(PlanView(PlanKind.Trial, LocalDate.of(2027, 1, 1), 6), planView(PlanDto("pro", "trialing", end, 6), ZONE))
        assertEquals(PlanView(PlanKind.Pro, LocalDate.of(2027, 1, 1), 6), planView(PlanDto("pro", "active", end, 6), ZONE))
        assertEquals(PlanView(PlanKind.Free), planView(PlanDto("free", "free"), ZONE))
        assertEquals(PlanView(PlanKind.Free), planView(PlanDto("free", "expired", end, 0), ZONE))
    }

    @Test
    fun `gia tri la hoac thieu truong khong lam crash`() {
        assertEquals(PlanView(PlanKind.Pro), planView(PlanDto("pro", "paused", "hôm nào đó"), ZONE))
        assertEquals(PlanView(PlanKind.Free), planView(PlanDto("vip", "???"), ZONE))
        assertEquals(PlanDto(), Json.decodeFromString<PlanUsageDto>("""{"plan":{}}""").plan)
    }

    @Test
    fun `tai loi thi bao loi, thu lai duoc`() = runTest {
        reply = { throw ApiError.Network }
        val vm = MoreViewModel(api, ZONE, payoutApi, settings) { banks() }
        vm.refresh()
        assertEquals(MoreUiState(), vm.state.value)
        runCurrent()
        assertTrue(vm.state.value.failed)
        assertEquals(PayoutRow.Missing, vm.state.value.payout)
        reply = { PlanUsageDto(PlanDto()) }
        vm.refresh()
        assertTrue(!vm.state.value.failed)
        runCurrent()
        assertEquals(PlanKind.Free, vm.state.value.plan?.kind)
    }

    @Test
    fun `dang tai thi khong tai them, da co goi thi giu khi tai lai loi`() = runTest {
        val gate = CompletableDeferred<PlanUsageDto>()
        reply = { gate.await() }
        val vm = MoreViewModel(api, ZONE, payoutApi, settings) { banks() }
        vm.refresh()
        vm.refresh()
        runCurrent()
        assertEquals(1, calls)
        assertNull(vm.state.value.plan)
        gate.complete(PlanUsageDto(PlanDto("pro", "active")))
        runCurrent()
        reply = { throw ApiError.Http("X", 500) }
        vm.refresh()
        runCurrent()
        assertEquals(PlanView(PlanKind.Pro), vm.state.value.plan)
        assertTrue(!vm.state.value.failed)
    }

    @Test
    fun `dong tai khoan nhan tien, co, chua co, loi, chua tra duoc ten ngan hang`() = runTest {
        val vm = MoreViewModel(api, ZONE, payoutApi, settings) { banks() }
        assertEquals(PayoutRow.Loading, vm.state.value.payout)
        payouts = { listOf(PayoutAccountDto("a", "970436", "******6789", "LAN", true)) }
        vm.refresh()
        runCurrent()
        assertEquals(PayoutRow.Primary("Vietcombank", "970436", "6789"), vm.state.value.payout)
        banks = { throw ApiError.Network }
        vm.refresh()
        runCurrent()
        assertEquals(PayoutRow.Primary(null, "970436", "6789"), vm.state.value.payout)
        payouts = { throw ApiError.Network }
        vm.refresh()
        runCurrent()
        assertEquals(PayoutRow.Failed, vm.state.value.payout)
        payouts = { emptyList() }
        vm.refresh()
        runCurrent()
        assertEquals(PayoutRow.Missing, vm.state.value.payout)
    }

    @Test
    fun `vua doi tai khoan ve thi lan tai cu ve muon khong ghi de`() = runTest {
        val slow = CompletableDeferred<List<PayoutAccountDto>>()
        payouts = { slow.await() }
        val vm = MoreViewModel(api, ZONE, payoutApi, settings) { banks() }
        vm.refresh()
        runCurrent()
        payouts = { emptyList() }
        vm.refresh()
        runCurrent()
        slow.complete(listOf(PayoutAccountDto("a", "970436", "******6789", "LAN", true)))
        runCurrent()
        assertEquals(PayoutRow.Missing, vm.state.value.payout)
    }

    @Test
    fun `dong nhac no va gio yen lang, loi thi bo phu de`() = runTest {
        val vm = MoreViewModel(api, ZONE, payoutApi, settings) { banks() }
        vm.refresh()
        runCurrent()
        assertEquals(SettingRow.Loaded(settings.dunning), vm.state.value.dunning)
        assertEquals(SettingRow.Loaded(settings.quiet), vm.state.value.quiet)
        settings.quiet = settings.quiet.copy(start = "9h")
        vm.refresh()
        runCurrent()
        assertEquals(SettingRow.Failed, vm.state.value.quiet)
        settings.error = ApiError.Network
        vm.refresh()
        runCurrent()
        assertEquals(SettingRow.Failed, vm.state.value.dunning)
    }
}
