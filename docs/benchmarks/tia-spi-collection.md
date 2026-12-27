# TIA SPI vs Serialized Collection Benchmark Report

This report records reproducible JMH measurements comparing the unshaded zero-serialization TIA SPI (`ITiaAgent.collectHitsAndReset`) against stock JaCoCo `IAgent.getExecutionData(true)` for issue #45 (parent #9).

## Objective Status (Non-Blocking)

The roadmap records a 5-20x collection speedup objective for the TIA SPI path. This objective does not block a merge.

- **Measured speedup vs `IAgent.getExecutionData(true)` (raw `.exec` byte output, 20,000 loaded classes, 32 probes/class)**: `1.98x` to `2.69x` across `0` to `10,000` hit classes (`2.13x` at 20 hit classes / `0.1%`, `2.39x` at 200 hit classes / `1.0%`, `2.21x` at 2,000 hit classes / `10.0%`).
- **Measured speedup vs `IAgent.getExecutionData(true)` + `ExecutionDataReader` (apples-to-apples test-boundary delivery, 20,000 loaded classes, 32 probes/class)**: `2.24x` to `3.68x` across `0` to `10,000` hit classes (`2.24x` at `0.1%`, `2.53x` at `1.0%`, `3.12x` at `10.0%`, `3.68x` at `50.0%`).
- **Measured allocation reduction (32 probes/class)**:
  - Sparse boundaries (`0` to `20` hit classes / `0.0%` to `0.1%`): `96.19%` to `99.74%` (`26.22x` to `392.02x` fewer bytes) vs raw `getExecutionData(true)`, and `96.28%` to `99.75%` (`26.86x` to `393.27x` fewer bytes) vs `getExecutionData(true)` + decode.
  - Moderate to dense boundaries (`200` to `10,000` hit classes / `1.0%` to `50.0%`): `0.93%` to `71.86%` vs raw `getExecutionData(true)`, and `38.17%` to `76.01%` (`1.62x` to `4.17x` fewer bytes) vs `getExecutionData(true)` + decode.
- **Zero `.exec` encoding or decoding**: Verified both by an isolated blocking `ClassLoader` unit test (with a negative control on `IAgent.getExecutionData(true)`) and by JVM `-Xlog:class+load=info` inspection against `benchmarks.jar`. Zero `.exec` codec classes (`ExecutionDataWriter`, `ExecutionDataReader`, `CompactDataOutput`, `CompactDataInput`) are loaded or invoked on the SPI path.

### Why Speedup Currently Measures ~2.0x to 3.7x Instead of 5-20x

Two structural costs bound the current speedup in `-Ptia-fork` mode:

1. **Shared `O(N_loaded)` scan floor at sparse hit densities**: Both `IAgent.getExecutionData(true)` and `ITiaAgent.collectHitsAndReset` scan every registered `ExecutionData` entry in `ExecutionDataStore` (`20,000` classes). Because `-Ptia-fork` enables `ProbeScannerJava21` (`Arrays.mismatch`) inside `ExecutionData.hasHits()`, both stock and SPI share the same vectorized scan floor (`87.5 us` at 32 probes/class; `178.2 us` at 128 probes/class). Eliminating the `20,000`-element `ArrayList` copy (`160 KB`) and `20,000` cold `Arrays.fill` writes removes `~148 us` (`~63%` of stock time at 32 probes/class) and `99.7%` of allocations at zero hits, producing a `2.69x` to `2.73x` speedup.
2. **Per-hit-class defensive copies and wrapper allocations at dense hit densities**: For each hit class, the SPI path currently clones the `boolean[]` probe array three times: once in `ExecutionData.copyAndResetIfHit()`, once in `new TiaClassHits(...)`, and once in `TiaClassHits.getProbes()` during `TiaEvidenceSnapshot.accept(listener)`. It also allocates `ExecutionData`, `TiaClassHits`, `TiaClassLayoutProvenance`, boxed `Long` map keys for `RuntimeData.getProbeLayout(long)`, and intermediate lists. At `32` probes/class (`48 B` per array), this costs `~289 B/hit class`. At `128` probes/class (`144 B` per array), the three array clones add `3 * 96 B = 288 B/hit class` (`~577 B/hit class` total), which exceeds raw bit-packed `.exec` byte output at `2,000` hit classes (`1,154 KB` SPI vs `843 KB` raw `.exec`, while still saving `16.74%` vs `getExecutionData(true)` + decode and running `2.27x` to `3.21x` faster).

