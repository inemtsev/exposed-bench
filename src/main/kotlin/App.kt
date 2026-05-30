import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

fun main() {
    // Defaults target the isolated docker-compose Postgres on host port 5433 (NOT 5432,
    // which is the local trader cluster). Override via env to point elsewhere.
    Database.connect(
        url = System.getenv("EXPOSED_BENCH_JDBC_URL") ?: "jdbc:postgresql://localhost:5433/exposed_bench",
        driver = "org.postgresql.Driver",
        user = System.getenv("EXPOSED_BENCH_DB_USER") ?: "bench",
        password = System.getenv("EXPOSED_BENCH_DB_PASSWORD") ?: "bench123"
    )

    transaction {
        SchemaUtils.create(Users)
    }

    embeddedServer(Netty, port = 8080) {
        routing {
            get("/health") {
                call.respondText("OK")
            }
        }
    }.start(wait = true)
}
