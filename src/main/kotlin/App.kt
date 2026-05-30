import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

fun main() {
    Database.connect(
        url = "jdbc:postgresql://localhost:5432/exposed_bench",
        driver = "org.postgresql.Driver",
        user = "bench",
        password = "bench123"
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