## Toolchain and Host

- **Hardware**: Apple M4 Max (`16` cores, `64 GiB` RAM, `aarch64`)
- **OS**: macOS `26.5.2` (build `25F84`, `Darwin 25.5.0`)
- **Benchmark JVM**: OpenJDK `21.0.11+10-LTS` (Eclipse Temurin, OpenJDK 64-Bit Server VM, mixed mode, sharing)
- **Build JVM**: Oracle GraalVM `25.0.5.0.3+1-LTS`
- **Build / Harness**: Maven `3.10.2` (`./mvnw`), JMH `1.37`, JaCoCo `0.8.17-SNAPSHOT` (`-Ptia-fork`, base commit `e01a84f8b25eb1757b11df51a222048f7272d0bd`)

## Workload

`TiaSpiCollectionBenchmark` exercises an isolated `Agent` instance (via `BenchmarkAgentFactory.createIsolatedAgent`, using `OutputMode.none`, `dumponexit=false`, and `jmx=false`) exposing both `IAgent` and `ITiaAgent` over the same `RuntimeData` store:

- **Loaded classes (`classCount`)**: `20,000` classes registered with deterministic class IDs (`0x9E3779B97F4A7C15L * (i + 1)`), package-qualified VM names (`org/jacoco/benchmark/loaded/pkg<i/100>/LoadedClass<i>`), and recorded v1 SHA-256 `ProbeLayoutInfo` provenance records so `TiaAgent` exercises full provenance lookup on every hit class.
- **Probes per class (`probesPerClass`)**: `32` (primary matrix, matching `RuntimeCollectionBenchmark` and the `25.2` to `30.7` mean probes/class in the `org.jacoco.core` corpus) and `128` (supplementary larger-class sweep).
- **Hit class counts (`hitClassCount`)**:
  - `0` (`0.0%`): zero-hit test boundary across `20,000` loaded classes.
  - `20` (`0.1%`): sparse unit test (many loaded classes with few hits).
  - `200` (`1.0%`): typical unit or slice test.
  - `2,000` (`10.0%`): broad integration test.
  - `10,000` (`50.0%`): dense full-stack test.
- **Intra-class probe hit density (`probeHitPercent`)**: `25%` default (`8` of `32` probes marked per hit class), plus supplementary `5%` (`2` of `32`) and `75%` (`24` of `32`) checks at `200` hit classes. Hits are re-marked with zero allocations in `@Setup(Level.Invocation)` before each reset collection.
- **Paths compared**:
  - `stockAgentGetExecutionData`: Calls `IAgent.getExecutionData(true)` (serializes hit classes to `.exec` `byte[]` and resets all `20,000` classes).
  - `stockAgentGetExecutionDataAndDecode`: Calls `IAgent.getExecutionData(true)` and decodes the `.exec` bytes via `ExecutionDataReader` into `ISessionInfoVisitor` and `IExecutionDataVisitor` callbacks, matching the structured per-class delivery of the SPI listener.
  - `tiaSpiCollectHitsAndReset`: Calls `ITiaAgent.collectHitsAndReset(request, listener)` with a quiescent `INVOCATION`-scoped `TiaCollectionRequest`, delivering detached owned `boolean[]` arrays, `TiaEvidenceMetadata`, and `TiaClassLayoutProvenance` outside the store lock and acknowledging snapshot delivery.
- **Parity check**: `TiaSpiCollectionBenchmarkTest` asserts bit-for-bit equality of delivered `(classId, className, boolean[] probes)` sets, session ID, available layout provenance, drained `pendingSnapshots`, and full probe reset across both paths.

## Run Settings

Build and verify the `-Ptia-fork` benchmark uber-JAR:

