package invitations

import java.sql.Connection
import java.sql.Statement
import javax.sql.DataSource
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A call of JDBC blocks its thread, so it leaves the threads of the server. The pool is the limit on how many run at once. */
suspend fun <A> DataSource.query(block: (Connection) -> A): A = withContext(Dispatchers.IO) { connection.use(block) }

class Store(private val pool: DataSource) {
    suspend fun migrate(): Unit = pool.query { connection ->
        connection.createStatement().use {
            it.execute(
                """
                create table if not exists invitation(
                    id int auto_increment primary key, email varchar(320) not null, invited_by varchar(255) not null, expires bigint not null
                )
                """,
            )
        }
    }

    suspend fun create(email: String, by: String, expires: Instant): Invitation = pool.query { connection ->
        connection.prepareStatement("insert into invitation(email, invited_by, expires) values (?, ?, ?)", Statement.RETURN_GENERATED_KEYS).use { insert ->
            insert.setString(1, email)
            insert.setString(2, by)
            insert.setLong(3, expires.epochSeconds)
            insert.executeUpdate()
            insert.generatedKeys.use { keys ->
                keys.next()
                Invitation(keys.getInt(1), email, by, Instant.fromEpochSeconds(expires.epochSeconds))
            }
        }
    }

    suspend fun find(id: Int): Invitation? = pool.query { connection ->
        connection.prepareStatement("select id, email, invited_by, expires from invitation where id = ?").use { select ->
            select.setInt(1, id)
            select.executeQuery().use { rows ->
                if (rows.next()) Invitation(rows.getInt(1), rows.getString(2), rows.getString(3), Instant.fromEpochSeconds(rows.getLong(4))) else null
            }
        }
    }

    /** How many invitations were deleted. */
    suspend fun purge(before: Instant): Int = pool.query { connection ->
        connection.prepareStatement("delete from invitation where expires < ?").use { delete ->
            delete.setLong(1, before.epochSeconds)
            delete.executeUpdate()
        }
    }
}
