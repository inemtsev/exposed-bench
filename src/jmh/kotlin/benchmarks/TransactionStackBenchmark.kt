package benchmarks

import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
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
import org.openjdk.jmh.annotations.Threads
import org.openjdk.jmh.infra.Blackhole
import java.util.concurrent.TimeUnit

/**
 * Benchmarks ThreadLocalTransactionsStack push/pop overhead.
 *
 * Issue 2: every `transaction { }` call pushes to a ThreadLocal stack and pops on exit.
 * Under concurrent load this creates per-thread allocations and ThreadLocal contention.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.SECONDS)
open class TransactionStackBenchmark {

    private lateinit var dataSource: HikariDataSource
    private lateinit var db: Database

    @Setup(Level.Trial)
    fun setup() {
        dataSource = createDataSource(poolSize = 8)
        db = setupDatabase(dataSource)
        // Seed a single row so SELECT has something to return
        transaction(db) {
            BenchUsers.deleteAll()
            BenchUsers.insert {
                it[name] = "seed"
                it[email] = "seed@example.com"
            }
        }
    }

    @TearDown(Level.Trial)
    fun teardown() {
        dataSource.close()
    }

    /**
     * Single-threaded: measures the overhead of opening + closing a transaction with a tiny query.
     * Isolates ThreadLocalTransactionsStack push/pop from any network or parse cost.
     */
    @Benchmark
    @Threads(1)
    fun singleThreadedTransactionPushPop(bh: Blackhole) {
        transaction(db) {
            bh.consume(BenchUsers.selectAll().limit(1).firstOrNull())
        }
    }

    /**
     * Multi-threaded: 8 threads hammer transactions concurrently.
     * Exposes ThreadLocal write-back contention and transaction manager synchronization.
     */
    @Benchmark
    @Threads(8)
    fun concurrentTransactionThroughput(bh: Blackhole) {
        transaction(db) {
            bh.consume(BenchUsers.selectAll().limit(1).firstOrNull())
        }
    }

    /**
     * Coroutine-based: wraps 16 parallel coroutines each running a transaction.
     * Models the real-world pattern of a Ktor endpoint spawning DB calls on Dispatchers.IO.
     */
    @Benchmark
    fun coroutineConcurrentTransactions(bh: Blackhole) {
        runBlocking(Dispatchers.IO) {
            val jobs = (1..16).map {
                launch {
                    transaction(db) {
                        bh.consume(BenchUsers.selectAll().limit(1).firstOrNull())
                    }
                }
            }
            jobs.forEach { it.join() }
        }
    }
}
