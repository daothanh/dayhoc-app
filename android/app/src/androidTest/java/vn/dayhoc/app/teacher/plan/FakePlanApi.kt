package vn.dayhoc.app.teacher.plan

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vn.dayhoc.app.core.network.ApiError

internal fun freePlan(trial: Boolean = true, classes: Int = 3, students: Int = 20) =
    PlanUsageDto(PlanDto(trialAvailable = trial), PlanLimitsDto(3, 20), PlanCountsDto(classes, students))

internal fun trialPlan(daysLeft: Int = 14) =
    PlanUsageDto(PlanDto("pro", "trialing", "2027-01-05T07:15:00Z", daysLeft), usage = PlanCountsDto(5, 23))

internal fun expiredPlan() =
    PlanUsageDto(PlanDto("free", "expired", "2026-12-30T07:15:00Z", 0), PlanLimitsDto(3, 20), PlanCountsDto(5, 23), PlanReadOnlyDto(2))

/** Như server: bật thử một lần; [lost] = lệnh đã vào mà mất phản hồi. */
internal class FakePlanApi(var usage: PlanUsageDto = freePlan()) : PlanApi {
    var usageError: ApiError? = null

    /** Lỗi lần lượt của các lần bật thử, hết thì thành công. */
    val trialErrors = ArrayDeque<Exception>()
    var lost = false
    val trialKeys = mutableListOf<String>()
    var usageCalls = 0
    var beforeTrial: suspend () -> Unit = {}

    /** Số lần dùng thử server đã cấp. */
    var granted = 0
    private var grantedKey: String? = null

    override suspend fun planUsage(): PlanUsageDto {
        usageCalls++
        usageError?.let { throw it }
        return usage
    }

    override suspend fun startTrial(key: String): PlanUsageDto {
        trialKeys += key
        beforeTrial()
        trialErrors.removeFirstOrNull()?.let { throw it }
        if (key != grantedKey) {
            if (usage.plan.code == "pro") throw ApiError.Http(ApiError.CONFLICT_STALE, 409)
            if (!usage.plan.trialAvailable) throw ApiError.Http(ApiError.TRIAL_ALREADY_USED, 422)
            grantedKey = key
            granted++
            usage = trialPlan()
        }
        if (lost) {
            lost = false
            throw ApiError.Timeout
        }
        return usage
    }
}

internal fun plan(api: PlanApi = FakePlanApi(), onPro: () -> Unit = {}) = PlanClient(api, onPro)

/** 402 như server, đủ chi tiết. */
internal fun limit402(limit: Int, current: Int, attempted: Int = 1) = ApiError.Http(
    ApiError.PLAN_LIMIT_EXCEEDED, 402,
    JsonObject(mapOf("limit" to limit, "current" to current, "attempted" to attempted).mapValues { JsonPrimitive(it.value) } + ("feature" to JsonPrimitive("x"))),
)
