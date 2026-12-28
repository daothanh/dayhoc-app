package vn.dayhoc.app

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import vn.dayhoc.app.core.auth.AuthApi
import vn.dayhoc.app.core.auth.AuthRepository
import vn.dayhoc.app.core.auth.KeystoreTokenStore
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.billing.BankCatalog
import vn.dayhoc.app.core.billing.BanksApi
import vn.dayhoc.app.core.files.FileUploader
import vn.dayhoc.app.core.files.FilesApi
import vn.dayhoc.app.core.files.ImageLoader
import vn.dayhoc.app.core.files.OkHttpBlobPutter
import vn.dayhoc.app.core.files.SignedImages
import vn.dayhoc.app.core.localdb.LocalStore
import vn.dayhoc.app.core.network.AndroidConnectivityMonitor
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.ConnectivityMonitor
import vn.dayhoc.app.core.network.Network
import vn.dayhoc.app.core.push.PushApi
import vn.dayhoc.app.core.push.PushManager
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.SessionApi
import vn.dayhoc.app.parent.FamilyCache
import vn.dayhoc.app.parent.InviteFlow
import vn.dayhoc.app.parent.ParentApi
import vn.dayhoc.app.shell.AccountApi
import vn.dayhoc.app.shell.AccountDeletion
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.attendance.AttendanceApi
import vn.dayhoc.app.teacher.attendance.AttendanceNotice
import vn.dayhoc.app.teacher.attendance.AttendanceSyncEngine
import vn.dayhoc.app.teacher.attendance.AttendanceSyncWorker
import vn.dayhoc.app.teacher.attendance.FlushResult
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.FollowUpStore
import vn.dayhoc.app.teacher.attendance.OutboxPendingAttendance
import vn.dayhoc.app.teacher.attendance.SyncEvent
import vn.dayhoc.app.teacher.TeacherLanding
import vn.dayhoc.app.teacher.classes.ClassFormDone
import vn.dayhoc.app.teacher.classes.ClassesApi
import vn.dayhoc.app.teacher.grades.GradesApi
import vn.dayhoc.app.teacher.grades.gradesApi
import vn.dayhoc.app.teacher.plan.PlanApi
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.schedule.OfflineSchedule
import vn.dayhoc.app.teacher.payout.PayoutApi
import vn.dayhoc.app.teacher.payout.PayoutSender
import vn.dayhoc.app.teacher.payout.PayoutWriteApi
import vn.dayhoc.app.teacher.schedule.ScheduleApi
import vn.dayhoc.app.teacher.fees.ClaimDone
import vn.dayhoc.app.teacher.compliance.ComplianceApi
import vn.dayhoc.app.teacher.fees.FeesApi
import vn.dayhoc.app.teacher.fees.InvoiceDto
import vn.dayhoc.app.teacher.fees.ReceivablesApi
import vn.dayhoc.app.teacher.fees.TransferClaimApi
import vn.dayhoc.app.teacher.fees.ReportsApi
import vn.dayhoc.app.teacher.fees.receivablesApi
import vn.dayhoc.app.teacher.fees.transferClaimApi
import vn.dayhoc.app.core.notifications.NotificationsApi
import vn.dayhoc.app.teacher.settings.SettingsApi
import vn.dayhoc.app.teacher.today.OutboxSessions
import vn.dayhoc.app.teacher.today.outboxSessionsOf
import vn.dayhoc.app.teacher.today.TodayApi
import vn.dayhoc.app.teacher.onboarding.PendingFeeStore

private val Context.sessionDataStore by preferencesDataStore(name = "session")

/** Gắn chủ xong thì gửi ngay điểm danh còn lại của người đó trên máy (từ lần đăng nhập trước). */
internal suspend fun adoptThenSync(owner: OutboxOwner, adopt: suspend (OutboxOwner) -> Unit, requestSync: () -> Unit) {
    adopt(owner)
    requestSync()
}

