package http.cache

import io.github.reactivecircus.cache4k.Cache as Cache4k

/** Bounded storage for `client.with(cache(cache4k(256)))`. */
fun cache4k(maxEntries: Int): Cache {
    require(maxEntries > 0)
    val storage = Cache4k.Builder<Cache.Key, Cache.Entry>().maximumCacheSize(maxEntries.toLong()).build()
    return object : Cache {
        override suspend fun get(key: Cache.Key): Cache.Entry? = storage.get(key)
        override suspend fun put(key: Cache.Key, entry: Cache.Entry) {
            storage.put(key, entry)
        }
        override suspend fun remove(key: Cache.Key) {
            storage.invalidate(key)
        }
    }
}
