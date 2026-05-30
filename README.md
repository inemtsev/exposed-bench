# exposed-bench

JMH benchmarks for five performance issues in [JetBrains Exposed](https://github.com/JetBrains/Exposed) ORM.

## Prerequisites

| Tool | Version |
|------|---------|
| JDK | 21 |
| Docker + Compose | any recent version |
| Gradle | provided via wrapper |

## Quick start

```bash
# 1. Start Postgres
docker-compose up -d

# 2. Run all benchmarks (takes ~10–15 minutes)
./gradlew jmh

# Results land in:
#   build/results/jmh/results.txt
```

To compile without running:

```bash
./gradlew jmhCompileGeneratedClasses
```

To run a single benchmark class, edit the `includes` regex in `build.gradle.kts` and re-run `./gradlew jmh`. The `me.champeau.jmh` plugin drives includes from the build script's `jmh { }` block — there is no working `-Pjmh.includes=...` command-line override:

```kotlin
jmh {
    includes.add(".*ResultRowBenchmark.*")  // narrow to one class, then ./gradlew jmh
}
```

## What each benchmark measures

### Issue 1 — ResultRowBenchmark / ResultRow5kBenchmark

ResultRow allocates a HashMap to cache column values on each row fetched from the JDBC ResultSet. At 100 or 5 000 rows per query this creates continuous GC pressure proportional to rows × columns.

Benchmarks: `fetch100Rows`, `fetch5000Rows`
Mode: Throughput + AverageTime

### Issue 2 — TransactionStackBenchmark

Every `transaction { }` call pushes a new entry onto a ThreadLocal stack and pops it on exit. The benchmark exposes this overhead in three modes:
- single-threaded (push/pop only)
- 8 concurrent threads (ThreadLocal write-back pressure)
- 16 parallel coroutines on Dispatchers.IO (models a Ktor request handler)

Benchmarks: `singleThreadedTransactionPushPop`, `concurrentTransactionThroughput`, `coroutineConcurrentTransactions`

### Issue 3 — EntityCacheBenchmark

The DAO layer's EntityCache uses a LinkedHashMap<EntityID, Entity> per entity class. Lookups box the primitive key into EntityID before hashing, adding per-lookup allocation.

Benchmarks: `entityStoreLookup100`, `entityStoreLookup5000`

### Issue 4 — BatchInsertBenchmark

BatchInsertStatement allocates one HashMap<Column, Any?> per row before writing to the JDBC PreparedStatement. For batches of 100 or 5 000 rows this produces N map allocations and N value-boxing operations per column.

Benchmarks: `batchInsert100`, `batchInsert5000`

### Issue 5 — QueryBuilderBenchmark

Every call to prepareSQL() allocates a fresh QueryBuilder (new StringBuilder + MutableList) to assemble the SQL string. Applications that rebuild the same DSL query on every request generate continuous short-lived garbage.

Note the measurement contexts differ:
- buildSimpleSelect / build100Selects build SQL via the Exposed DSL, which calls prepareSQL. That needs a current transaction for dialect resolution, so these run inside transaction(db) and **include transaction overhead** (connection acquire + BEGIN/COMMIT). No query is executed — there is no result-set round-trip, but the transaction lifecycle is part of the measured cost.
- rawQueryBuilderAllocation is **raw SQL building only**: it appends to a QueryBuilder outside any transaction, isolating pure StringBuilder allocation cost with zero transaction/DB overhead.

Benchmarks: `buildSimpleSelect`, `build100Selects`, `rawQueryBuilderAllocation`

## Expected output

Running `./gradlew jmh` writes results to `build/results/jmh/results.txt`. Each benchmark produces three rows — throughput, average time, and allocation rate:

```
Benchmark                                                Mode  Cnt      Score     Error  Units
ResultRowBenchmark.fetch100Rows                         thrpt    5    312.451 ±  14.22  ops/s
ResultRowBenchmark.fetch100Rows                          avgt    5      3.201 ±   0.12  ms/op
ResultRowBenchmark.fetch100Rows                 gc.alloc.rate.norm    5  65536.000 ± 128.00  B/op
```

- **thrpt (Throughput)**: higher is better — operations per second.
- **avgt (AverageTime)**: lower is better — time per operation (JMH picks the most natural unit).
- **gc.alloc.rate.norm**: bytes allocated per operation. Lower is better. This is the key metric for the five issues this project targets — each hotspot is an unnecessary allocation, and gc.alloc.rate.norm quantifies exactly how much memory each operation wastes.
- **Score ± Error**: JMH 95% confidence interval. If error exceeds ~10% of the score the measurement is noisy; consider increasing `fork` or `iterations` in `build.gradle.kts`.

The gc profiler is enabled by default (`profilers.add("gc")` in `build.gradle.kts`), so allocation-rate rows appear in every run — no extra flags needed.

## How to interpret gc profiler output

`gc.alloc.rate.norm` reports **bytes per operation** (B/op). This is the total heap allocation JMH observed during one benchmark invocation, divided by the number of operations.

To estimate per-row allocation, divide by the row count. For example, if `ResultRow5kBenchmark.fetch5000Rows` shows 1 280 000 B/op, then each row allocates roughly 256 B — mostly the HashMap inside ResultRow.

When comparing a before/after fix, look at the **relative reduction** in gc.alloc.rate.norm, not the absolute number. A fix that drops allocation from 1 280 000 B/op to 320 000 B/op is a 75% improvement regardless of the hardware you ran on.

## Results vary by hardware

Absolute numbers (ops/s, ms/op, B/op) depend on CPU, memory, disk, and Docker overhead. Do not treat them as universal baselines. What matters is **relative comparison** — run the same benchmark before and after a code change on the same machine and compare the ratio. A 2× throughput improvement or a 50% allocation reduction is meaningful; an absolute "312 ops/s" number is not.

## Configuration

JMH settings in `build.gradle.kts`:

```kotlin
jmh {
    includes.add(".*Benchmark.*")
    fork.set(1)              // forks per benchmark
    warmupIterations.set(3)  // warmup rounds
    iterations.set(5)        // measurement rounds
    benchmarkMode.addAll(listOf("Throughput", "AverageTime"))
    profilers.add("gc")      // allocation rate (gc.alloc.rate.norm) in every result
}
```

## Database connection

Benchmarks connect to `jdbc:postgresql://localhost:5433/exposed_bench` (user `bench`, password `bench123`) — the isolated Postgres started by `docker-compose up -d`, which maps host port **5433** to the container's 5432. Host port 5432 is deliberately avoided so the bench never collides with (or runs against) another local Postgres instance.

Connection settings can be overridden via environment variables — handy for pointing at a different host/port without editing code:

| Variable | Default |
|----------|---------|
| `EXPOSED_BENCH_JDBC_URL` | `jdbc:postgresql://localhost:5433/exposed_bench` |
| `EXPOSED_BENCH_DB_USER` | `bench` |
| `EXPOSED_BENCH_DB_PASSWORD` | `bench123` |

All benchmarks share a HikariCP pool of 2 connections (8 for the concurrency benchmark). The schema is created automatically in @Setup.
