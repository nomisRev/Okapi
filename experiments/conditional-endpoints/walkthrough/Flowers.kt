package flowers

import arrow.core.raise.Raise
import comparison.Catalogue
import comparison.Failure
import comparison.Selection
import http.cache.EntityTag
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The row is valid only inside lookup. Render materializes an independent Kotlin value.
class FlowerRow(private val input: Selection, private val row: ResultSet, private val renders: AtomicInteger) {
    private val revision = row.getInt("revision")
    val tag = EntityTag.weak("${input.shop}-${input.language}-$revision")

    fun render(): Catalogue {
        renders.incrementAndGet()
        return Catalogue(input.shop, row.getString("product"), revision)
    }
}

class Flowers private constructor(private val url: String) {
    val lookups = AtomicInteger()
    val renders = AtomicInteger()

    context(errors: Raise<Failure>)
    suspend fun <T> lookup(input: Selection, read: suspend (FlowerRow) -> T): T = withContext(Dispatchers.IO) {
        lookups.incrementAndGet()
        DriverManager.getConnection(url).use { db ->
            db.prepareStatement("select revision, product from catalogues where shop = ? and lang = ?").use { query ->
                query.setString(1, input.shop)
                query.setString(2, input.language)
                query.executeQuery().use { result ->
                    if (!result.next()) errors.raise(Failure.Missing)
                    read(FlowerRow(input, result, renders))
                }
            }
        }
    }

    suspend fun publishRose() = withContext(Dispatchers.IO) {
        DriverManager.getConnection(url).use { db ->
            db.createStatement().use { statement ->
                val updated = statement.executeUpdate(
                    "update catalogues set product = 'rose', revision = revision + 1 where shop = 'flowers' and lang = 'en'"
                )
                check(updated == 1)
            }
        }
    }

    companion {
        // The keeper owns the in-memory database for the lifetime of the server.
        suspend fun <T> open(run: suspend (Flowers) -> T): T = withContext(Dispatchers.IO) {
            val url = "jdbc:h2:mem:${UUID.randomUUID()}"
            DriverManager.getConnection(url).use { keeper ->
                keeper.createStatement().use { statement ->
                    statement.execute("create table catalogues(shop varchar, lang varchar, revision int, product varchar, primary key(shop, lang))")
                    statement.execute("insert into catalogues values ('flowers', 'en', 1, 'tulip'), ('flowers', 'fr', 1, 'tulipe')")
                }
                run(Flowers(url))
            }
        }
    }
}