```bash
./mvnw -V -B -e clean verify -Ptia-fork \
  -pl org.jacoco.benchmarks -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

Run JMH suites (`Mode.AverageTime`, `TimeUnit.MICROSECONDS`, `3` warmup iterations of `500 ms`, `5` measurement iterations of `500 ms`, `3` forks = `15` samples per configuration, `99.9%` confidence intervals, `-prof gc`, fail-on-error):

```bash
# Suite 1: Primary matrix (20,000 classes, 32 probes/class, 25% probe hit density)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.TiaSpiCollectionBenchmark\.(stockAgentGetExecutionData|stockAgentGetExecutionDataAndDecode|tiaSpiCollectHitsAndReset)' \
  -p classCount=20000 -p probesPerClass=32 -p hitClassCount=0,20,200,2000,10000 -p probeHitPercent=25 \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Suite 2: Larger probe arrays (20,000 classes, 128 probes/class, 25% probe hit density)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.TiaSpiCollectionBenchmark\.(stockAgentGetExecutionData|stockAgentGetExecutionDataAndDecode|tiaSpiCollectHitsAndReset)' \
  -p classCount=20000 -p probesPerClass=128 -p hitClassCount=0,20,200,2000 -p probeHitPercent=25 \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Suite 3: Intra-class probe hit density sensitivity (20,000 classes, 32 probes/class, 200 hit classes)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.TiaSpiCollectionBenchmark\.(stockAgentGetExecutionData|stockAgentGetExecutionDataAndDecode|tiaSpiCollectHitsAndReset)' \
  -p classCount=20000 -p probesPerClass=32 -p hitClassCount=200 -p probeHitPercent=5,75 \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true
