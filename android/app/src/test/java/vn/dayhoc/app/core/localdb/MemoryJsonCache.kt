package vn.dayhoc.app.core.localdb

/** Như LocalStore: chỉ ghi cho người đang đăng nhập, ghi thì xóa bản của người khác. */
class MemoryJsonCache(var user: String? = "u1") : JsonCache {
    val entries = mutableMapOf<Triple<String, String, String>, CachedJson>()
    var now = 0L

    override fun userId() = user
    override suspend fun cached(kind: String, userId: String, tenantId: String) = entries[Triple(kind, userId, tenantId)]
    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) {
        if (userId != user) return
        entries.keys.removeAll { it.second != userId }
        entries[Triple(kind, userId, tenantId)] = CachedJson(json, now)
    }

    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) {
        entries.keys.removeAll { it.second == userId && it.third != "" && it.third !in tenantIds }
    }
}
