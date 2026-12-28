package http.cache

import com.github.benmanes.caffeine.cache.Caffeine

/** Bounded storage for `client.with(cache(caffeineCache(256)))`. */
fun caffeineCache(maxEntries: Int): Cache {
    require(maxEntries > 0)
    val storage = Caffeine.newBuilder().maximumSize(maxEntries.toLong()).build<Cache.Key, Cache.Entry>()
    return object : Cache {
        override suspend fun get(key: Cache.Key): Cache.Entry? = storage.getIfPresent(key)
        override suspend fun put(key: Cache.Key, entry: Cache.Entry) {
            storage.put(key, entry)
        }
        override suspend fun remove(key: Cache.Key) {
            storage.invalidate(key)
        }
    }
}