```

## Results

### 1. Primary Matrix (`20,000` Loaded Classes, `32` Probes/Class, `25%` Probe Hit Density)

| Hit Classes | Hit Ratio | Mode | Time (us/op) | 99.9% CI | Speedup vs Raw | Speedup vs Raw+Decode | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc Reduction vs Raw | Alloc Reduction vs Raw+Decode |
|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `0` | `0.0%` | Stock `getExecutionData(true)` | `235.485` | `± 24.118` | `1.00x` | `1.01x` | `160,413 B/op` | `± 8` | `0.00%` | `0.32%` |
| `0` | `0.0%` | Stock `getExecutionData(true)` + decode | `238.580` | `± 25.297` | `0.99x` | `1.00x` | `160,925 B/op` | `± 25` | `-0.32%` | `0.00%` |
| `0` | `0.0%` | TIA SPI `collectHitsAndReset` | `87.521` | `± 3.058` | `2.69x` | `2.73x` | `409 B/op` | `± 0` | `99.74%` (`392.02x`) | `99.75%` (`393.27x`) |
| `20` | `0.1%` | Stock `getExecutionData(true)` | `225.513` | `± 15.808` | `1.00x` | `1.05x` | `165,772 B/op` | `± 2` | `0.00%` | `2.38%` |
| `20` | `0.1%` | Stock `getExecutionData(true)` + decode | `237.152` | `± 24.747` | `0.95x` | `1.00x` | `169,811 B/op` | `± 25` | `-2.44%` | `0.00%` |
| `20` | `0.1%` | TIA SPI `collectHitsAndReset` | `105.773` | `± 4.488` | `2.13x` | `2.24x` | `6,321 B/op` | `± 33` | `96.19%` (`26.22x`) | `96.28%` (`26.86x`) |
| `200` | `1.0%` | Stock `getExecutionData(true)` | `260.818` | `± 49.120` | `1.00x` | `1.06x` | `206,373 B/op` | `± 7` | `0.00%` | `14.72%` |
| `200` | `1.0%` | Stock `getExecutionData(true)` + decode | `275.612` | `± 11.684` | `0.95x` | `1.00x` | `241,990 B/op` | `± 8` | `-17.26%` | `0.00%` |
| `200` | `1.0%` | TIA SPI `collectHitsAndReset` | `108.949` | `± 3.063` | `2.39x` | `2.53x` | `58,066 B/op` | `± 0` | `71.86%` (`3.55x`) | `76.01%` (`4.17x`) |
| `2,000` | `10.0%` | Stock `getExecutionData(true)` | `413.649` | `± 22.111` | `1.00x` | `1.41x` | `816,576 B/op` | `± 14` | `0.00%` | `30.11%` |
| `2,000` | `10.0%` | Stock `getExecutionData(true)` + decode | `584.083` | `± 27.903` | `0.71x` | `1.00x` | `1,168,293 B/op` | `± 9` | `-43.07%` | `0.00%` |
| `2,000` | `10.0%` | TIA SPI `collectHitsAndReset` | `186.948` | `± 7.381` | `2.21x` | `3.12x` | `578,171 B/op` | `± 0` | `29.20%` (`1.41x`) | `50.51%` (`2.02x`) |
| `10,000` | `50.0%` | Stock `getExecutionData(true)` | `1,032.091` | `± 59.671` | `1.00x` | `1.86x` | `2,916,663 B/op` | `± 1` | `0.00%` | `37.59%` |
| `10,000` | `50.0%` | Stock `getExecutionData(true)` + decode | `1,920.135` | `± 52.729` | `0.54x` | `1.00x` | `4,673,171 B/op` | `± 1` | `-60.22%` | `0.00%` |
| `10,000` | `50.0%` | TIA SPI `collectHitsAndReset` | `522.002` | `± 21.302` | `1.98x` | `3.68x` | `2,889,639 B/op` | `± 27` | `0.93%` (`1.01x`) | `38.17%` (`1.62x`) |

### 2. Larger Probe Arrays (`20,000` Loaded Classes, `128` Probes/Class, `25%` Probe Hit Density)

| Hit Classes | Hit Ratio | Mode | Time (us/op) | 99.9% CI | Speedup vs Raw | Speedup vs Raw+Decode | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc Reduction vs Raw | Alloc Reduction vs Raw+Decode |
|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `0` | `0.0%` | Stock `getExecutionData(true)` | `318.748` | `± 19.120` | `1.00x` | `1.02x` | `160,424 B/op` | `± 21` | `0.00%` | `0.31%` |
| `0` | `0.0%` | Stock `getExecutionData(true)` + decode | `326.526` | `± 14.889` | `0.98x` | `1.00x` | `160,916 B/op` | `± 16` | `-0.31%` | `0.00%` |
| `0` | `0.0%` | TIA SPI `collectHitsAndReset` | `178.176` | `± 5.168` | `1.79x` | `1.83x` | `410 B/op` | `± 0` | `99.74%` (`390.86x`) | `99.74%` (`392.06x`) |
| `20` | `0.1%` | Stock `getExecutionData(true)` | `326.618` | `± 20.657` | `1.00x` | `1.04x` | `166,043 B/op` | `± 14` | `0.00%` | `3.45%` |
| `20` | `0.1%` | Stock `getExecutionData(true)` + decode | `340.913` | `± 18.745` | `0.96x` | `1.00x` | `171,976 B/op` | `± 20` | `-3.57%` | `0.00%` |
| `20` | `0.1%` | TIA SPI `collectHitsAndReset` | `186.633` | `± 7.901` | `1.75x` | `1.83x` | `12,059 B/op` | `± 25` | `92.74%` (`13.77x`) | `92.99%` (`14.26x`) |
| `200` | `1.0%` | Stock `getExecutionData(true)` | `362.037` | `± 21.680` | `1.00x` | `1.07x` | `208,979 B/op` | `± 13` | `0.00%` | `20.78%` |
| `200` | `1.0%` | Stock `getExecutionData(true)` + decode | `385.612` | `± 16.714` | `0.94x` | `1.00x` | `263,803 B/op` | `± 17` | `-26.23%` | `0.00%` |
| `200` | `1.0%` | TIA SPI `collectHitsAndReset` | `203.836` | `± 12.351` | `1.78x` | `1.89x` | `115,667 B/op` | `± 0` | `44.65%` (`1.81x`) | `56.15%` (`2.28x`) |
| `2,000` | `10.0%` | Stock `getExecutionData(true)` | `596.064` | `± 19.325` | `1.00x` | `1.41x` | `842,593 B/op` | `± 14` | `0.00%` | `39.22%` |
| `2,000` | `10.0%` | Stock `getExecutionData(true)` + decode | `842.952` | `± 14.668` | `0.71x` | `1.00x` | `1,386,300 B/op` | `± 0` | `-64.53%` | `0.00%` |
| `2,000` | `10.0%` | TIA SPI `collectHitsAndReset` | `262.763` | `± 6.343` | `2.27x` | `3.21x` | `1,154,183 B/op` | `± 24` | `-36.98%` (`0.73x`) | `16.74%` (`1.20x`) |

### 3. Intra-Class Probe Hit Density Sensitivity (`20,000` Classes, `32` Probes/Class, `200` Hit Classes)

| Probe Hit Density | Stock Raw (us/op) | Stock Raw+Decode (us/op) | TIA SPI (us/op) | Speedup vs Raw | Speedup vs Raw+Decode | Stock Raw Alloc (B/op) | Stock Raw+Decode Alloc (B/op) | TIA SPI Alloc (B/op) | Alloc Reduction vs Raw+Decode |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `5%` (`2/32`) | `247.329 ± 19.117` | `266.742 ± 15.344` | `116.861 ± 14.819` | `2.12x` | `2.28x` | `206,372` | `241,991` | `58,082` | `76.00%` (`4.17x`) |
| `25%` (`8/32`) | `260.818 ± 49.120` | `275.612 ± 11.684` | `108.949 ± 3.063` | `2.39x` | `2.53x` | `206,373` | `241,990` | `58,066` | `76.01%` (`4.17x`) |
| `75%` (`24/32`) | `238.213 ± 17.796` | `270.114 ± 14.680` | `108.144 ± 2.720` | `2.20x` | `2.50x` | `206,372` | `241,992` | `58,082` | `76.00%` (`4.17x`) |

Both paths remain nearly invariant to intra-class probe hit density because `ExecutionDataWriter.writeBooleanArray` bit-packs all probes regardless of popcount and the SPI path copies the full hit-bearing `boolean[]` once `hasHits()` returns `true`.

## Verification of Zero `.exec` Encoding or Decoding on the SPI Path

`TiaSpiZeroExecVerification` verifies zero `.exec` encoding or decoding in two independent ways:

1. **Blocking `ClassLoader` unit test (`TiaSpiCollectionBenchmarkTest.spi_path_performs_zero_exec_encoding_or_decoding`)**: Loads all `org.jacoco.*` classes inside an isolated parent-last `ClassLoader` that throws `AssertionError` if any of `org.jacoco.core.data.ExecutionDataWriter`, `org.jacoco.core.data.ExecutionDataReader`, `org.jacoco.core.internal.data.CompactDataOutput`, or `org.jacoco.core.internal.data.CompactDataInput` is requested. The SPI collection path completes, delivers all `20/20` hit classes with valid layout provenance, and resets live probes with zero `.exec` codec classes loaded. A negative control inside the same `ClassLoader` invokes `IAgent.getExecutionData(true)` and fails immediately when attempting to load `org.jacoco.core.data.ExecutionDataWriter`.
2. **Reproducible JVM `-Xlog:class+load=info` check against `benchmarks.jar`**:

```bash
# Isolated blocking-ClassLoader check + negative control
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.TiaSpiZeroExecVerification --mode=isolated

