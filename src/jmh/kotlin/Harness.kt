package benchmarks

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable
import org.jetbrains.exposed.v1.dao.IntEntity
import org.jetbrains.exposed.v1.dao.IntEntityClass
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** Shared table definition used by all JMH benchmarks. */
object BenchUsers : IntIdTable("bench_users") {
    val name = varchar("name", 255)
    val email = varchar("email", 255)
}

class BenchUser(id: EntityID<Int>) : IntEntity(id) {
    companion object : IntEntityClass<BenchUser>(BenchUsers)

    var name by BenchUsers.name
    var email by BenchUsers.email
}

// Defaults target the isolated docker-compose Postgres on host port 5433 (NOT 5432,
// which is the local trader cluster). Override via env to point elsewhere.
private val DB_URL = System.getenv("EXPOSED_BENCH_JDBC_URL") ?: "jdbc:postgresql://localhost:5433/exposed_bench"
private val DB_USER = System.getenv("EXPOSED_BENCH_DB_USER") ?: "bench"
private val DB_PASSWORD = System.getenv("EXPOSED_BENCH_DB_PASSWORD") ?: "bench123"

/** Returns a configured HikariCP data source for benchmarks. */
fun createDataSource(poolSize: Int = 2): HikariDataSource {
    val config = HikariConfig().apply {
        jdbcUrl = DB_URL
        username = DB_USER
        password = DB_PASSWORD
        driverClassName = "org.postgresql.Driver"
        maximumPoolSize = poolSize
        minimumIdle = 1
        connectionTimeout = 30_000
        idleTimeout = 60_000
        maxLifetime = 120_000
        isAutoCommit = false
    }
    return HikariDataSource(config)
}

/** Connects Exposed to the given data source and creates the bench_users table. */
fun setupDatabase(dataSource: HikariDataSource): Database {
    val db = Database.connect(dataSource)
    transaction(db) {
        SchemaUtils.create(BenchUsers)
    }
    return db
}
