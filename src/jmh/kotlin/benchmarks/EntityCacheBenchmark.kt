package benchmarks

import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.dao.entityCache
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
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
 * Benchmarks EntityCache (DAO layer) store and lookup overhead.
 *
 * Issue 3: EntityCache uses a LinkedHashMap<EntityID, Entity> per entity class.
 * Each cache lookup does a hash comparison on EntityID (boxed integer), adding
 * allocation and cache-line pressure under sequential access patterns.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.SECONDS)
open class EntityCacheBenchmark {

    private lateinit var dataSource: HikariDataSource
    private lateinit var db: Database
    private val smallIds = mutableListOf<Int>()
    private val largeIds = mutableListOf<Int>()

    @Setup(Level.Trial)
    fun setup() {
        dataSource = createDataSource(poolSize = 2)
        db = setupDatabase(dataSource)

        transaction(db) {
            BenchUsers.deleteAll()

            // Seed 100 entities for the small benchmark
            repeat(100) { i ->
                val u = BenchUser.new {
                    name = "user_$i"
                    email = "user_$i@example.com"
                }
                smallIds.add(u.id.value)
            }

            // Seed 4900 more entities for the large benchmark
            repeat(4900) { i ->
                val u = BenchUser.new {
                    name = "bulk_$i"
                    email = "bulk_$i@example.com"
                }
                largeIds.add(u.id.value)
            }
            largeIds.addAll(smallIds)
        }
    }

    @TearDown(Level.Trial)
    fun teardown() {
        dataSource.close()
    }

    /**
     * Removes the temporary rows that [entityStoreLookup100] inserts on each invocation so the
     * table does not grow without bound across warmup and measurement iterations. Runs after every
     * invocation (warmup included). Only the temp rows (email domain `@bench.com`) are deleted, so
     * the pre-seeded rows that [entityStoreLookup5000] reads are left untouched — for that
     * benchmark, which inserts nothing, this is a harmless no-op.
     */
    @TearDown(Level.Invocation)
    fun cleanupTempRows() {
        transaction(db) {
            BenchUsers.deleteWhere { BenchUsers.email like "%@bench.com" }
        }
    }

    /**
     * Measures DAO entity store + cache-hit lookup for 100 entities per transaction.
     * The second findById pass reads from the in-transaction EntityCache (LinkedHashMap).
     */
    @Benchmark
    fun entityStoreLookup100(bh: Blackhole) {
        transaction(db) {
            // Insert 100 new entities (fills EntityCache for this transaction)
            val ids = (1..100).map { i ->
                BenchUser.new {
                    name = "tmp_$i"
                    email = "tmp_$i@bench.com"
                }
            }.map { it.id.value }

            // Look them all up via cache (all hits — exercises LinkedHashMap.get path)
            ids.forEach { id ->
                bh.consume(BenchUser.findById(id)?.name)
            }
        }
    }

    /**
     * Measures reading 5000 pre-seeded rows through the DAO cache.
     * Forces cache invalidation mid-transaction to expose LinkedHashMap rebuild cost.
     */
    @Benchmark
    fun entityStoreLookup5000(bh: Blackhole) {
        transaction(db) {
            // First pass: load from DB (cold cache)
            largeIds.take(5000).forEach { id ->
                bh.consume(BenchUser.findById(id)?.name)
            }

            // Clear the transaction-local entity cache, forcing a DB reload
            entityCache.clear(flush = false)

            // Second pass: reload from DB again, measuring pure cache-fill throughput
            largeIds.take(5000).forEach { id ->
                bh.consume(BenchUser.findById(id)?.name)
            }
        }
    }
}
