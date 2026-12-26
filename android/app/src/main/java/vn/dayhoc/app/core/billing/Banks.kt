package vn.dayhoc.app.core.billing

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import vn.dayhoc.app.core.network.apiCall

interface BanksApi {
    /** Công khai, không phân trang; thứ tự do server quyết định. */
    @GET("banks")
    suspend fun list(): BankListDto
}

@Serializable
data class BankListDto(val items: List<BankDto> = emptyList())

@Serializable
data class BankDto(
    val bin: String,
    val shortName: String = "",
    val name: String = "",
    /** `false`: chỉ để tra tên từ BIN, không cho chọn làm tài khoản nhận tiền. */
    val transferSupported: Boolean = false,
)

/** Danh mục ngân hàng, tải một lần cho cả phiên app; lỗi thì lần gọi sau tải lại. */
class BankCatalog(private val api: BanksApi) {
    @Volatile
    private var cached: List<BankDto>? = null

    suspend fun get(): List<BankDto> = cached ?: apiCall { api.list() }.items.also { cached = it }
}

/** Tên ngắn theo BIN; `null` khi chưa có danh mục hoặc BIN lạ. */
fun bankShortName(banks: List<BankDto>?, bin: String): String? = banks?.firstOrNull { it.bin == bin }?.shortName?.takeIf { it.isNotBlank() }
