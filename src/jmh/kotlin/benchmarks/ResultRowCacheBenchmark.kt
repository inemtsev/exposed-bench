package benchmarks

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.EntityIDColumnType
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import org.openjdk.jmh.infra.Blackhole
import java.util.concurrent.TimeUnit

/**
 * DB-free microbenchmark for the [ResultRow] value cache.
 *
 * Unlike [ResultRowBenchmark], this never opens a transaction or touches JDBC, so a Postgres
 * round-trip cannot drown out the few-bytes-per-read difference the cache change actually targets.
 * Rows are built with [ResultRow.createAndFillValues] and read through a [Blackhole]; pair this with
 * JMH's gc profiler (already enabled in build.gradle.kts) and read `gc.alloc.rate.norm` (bytes/op).
 *
 * The parameter axes correspond to the cases that decide whether the array design wins:
 *  - [rowWidth]    sizes the backing structure (narrow projection vs wide selectAll).
 *  - [coverage]    completeness: read ONE column vs ALL present columns.
 *  - [readsPerCol] re-reads: single pass vs repeated reads of the same column.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(1)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
open class ResultRowCacheBenchmark {

    /** 32 integer columns; benchmarks use the first [rowWidth] of them. */
    object WideTable : Table("micro_wide") {
        val cols: List<Column<Int>> = (0 until 32).map { integer("c$it") }
    }

    /** Number of columns present in the row — sizes the cache arrays (new) / LinkedHashMap (old). */
    @Param("2", "32")
    var rowWidth: Int = 0

    /** Fraction of present columns actually read: ONE = 1 column, ALL = every present column. */
    @Param("ONE", "ALL")
    lateinit var coverage: String

    /** Times each covered column is read: 1 = single pass (miss-dominated), 10 = repeated re-reads. */
    @Param("1", "10")
    var readsPerCol: Int = 0

    private lateinit var present: List<Column<Int>>
    private lateinit var data: Map<Expression<*>, Any?>
    private var colsToRead: Int = 0

    // Prebuilt, primed row reused across invocations -> isolates the cache-HIT read path.
    private lateinit var prebuiltRow: ResultRow

    @Setup(Level.Trial)
    fun setup() {
        present = WideTable.cols.take(rowWidth)
        data = present.associateWith { 1 as Any? }
        colsToRead = if (coverage == "ONE") 1 else rowWidth
        prebuiltRow = ResultRow.createAndFillValues(data)
        // Prime so the readHits benchmark measures pure cache hits, not first-read misses.
        repeat(colsToRead) { i -> prebuiltRow[present[i]] }
    }

    /**
     * Construct a fresh row, then read each covered column [readsPerCol] times.
     * Captures per-row construction cost (two arrays vs a LinkedHashMap) plus the first-read miss path.
     */
    @Benchmark
    fun buildAndRead(bh: Blackhole) {
        val row = ResultRow.createAndFillValues(data)
        var r = 0
        while (r < readsPerCol) {
            var i = 0
            while (i < colsToRead) {
                bh.consume(row[present[i]])
                i++
            }
            r++
        }
    }

    /**
     * Read covered columns from a prebuilt, primed row — the cache-HIT path only.
     * This is where the array design's zero-allocation hit should beat the old per-read Pair key.
     */
    @Benchmark
    fun readHits(bh: Blackhole) {
        val row = prebuiltRow
        var r = 0
        while (r < readsPerCol) {
            var i = 0
            while (i < colsToRead) {
                bh.consume(row[present[i]])
                i++
            }
            r++
        }
    }
}

/**
 * Isolates the EntityID dual-view overflow path: the `EntityID` column and its raw `idColumn` are
 * equals()-equal but carry different column types, so reading both forces the lazy overflow HashMap.
 * This is the hottest column in the DAO API, so it is worth measuring on its own.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(1)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
open class ResultRowEntityIdViewBenchmark {

    object Users : IntIdTable("micro_users") {
        val name = varchar("name", 50)
    }

    private val entityIdCol: Column<*> = Users.id

    @Suppress("UNCHECKED_CAST")
    private val rawIdCol: Column<*> = (entityIdCol.columnType as EntityIDColumnType<Int>).idColumn

    private lateinit var row: ResultRow

    @Setup(Level.Trial)
    fun setup() {
        row = ResultRow.createAndFillValues(mapOf(entityIdCol to (42 as Any?), Users.name to ("n" as Any?)))
        // Prime both views: entityId occupies the primary slot, raw spills to overflow.
        row[entityIdCol]
        row[rawIdCol]
    }

    /** Reads the EntityID column (primary array slot) and its raw idColumn (overflow path) — both hits. */
    @Benchmark
    fun readBothViews(bh: Blackhole) {
        bh.consume(row[entityIdCol])
        bh.consume(row[rawIdCol])
    }
}
