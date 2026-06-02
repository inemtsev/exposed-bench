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

> **Note:** these two go through a real Postgres round-trip, so JDBC driver buffers dominate
> `gc.alloc.rate.norm` and the few-bytes-per-read cache difference is buried. Use the DB-free
> microbenchmark below to measure the cache change in isolation.

#### ResultRowCacheBenchmark / ResultRowEntityIdViewBenchmark (DB-free)

These build rows directly via `ResultRow.createAndFillValues` — no transaction, no socket — so
`gc.alloc.rate.norm` reflects the `ResultRow` value cache alone. `ResultRowCacheBenchmark` is
parameterized over the axes that decide whether the cache design wins:

- `rowWidth` {2, 32} — columns present in the row (sizes the cache structure)
- `coverage` {ONE, ALL} — read one column vs every present column (completeness)
- `readsPerCol` {1, 10} — single pass vs repeated re-reads

with two methods: `buildAndRead` (row construction + first-read miss) and `readHits` (pure cache
hits on a prebuilt row). `ResultRowEntityIdViewBenchmark.readBothViews` exercises the EntityID /
raw-`idColumn` dual-view overflow path.

Benchmarks: `buildAndRead`, `readHits`, `readBothViews`

##### A/B result: two-array cache vs LinkedHashMap

Measured branch (`1.3.0-cachearray`, two-array cache) vs baseline (`1.3.0-main`, old
`LinkedHashMap`), same machine, `gc.alloc.rate.norm` in **bytes/op** (lower is better). Both sides
published to mavenLocal with `publishToMavenLocal -Pversion=...` and run via
`-PexposedVersion=… -PjmhInclude="ResultRow(Cache|EntityId)"`.

**`readHits` — cache-hit path:**

| coverage | reads/col | width | main B/op | branch B/op |
|----------|-----------|-------|-----------|-------------|
| ONE      | 1         | any   | 24        | **0**       |
| ONE      | 10        | any   | 240       | **0**       |
| ALL      | 1         | 32    | 768       | **0**       |
| ALL      | 10        | 32    | 7680      | **0**       |

The old cache allocates exactly one `kotlin.Pair` (24 B) on **every** read — re-reads included —
scaling linearly with reads × columns. The two-array cache is flat zero on hits.

**`buildAndRead` — construction + first-read miss:**

| coverage | reads/col | width | main B/op | branch B/op | Δ      |
|----------|-----------|-------|-----------|-------------|--------|
| ALL      | 1         | 32    | 4288      | 1984        | −2304  |
| ALL      | 10        | 32    | 11200     | 1984        | −9216  |
| ALL      | 1         | 2     | 480       | 304         | −176   |
| ONE      | 10        | 32    | 2072      | 1984        | −88    |
| ONE      | 1         | 32    | 1888      | **1984**    | **+96** |

The branch is flat across re-reads (1984 at 1 and 10 reads) while the baseline grows. The **only**
regression is a wide row read very sparsely on a single pass (ONE/32/1: +96 B/op): the arrays are
allocated eagerly at `rowWidth` regardless of how many columns are read. It flips back to a win as
soon as the row is re-read or more columns are touched.

**`readBothViews` — EntityID dual-view:** main 48 B/op → branch **24 B/op**. The `id` (primary
slot) is now zero-allocation; only the raw-id view spills a single `Pair` to overflow, versus two
`Pair`s before.

#### ResultRowSharedTypesBenchmark — sharing the column-type array across rows

A follow-up optimization shares the per-slot column-type array across every row of a result set
(it is row-invariant), so the bulk query iterators build it once instead of once per row. Only
`cacheData` stays per-row. `createSharedTypes` exercises this path; `createPerRowTypes` is the
pre-optimization baseline (the unchanged 2-arg `create`, still used by single-row/DAO paths).

The full picture against the original `main` baseline is a **two-stage arc**. The two stages come
from different benchmarks (the shared-types factory does not exist on `main`, and the value-map
`buildAndRead` path uses the per-row fallback), so each stage is its own A/B — **do not chain the
absolute numbers across stages**.

