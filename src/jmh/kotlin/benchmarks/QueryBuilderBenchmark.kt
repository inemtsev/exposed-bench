package benchmarks

import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.jdbc.Database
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
 * Benchmarks Exposed DSL query building.
 *
 * Issue 5: every call to `prepareSQL` allocates a new `StringBuilder` inside `QueryBuilder`
 * plus a mutable `_args` list. For applications that re-build the same queries on every
 * request this creates continuous GC pressure proportional to query complexity.
 *
 * Two measurement contexts are deliberately distinct here:
 *  - [buildSimpleSelect] and [build100Selects] build SQL through the Exposed DSL, which calls
 *    `prepareSQL`. That requires a current transaction for dialect resolution, so these run inside
 *    `transaction(db)` and therefore **include transaction overhead** (connection acquire +
 *    BEGIN/COMMIT). They do not execute the query, so there is no result-set round-trip, but the
 *    transaction lifecycle is part of the measured cost.
 *  - [rawQueryBuilderAllocation] exercises `QueryBuilder` string-appending **with no transaction**,
 *    isolating the pure `StringBuilder` allocation cost with zero DB/transaction overhead.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.SECONDS)
open class QueryBuilderBenchmark {

    private lateinit var dataSource: HikariDataSource
    private lateinit var db: Database

    @Setup(Level.Trial)
    fun setup() {
        dataSource = createDataSource(poolSize = 2)
        db = setupDatabase(dataSource)
    }

    @TearDown(Level.Trial)
    fun teardown() {
        dataSource.close()
    }

    /**
     * Measures how fast Exposed can build the SQL string for a simple SELECT.
     * Each call allocates a `QueryBuilder` (new `StringBuilder` + `MutableList`).
     *
     * Includes full transaction overhead (BEGIN/COMMIT): `prepareSQL` resolves the active dialect
     * via the current transaction, so a `transaction(db)` context is required. No query is executed.
     */
    @Benchmark
    fun buildSimpleSelect(bh: Blackhole) {
        transaction(db) {
            val query = BenchUsers.selectAll()
            val sql = query.prepareSQL(QueryBuilder(prepared = false))
            bh.consume(sql)
        }
    }

    /**
     * Builds 100 distinct query strings per benchmark invocation — simulates a
     * request handler that assembles multiple DSL queries per request.
     *
     * Includes full transaction overhead (BEGIN/COMMIT) for the same dialect-resolution reason as
     * [buildSimpleSelect]; the 100 builds are amortized over a single transaction. No query is executed.
     */
    @Benchmark
    fun build100Selects(bh: Blackhole) {
        transaction(db) {
            repeat(100) {
                val query = BenchUsers.selectAll()
                val sql = query.prepareSQL(QueryBuilder(prepared = false))
                bh.consume(sql)
            }
        }
    }

    /**
     * Raw SQL building only — no transaction, no DB round-trip. Measures pure `QueryBuilder`
     * construction and string-appending overhead, bypassing the Exposed DSL entirely, to isolate
     * the `StringBuilder` allocation cost with zero transaction overhead.
     */
    @Benchmark
    fun rawQueryBuilderAllocation(bh: Blackhole) {
        repeat(100) {
            val builder = QueryBuilder(prepared = false)
            builder.append("SELECT id, name, email FROM bench_users WHERE id = ")
            builder.append(it.toString())
            bh.consume(builder.toString())
        }
    }
}
