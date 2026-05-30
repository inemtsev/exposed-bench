package benchmarks

import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.TearDown
import org.openjdk.jmh.infra.Blackhole
import java.util.concurrent.TimeUnit

/**
 * Benchmarks batch insert allocation patterns.
 *
 * Issue 4: BatchInsertStatement builds one HashMap<Column, Any?> per row,
 * then copies values into the JDBC PreparedStatement. For large batches
 * this means N map allocations and N boxing operations per column.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.SECONDS)
open class BatchInsertBenchmark {

    private lateinit var dataSource: HikariDataSource
    private lateinit var db: Database

    private val data100 = (1..100).map { i -> Pair("user_$i", "user_$i@example.com") }
    private val data5000 = (1..5000).map { i -> Pair("user_$i", "user_$i@example.com") }

    @Setup(Level.Trial)
    fun setup() {
        dataSource = createDataSource(poolSize = 2)
        db = setupDatabase(dataSource)
    }

    @Setup(Level.Iteration)
    fun truncate() {
        transaction(db) { BenchUsers.deleteAll() }
    }

    @TearDown(Level.Trial)
    fun teardown() {
        dataSource.close()
    }

    /** Measures batch-insert throughput for 100 rows in one statement. */
    @Benchmark
    fun batchInsert100(bh: Blackhole) {
        transaction(db) {
            val rows = BenchUsers.batchInsert(data100, shouldReturnGeneratedValues = false) { (name, email) ->
                this[BenchUsers.name] = name
                this[BenchUsers.email] = email
            }
            bh.consume(rows.size)
        }
    }

    /** Measures batch-insert throughput for 5000 rows — magnifies per-row HashMap allocation cost. */
    @Benchmark
    fun batchInsert5000(bh: Blackhole) {
        transaction(db) {
            val rows = BenchUsers.batchInsert(data5000, shouldReturnGeneratedValues = false) { (name, email) ->
                this[BenchUsers.name] = name
                this[BenchUsers.email] = email
            }
            bh.consume(rows.size)
        }
    }
}
