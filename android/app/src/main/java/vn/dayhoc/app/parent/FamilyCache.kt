package vn.dayhoc.app.parent

import java.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.dayhoc.app.core.localdb.JsonCache

/** Điểm của một con và lúc tải ([at], mili giây). */
@Serializable
data class GradesCopy(val data: FamilyGradesDto, val at: Long)

@Serializable
private data class FamilyCopy(val children: List<FamilyStudentDto> = emptyList(), val grades: Map<String, GradesCopy> = emptyMap())

/**
 * Danh sách con và điểm từng con trên máy để xem khi mất mạng (L11). Nằm chung một dòng của [JsonCache] để con bị gỡ thì điểm của con đó mất cùng lúc;
 * theo người dùng, xóa khi đăng xuất. `user` lấy bằng [userId] trước khi gọi mạng: kết quả về muộn không ghi cho người đăng nhập sau.
 */
class FamilyCache(private val cache: JsonCache, private val now: () -> Instant = Instant::now) {
    private val lock = Mutex()

    fun userId(): String? = cache.userId()

    /** `null` = chưa có con nào trên máy. */
    suspend fun children(): List<FamilyStudentDto>? = read(userId())?.children?.takeIf { it.isNotEmpty() }

    suspend fun grades(studentId: String): GradesCopy? = read(userId())?.grades?.get(studentId)

    /** Con không còn trong [children] thì mất luôn điểm đã lưu. */
    suspend fun saveChildren(user: String?, children: List<FamilyStudentDto>) {
        val ids = children.map { it.id }
        edit(user) { it.copy(children = children, grades = it.grades.filterKeys { id -> id in ids }) }
    }

    suspend fun saveGrades(user: String?, studentId: String, data: FamilyGradesDto) =
        edit(user) { it.copy(grades = it.grades + (studentId to GradesCopy(data, now().toEpochMilli()))) }

    suspend fun forgetGrades(user: String?, studentId: String) = edit(user) { it.copy(grades = it.grades - studentId) }

    suspend fun clear(user: String?) = edit(user) { FamilyCopy() }

    private suspend fun edit(user: String?, change: (FamilyCopy) -> FamilyCopy) {
        if (user == null) return
        // Rời màn giữa chừng vẫn ghi xong: dữ liệu phải xóa không được sót lại.
        withContext(NonCancellable) {
            lock.withLock { cache.cache(KIND, user, "", JSON.encodeToString(FamilyCopy.serializer(), change(read(user) ?: FamilyCopy()))) }
        }
    }

    private suspend fun read(user: String?): FamilyCopy? {
        val saved = user?.let { cache.cached(KIND, it) } ?: return null
        return try {
            JSON.decodeFromString(FamilyCopy.serializer(), saved.json)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val KIND = "family"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