/** DI thủ công: một instance cho cả app, tạo ở [DayHocApp]. */
class AppContainer(
    context: Context,
    // Test thay để không đụng dữ liệu của app trên máy.
    apiUrl: String = BuildConfig.API_URL,
    val tokenStore: TokenStore = KeystoreTokenStore(context),
    /** CSDL cục bộ mã hóa: outbox điểm danh, lần ghi thu chưa rõ kết quả, danh sách học sinh, bản lưu để mở khi mất mạng, mã thiết bị, chủ dữ liệu. */
    val localStore: LocalStore = LocalStore(context),
    private val sessionPrefs: DataStore<Preferences> = context.applicationContext.sessionDataStore,
) {

    /** Việc chạy nền không gắn với màn nào (báo vai trò đang mở lên server). */
    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e("DayHocApp", "Việc nền lỗi", e) },
    )

    /** Khóa chung cho refresh, đăng nhập, đăng xuất: không để kết quả refresh cũ ghi đè phiên mới. */
    private val sessionMutex = Mutex()

    private val network = Network(
        apiUrl = apiUrl,
        tokenStore = tokenStore,
        clientInfo = "teachhub-app/${BuildConfig.VERSION_NAME} (android)",
        httpLogging = BuildConfig.DEBUG && BuildConfig.HTTP_LOGGING,
        sessionMutex = sessionMutex,
    )

    /** `true` khi refresh token bị thu hồi; gốc điều hướng về màn đăng nhập rồi đặt lại `false`. */
    val sessionExpired = network.authenticator.sessionExpired

    /** Mã một lần từ deep link `dayhoc://auth/apple/callback`; màn đăng nhập lấy rồi đặt lại `null`. */
    val appleCallbackCode = MutableStateFlow<String?>(null)

    val authRepository = AuthRepository(
        network.retrofit.create(AuthApi::class.java), tokenStore, sessionMutex, onUser = localStore::rememberUser,
    )

    /** Xóa tài khoản; sống theo phiên app để giữ khóa của lệnh chưa rõ kết quả. */
    val accountDeletion = AccountDeletion(
        api = network.manualRetrofit.create(AccountApi::class.java),
        tokens = tokenStore,
        refresh = network.authenticator::refresh,
        scope = appScope,
        userId = localStore::userId,
        cleanUp = ::cleanUpDeletedAccount,
    )

    val sessionApi: SessionApi = network.retrofit.create(SessionApi::class.java)

    val membershipStore = MembershipStore(
        sessionApi, sessionPrefs, appScope, localStore,
        signedIn = { tokenStore.tokens != null },
        onUnauthorized = { if (tokenStore.tokens != null) sessionExpired.value = true },
    )

    val onboardingApi: OnboardingApi = network.retrofit.create(OnboardingApi::class.java)

    val todayApi: TodayApi = network.retrofit.create(TodayApi::class.java)

    val notificationsApi: NotificationsApi = network.retrofit.create(NotificationsApi::class.java)

    val classesApi: ClassesApi = network.retrofit.create(ClassesApi::class.java)

    val gradesApi: GradesApi = gradesApi(network)

    val parentApi: ParentApi = network.retrofit.create(ParentApi::class.java)

    /** Danh sách con và điểm lưu trên máy để xem khi mất mạng. */
    val familyCache = FamilyCache(localStore)

    private val filesApi: FilesApi = network.retrofit.create(FilesApi::class.java)

    /** Tải tệp lên kho S3 (biên lai). PUT đi bằng OkHttpClient trơn, không gắn token của app. */
    val fileUploader = FileUploader(filesApi, OkHttpBlobPutter())

    /** Ảnh biên lai cho giáo viên, tải bằng client trơn, chỉ giữ trong bộ nhớ. */
    val signedImages: ImageLoader = SignedImages(filesApi)

    /** Con phụ huynh đang xem (C18): nhớ trong phiên app, đổi vai trò rồi quay lại vẫn đúng con. */
    val parentSelectedChild = MutableStateFlow<String?>(null)

    /** Lời mời từ link; chỉ trong bộ nhớ. */
    val invites = InviteFlow(
        network.noResendRetrofit.create(ParentApi::class.java), membershipStore, parentSelectedChild, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    )

    /** Con vừa thêm qua lời mời: không gian phụ huynh báo một lần rồi đặt lại `null`. */
    val childAdded = MutableStateFlow<String?>(null)

    val scheduleApi: ScheduleApi = network.retrofit.create(ScheduleApi::class.java)

    val feesApi: FeesApi = network.retrofit.create(FeesApi::class.java)

    val reportsApi: ReportsApi = network.retrofit.create(ReportsApi::class.java)

    val receivablesApi: ReceivablesApi = receivablesApi(network)

    val transferClaimApi: TransferClaimApi = transferClaimApi(network)

    /** T11c đóng sau khi xử lý một lần báo chuyển khoản: màn trước (T10a, T11d) báo một lần. */
    val claimDone = MutableStateFlow<ClaimDone?>(null)

    // Không tự gửi lại: lỗi mạng cho biết lệnh bật dùng thử đã rời máy chưa.
    private val planApi: PlanApi = network.noResendRetrofit.create(PlanApi::class.java)

    /** Có Pro thì điểm danh giữ trên máy vì lớp chỉ xem được gửi ngay. */
    fun planClient() = PlanClient(planApi, ::resumeReadOnlyAttendance)

    val complianceApi: ComplianceApi = network.retrofit.create(ComplianceApi::class.java)

    val settingsApi: SettingsApi = network.retrofit.create(SettingsApi::class.java)
    val payoutApi: PayoutApi = network.retrofit.create(PayoutApi::class.java)
    val payoutWriteApi: PayoutWriteApi = network.manualRetrofit.create(PayoutWriteApi::class.java)
    val payoutSender = PayoutSender(tokenStore, network.authenticator::refresh)

    val bankCatalog = BankCatalog(network.retrofit.create(BanksApi::class.java))

    /** Tab phải mở ở không gian giáo viên (chạm thông báo; xóa tài khoản bị chặn vì còn lớp); không gian đó mở rồi đặt lại `null`. */
    val teacherLanding = MutableStateFlow<TeacherLanding?>(null)

    /** Hóa đơn vừa điều chỉnh, chốt hoặc hủy ở T10a, cũ trước (có thể nhiều hóa đơn trước khi về T10): T10 tô dòng và tải lại, rồi làm rỗng. */
    val invoiceChanged = MutableStateFlow<List<InvoiceDto>>(emptyList())

    /** Vừa thêm xong tài khoản nhận tiền mở từ M18: màn Học phí hoặc hóa đơn bên dưới báo một lần rồi đặt lại `false`. */
    val payoutAdded = MutableStateFlow(false)

    /** T06c đóng sau khi tạo, sửa, lưu trữ lớp: tab Lớp báo một lần rồi tải lại. */
    val classNotice = MutableStateFlow<ClassFormDone?>(null)

    /** Push FCM: token, quyền thông báo, làm mới chuông, mở màn Thông báo khi chạm. */
    val push = PushManager(context.applicationContext, network.retrofit.create(PushApi::class.java), localStore::userId, sessionPrefs, appScope)

    val pendingFeeStore = PendingFeeStore(sessionPrefs)

    private val appContext = context.applicationContext

    val attendanceApi: AttendanceApi = network.retrofit.create(AttendanceApi::class.java)

    /** Lịch và danh sách học sinh lưu sẵn trên máy (D2, D3). */
    val offlineSchedule = OfflineSchedule(scheduleApi, attendanceApi, localStore, localStore, ::currentOwner) { membershipStore.state.value.stale }

    /** Em không ghi được hoặc lệch học phí ở các buổi vừa gửi, hiện ở Hôm nay tới khi "Đã hiểu". */
    val followUps = FollowUpStore(localStore, localStore.owner)

    val syncEngine = AttendanceSyncEngine(attendanceApi, localStore, localStore, record = followUps::add) { localStore.owner.value }

    /** Điểm danh của một em còn trên máy, phải gửi trước khi đổi trạng thái học. */
    val pendingAttendance = OutboxPendingAttendance(localStore, localStore, syncEngine) { localStore.owner.value }

    /** Hôm nay và Lịch phải tải lại: vừa đồng bộ xong điểm danh, hoặc vai trò mới vừa thay bản lưu. */
    val lessonsChanged: Flow<Unit> = merge(syncEngine.events.filterIsInstance<SyncEvent.Synced>().map { }, membershipStore.refreshed)

    /** Thông báo T03 hiện sau khi T04 đóng hoặc khi đồng bộ nền bỏ lô; T03 lấy rồi đặt lại `null`. */
    val attendanceNotice = MutableStateFlow<AttendanceNotice?>(null)

    /** Buổi có lô trong outbox của chủ hiện tại (chờ hoặc lỗi), đọc từ outbox nên không cần mạng. */
    val outboxSessions: Flow<OutboxSessions> = combine(localStore.batches, localStore.owner, ::outboxSessionsOf).distinctUntilChanged()

    init {
        appScope.launch {
            syncEngine.events.collect { e ->
                when {
                    e is SyncEvent.Dropped -> attendanceNotice.value = AttendanceNotice.Dropped(e.code)
                    e is SyncEvent.Synced && e.rejected > 0 -> attendanceNotice.value = AttendanceNotice.PartlyRejected(e.rejected)
                }
            }
        }
    }

    /**
     * Gắn chủ của dữ liệu ngoại tuyến = người dùng (lưu bền từ lúc đăng nhập; chưa có thì hỏi `auth/me`) + tenant đang mở.
     * Gọi trước khi vào không gian giáo viên và mỗi khi đổi tenant. Chưa xác định được thì không gắn: T04 không cho lưu
     * và SyncEngine không gửi gì (đóng kín khi chưa biết chủ).
     */
    suspend fun bindAttendanceOwner(tenantId: String?) {
        tenantId ?: return
        val userId = localStore.userId() ?: try {
            authRepository.me().id.also(localStore::rememberUser)
        } catch (e: ApiError) {
            null
        } ?: return
        adoptThenSync(OutboxOwner(userId, tenantId), localStore::adopt, ::requestSync)
    }

    /** Chủ hiện tại; chưa gắn thì thử gắn lại theo vai trò đang mở (nút "Thử lại" của T04). */
    suspend fun currentOwner(): OutboxOwner? {
        localStore.owner.value?.let { return it }
        bindAttendanceOwner(membershipStore.state.value.active?.tenantId)
        return localStore.owner.value
    }

    /** Buổi còn điểm danh chưa đồng bộ của người đang đăng nhập, ở mọi tenant: đăng xuất và xóa tài khoản đều xóa hết. */
    suspend fun unsyncedSessions(): OutboxSessions =
        outboxSessionsOf(localStore.userId()?.let { localStore.batchesOf(it) }.orEmpty())

    /** Số lần ghi thu chưa rõ kết quả của người đang đăng nhập, ở mọi tenant: đăng xuất xóa hết. */
    suspend fun unsurePayments(): Int = localStore.userId()?.let { localStore.paymentAttemptCountOf(it) } ?: 0

    /** Gửi điểm danh của người đang đăng nhập ở mọi tenant, kể cả khi đang ở vai trò khác (trước khi xóa tài khoản); trả các buổi bị bỏ. */
    suspend fun syncAllTenants(): Set<String> {
        val userId = localStore.userId() ?: return emptySet()
        return syncEngine.flushAllOf(userId, localStore::userId)
    }

    /** Email để gửi mã; ghi luôn mã người dùng nếu máy chưa có, để tìm đúng điểm danh chưa gửi của họ. */
    suspend fun accountEmail(): String = authRepository.me().also { if (localStore.userId() == null) localStore.rememberUser(it.id) }.email

    /** Gửi outbox nếu đã đăng nhập (worker chạy lúc app chưa mở nên tự nạp token). */
    suspend fun syncNow(): FlushResult =
        if (tokenStore.tokens == null && tokenStore.load() == null) FlushResult.Done else syncEngine.flush().result

    /** Số lần gửi đang chạy hoặc đang chờ: nhiều yêu cầu dồn lại, tối đa một lần chạy và một lần chờ. */
    private val syncRequests = AtomicInteger(0)

    // Callback mạng chạy ở luồng khác, có thể đến ngay khi đăng ký: phải đứng sau mọi thứ requestSync() dùng.
    val connectivity: ConnectivityMonitor = AndroidConnectivityMonitor(context) { requestSync() }

    /** Khi mở app, quay lại màn, có mạng trở lại: gửi ngay; còn dở thì hẹn WorkManager. Đã có một lần đang chờ thì không xếp thêm. */
    fun requestSync() {
        if (syncRequests.incrementAndGet() > 2) {
            syncRequests.decrementAndGet()
            return
        }
        appScope.launch {
            try {
                if (syncNow() == FlushResult.Retry) AttendanceSyncWorker.schedule(appContext)
            } finally {
                syncRequests.decrementAndGet()
            }
        }
    }

    /** Không còn lớp chỉ đọc (đã nâng cấp): gửi lại lô điểm danh bị từ chối `READONLY_PLAN_LIMIT`. */
    fun resumeReadOnlyAttendance() {
        appScope.launch { if (syncEngine.resumeReadOnly().result == FlushResult.Retry) AttendanceSyncWorker.schedule(appContext) }
    }

    /** Vừa lưu một lô vào outbox: gửi ngay, và hẹn chạy nền khi có mạng. */
    fun onOutboxEnqueued() {
        AttendanceSyncWorker.schedule(appContext)
        requestSync()
    }

    /**
     * Đăng xuất: thu hồi phiên (nếu được), xóa token và mọi trạng thái của phiên trên máy.
     */
    suspend fun logout() {
        // forgetSession() quên người dùng: lấy trước để chỉ xóa dữ liệu của họ, giữ điểm danh chưa gửi của người khác.
        val userId = localStore.userId()
        // Trước khi thu hồi phiên (cần access token); best effort, không chặn đăng xuất.
        push.unregister()
        authRepository.logout()
        localStore.markWipe(userId)
        forgetSession()
        wipeUserData(userId)
    }

    /** Phiên không dùng được nữa mà chưa rõ đã xóa tài khoản chưa: bỏ phiên, giữ mọi dữ liệu trên máy (M09). */
    suspend fun dropSession() {
        authRepository.forgetTokens()
        sessionExpired.value = false
        forgetSession()
    }

    /**
     * Tài khoản đã xóa trên server (server cũng đã gỡ thiết bị nhận push): dọn mọi dữ liệu của người này trên máy.
     * Không gọi server vì phiên đã chết. Một bước lỗi không chặn bước sau.
     */
    private suspend fun cleanUpDeletedAccount(userId: String?) {
        suspend fun step(what: String, block: suspend () -> Unit) = try {
            block()
        } catch (e: Exception) {
            Log.w("DayHocApp", "Dọn sau khi xóa tài khoản, $what: ${e.javaClass.simpleName}")
        }
        withContext(NonCancellable) {
            step("ghi dấu cần dọn") { localStore.markWipe(userId) }
            step("token") { authRepository.forgetTokens() }
            sessionExpired.value = false
            step("phiên") { forgetSession() }
            step("dữ liệu ngoại tuyến") { wipeUserData(userId) }
        }
    }

    private suspend fun wipeUserData(userId: String?) {
        invoiceChanged.value = emptyList()
        classNotice.value = null
        payoutAdded.value = false
        claimDone.value = null
        attendanceNotice.value = null
        // Hủy việc đồng bộ nền trước.
        AttendanceSyncWorker.cancel(appContext)
        // Đợi lần gửi đang chạy xong rồi mới xóa; lần gửi sau thấy chưa có chủ nên không mở lại CSDL.
        syncEngine.exclusive { localStore.wipe(userId) }
    }

    /**
     * Quên vai trò của phiên vừa hết (đăng xuất hoặc refresh bị từ chối). Học phí Trọn khóa đang chờ
     * thì giữ: chỉ có id lớp và số tiền, đăng nhập lại vẫn ghi được ở bước 3.
     */
    suspend fun forgetSession() {
        // Tin của người vừa rời đi: không còn trên khay, không mở ở tài khoản đăng nhập sau.
        push.tap.value = null
        push.openNotificationId.value = null
        teacherLanding.value = null
        NotificationManagerCompat.from(appContext).cancelAll()
        accountDeletion.reset()
        invites.sessionEnded()
        membershipStore.clear()
        parentSelectedChild.value = null
        push.forgetToken()
        // Hết phiên: bỏ gắn chủ để SyncEngine không gửi gì; lô giữ nguyên chờ chủ đó đăng nhập lại.
        localStore.unbindOwner()
    }
}
