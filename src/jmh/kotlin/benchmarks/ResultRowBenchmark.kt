package benchmarks

import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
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
 * Benchmarks ResultRow allocation patterns when fetching rows via Exposed DSL.
 *
 * Issue 1: each ResultRow allocates a HashMap for column value caching,
 * causing significant GC pressure at high query rates.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.SECONDS)
open class ResultRowBenchmark {

    private lateinit var dataSource: HikariDataSource
    private lateinit var db: Database

    @Setup(Level.Trial)
    fun setup() {
        dataSource = createDataSource(poolSize = 2)
        db = setupDatabase(dataSource)
    }

    @Setup(Level.Iteration)
    fun seedSmall() {
        transaction(db) {
            BenchUsers.deleteAll()
            BenchUsers.batchInsert((1..100).asIterable(), shouldReturnGeneratedValues = false) { i ->
                this[BenchUsers.name] = "user_$i"
                this[BenchUsers.email] = "user_$i@example.com"
            }
        }
    }

    @TearDown(Level.Trial)
    fun teardown() {
        dataSource.close()
    }

    /** Measures throughput of fetching 100 rows; each ResultRow allocation is included. */
    @Benchmark
    fun fetch100Rows(bh: Blackhole) {
        transaction(db) {
            BenchUsers.selectAll().forEach { row ->
                bh.consume(row[BenchUsers.name])
            }
        }
    }
}

/**
 * Separate state for the 5000-row variant so setup cost stays proportional.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.SECONDS)
open class ResultRow5kBenchmark {

    private lateinit var dataSource: HikariDataSource
    private lateinit var db: Database

    @Setup(Level.Trial)
    fun setup() {
        dataSource = createDataSource(poolSize = 2)
        db = setupDatabase(dataSource)
    }

    @Setup(Level.Iteration)
    fun seedLarge() {
        transaction(db) {
            BenchUsers.deleteAll()
            BenchUsers.batchInsert((1..5000).asIterable(), shouldReturnGeneratedValues = false) { i ->
                this[BenchUsers.name] = "user_$i"
                this[BenchUsers.email] = "user_$i@example.com"
            }
        }
    }

    @TearDown(Level.Trial)
    fun teardown() {
        dataSource.close()
    }

    /** Measures throughput of fetching 5000 rows; allocation pressure from ResultRow cache is visible here. */
    @Benchmark
    fun fetch5000Rows(bh: Blackhole) {
        transaction(db) {
            BenchUsers.selectAll().forEach { row ->
                bh.consume(row[BenchUsers.name])
            }
        }
    }
}
