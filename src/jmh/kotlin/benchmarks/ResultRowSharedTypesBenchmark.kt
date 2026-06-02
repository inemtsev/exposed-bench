package benchmarks

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.InternalApi
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.api.RowApi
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
 * Measures the per-row saving from sharing the column-type array across all rows of a result set.
 *
 * Both benchmarks build one [ResultRow] per op for the same fieldIndex; the only difference is whether
 * the per-slot column-type array is rebuilt for every row (`createPerRowTypes`, the pre-optimization
 * behavior, still used by single-row/DAO paths) or supplied once and reused (`createSharedTypes`, the
 * path the query iterators now take). The delta in `gc.alloc.rate.norm` is exactly the eliminated
 * `IColumnType[rowWidth]` array per row.
 *
 * DB-free: a stub [RowApi] feeds construction so JDBC has no influence on the numbers.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput, Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(1)
@Warmup(iterations = 2)
@Measurement(iterations = 3)
open class ResultRowSharedTypesBenchmark {

    /** 32 integer columns; benchmarks use the first [rowWidth]. */
    object WideTable : Table("micro_shared") {
        val cols: List<Column<Int>> = (0 until 32).map { integer("c$it") }
    }

    /** Stub row returning a constant so construction never touches a database. */
    private object StubRow : RowApi {
        override fun getObject(index: Int): Any? = 1
        override fun getObject(name: String): Any? = 1
        override fun <T> getObject(index: Int, type: Class<T>): T? = null
        override fun <T> getObject(name: String, type: Class<T>): T? = null
        override fun getString(index: Int): String? = "1"
    }

    @Param("2", "32")
    var rowWidth: Int = 0

    private lateinit var fieldIndex: Map<Expression<*>, Int>
    private lateinit var sharedTypes: Array<IColumnType<*>?>

    @OptIn(InternalApi::class)
    @Setup(Level.Trial)
    fun setup() {
        fieldIndex = WideTable.cols.take(rowWidth)
            .withIndex()
            .associate { (index, column) -> (column as Expression<*>) to index }
        sharedTypes = ResultRow.columnTypesOf(fieldIndex)
    }

    /** Pre-optimization: each row rebuilds its own column-type array (allocates `IColumnType[rowWidth]`). */
    @Benchmark
    fun createPerRowTypes(bh: Blackhole) {
        bh.consume(ResultRow.create(StubRow, fieldIndex))
    }

    /** Optimized: the column-type array is built once and shared, so no per-row type array is allocated. */
    @OptIn(InternalApi::class)
    @Benchmark
    fun createSharedTypes(bh: Blackhole) {
        bh.consume(ResultRow.create(StubRow, fieldIndex, sharedTypes))
    }
}