# JVM class-load trace on the SPI path (0 .exec codec classes loaded)
java -Xlog:class+load=info -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.TiaSpiZeroExecVerification --mode=spi 2>&1 \
  | grep -E "SPI_MODE_OK|ExecutionDataWriter|ExecutionDataReader|CompactDataOutput|CompactDataInput|ProbeScanner"

# JVM class-load trace on the stock path (all 4 .exec codec classes loaded)
java -Xlog:class+load=info -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.TiaSpiZeroExecVerification --mode=stock 2>&1 \
  | grep -E "STOCK_MODE_OK|ExecutionDataWriter|ExecutionDataReader|CompactDataOutput|CompactDataInput|ProbeScanner"
```

Observed output on Temurin `21.0.11+10-LTS`:

```text
# --mode=isolated
SPI path delivered 20/20 hit classes across 2000 loaded classes with 0 .exec codec classes loaded (blocked negative control: Forbidden .exec codec class loaded on SPI path: org.jacoco.core.data.ExecutionDataWriter)

# --mode=spi (-Xlog:class+load=info filtered)
[0.041s][info][class,load] org.jacoco.core.data.ProbeScanner source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
[0.041s][info][class,load] org.jacoco.core.data.ProbeScannerJava21 source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
SPI_MODE_OK delivered=20

# --mode=stock (-Xlog:class+load=info filtered)
[0.041s][info][class,load] org.jacoco.core.data.ExecutionDataWriter source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
[0.042s][info][class,load] org.jacoco.core.internal.data.CompactDataOutput source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
[0.043s][info][class,load] org.jacoco.core.data.ProbeScanner source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
[0.043s][info][class,load] org.jacoco.core.data.ProbeScannerJava21 source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
[0.044s][info][class,load] org.jacoco.core.data.ExecutionDataReader source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
[0.044s][info][class,load] org.jacoco.core.internal.data.CompactDataInput source: file:.../org.jacoco.benchmarks/target/benchmarks.jar
STOCK_MODE_OK decoded=20
```