**Stage 1 — `main` (LinkedHashMap) → two-array design.** Build a row + read every column once
(`ResultRowCacheBenchmark.buildAndRead`, ALL/1), `gc.alloc.rate.norm` B/op:

| row width | main (LinkedHashMap) | two-array design | Δ |
|-----------|----------------------|------------------|----------------|
| 2         | 480                  | 304              | −176 (−37%)    |
| 32        | 4288                 | 1984             | −2304 (−54%)   |

Plus the read-path win this enabled: re-reads dropped from 24 B/read to 0 (see `readHits` above).

**Stage 2 — two-array per-row → shared types.** Construct one row via the iterator path
(`ResultRowSharedTypesBenchmark`), `gc.alloc.rate.norm` B/op:

| row width | per-row type array | shared type array | Δ |
|-----------|--------------------|-------------------|--------------|
| 2         | 136                | 112               | −24 (−18%)   |
| 32        | 496                | 352               | −144 (−29%)  |

Option A is incremental on top of the Stage-1 design: it removes one `IColumnType[rowWidth]` array
per row (24 B at width 2, 144 B at width 32 — matching the array's size exactly) while keeping the
zero-per-read-allocation behavior. The dominant win is Stage 1; the shared-type array adds a
smaller, construction-only saving concentrated in high-volume DSL query iteration. Stage 2 is
DB-free (stub `RowApi`), so it isolates the structural saving — in a real query the JDBC driver
allocates far more per row, making the end-to-end relative reduction smaller.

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
    // Narrow with -PjmhInclude=ResultRowCache to run one class without editing this file.
    includes.add((findProperty("jmhInclude") as String?)?.let { ".*$it.*" } ?: ".*Benchmark.*")
    fork.set(1)              // forks per benchmark
    warmupIterations.set(2)  // warmup rounds
    iterations.set(3)        // measurement rounds
    warmup.set("1s")         // wall time per warmup iteration
    timeOnIteration.set("1s") // wall time per measurement iteration
    benchmarkMode.addAll(listOf("Throughput", "AverageTime"))
    profilers.add("gc")      // allocation rate (gc.alloc.rate.norm) in every result
}
```

Iterations and per-iteration time are trimmed so the parameter matrix runs in a few minutes; bump
them to `3`/`5` at the JMH default 10 s for publication-grade numbers.

The Exposed version is overridable for branch-vs-main A/B comparisons:

```bash
# publish each side from the Exposed repo, then point the bench at it
./gradlew :exposed-core:publishToMavenLocal :exposed-dao:publishToMavenLocal \
    :exposed-jdbc:publishToMavenLocal -Pversion=1.3.0-cachearray   # on the branch
./gradlew jmh -PexposedVersion=1.3.0-cachearray -PjmhInclude="ResultRow(Cache|EntityId)"
```

`mavenLocal()` is listed first in `repositories` so a locally published build wins over Central.
The default `exposedVersion` (`1.3.0-cachearray`) resolves only from mavenLocal, so a fresh clone
needs a `publishToMavenLocal` first (or override `-PexposedVersion` to a released version).

## Database connection

Benchmarks connect to `jdbc:postgresql://localhost:5433/exposed_bench` (user `bench`, password `bench123`) — the isolated Postgres started by `docker-compose up -d`, which maps host port **5433** to the container's 5432. Host port 5432 is deliberately avoided so the bench never collides with (or runs against) another local Postgres instance.

Connection settings can be overridden via environment variables — handy for pointing at a different host/port without editing code:

| Variable | Default |
|----------|---------|
| `EXPOSED_BENCH_JDBC_URL` | `jdbc:postgresql://localhost:5433/exposed_bench` |
| `EXPOSED_BENCH_DB_USER` | `bench` |
| `EXPOSED_BENCH_DB_PASSWORD` | `bench123` |

All benchmarks share a HikariCP pool of 2 connections (8 for the concurrency benchmark). The schema is created automatically in @Setup.
