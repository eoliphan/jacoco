# ProbeMappingCache Repeated Analysis Benchmark Report

This report records reproducible JMH and JOL measurements comparing stock JaCoCo `Analyzer` against `org.jacoco.tia.ProbeMappingCache` for issue #37 (parent #7).

## Objective Status (Non-Blocking)

The roadmap states a 50-200x repeated-analysis speedup objective. This objective does not block a merge.

- **Measured warm reuse speedup (`ProbeMappingCache.resolve` vs stock `Analyzer`)**: `4.40x` to `4.65x` at 25% probe hit density across 100 and 1,000 sessions (`4.00x` to `4.79x` across 5%, 25%, and 75% probe hit densities).
- **Measured allocation reduction (warm reuse)**: `95.03%` to `95.08%` (`20.11x` to `20.31x` fewer allocated bytes per operation) at 25% probe hit density (`91.23%` to `96.76%` across 5% to 75% probe hit densities).
- **Measured memory per cached class**: `2,058.3 B/class` (`2.01 KiB/class`, `0.75x` raw bytecode size) for `EntryProbePolicy.NONE`, and `2,082.1 B/class` (`2.03 KiB/class`, `0.76x` raw bytecode size) for `EntryProbePolicy.SELECTIVE`.
- **Measured break-even point**: `1.64` to `1.70` hits per class (2 sessions touching a given class), or `2.0` sessions at 100% class hit density (`18.8` to `19.2` sessions for eager full-corpus construction at 10% class hit density).

### Why Warm Reuse Currently Measures ~4.5x Instead of 50-200x

Every call to `ProbeMappingCache.resolve(byte[] originalClassBytes, FilterPolicy, ProbeEvidence)` verifies class identity by scanning `originalClassBytes` twice:

1. `CRC64.classId(originalClassBytes)` computes the 64-bit JaCoCo class ID over the full bytecode array (`~2.74 KiB/class` mean).
2. `ClassProbeMapBuilder.sha256(originalClassBytes)` hashes the full bytecode array with SHA-256 to prevent CRC64 alias or collision reuse.

In addition, each session call converts `ExecutionData` (`boolean[] probes`) into `ProbeEvidence` via `ProbeEvidence.from(...)` (boxing hit probe IDs into `List<Integer>`) and constructs immutable `Set<MethodId>` and `Set<Integer>` result sets. Eliminating ASM bytecode parsing and filter execution removes ~95% of allocations and ~78% of CPU time, leaving per-call bytecode hashing and result-set construction as the dominant remaining cost (`~7.2 us/class`, `~2.45 KiB/class`).

## Toolchain and Host

- **Hardware**: Apple M4 Max (16 cores, 64 GiB RAM, `aarch64`)
- **OS**: macOS `26.5.2` (build `25F84`, `Darwin 25.5.0`)
- **Benchmark JVM**: OpenJDK `21.0.11+10-LTS` (Eclipse Temurin, OpenJDK 64-Bit Server VM, mixed mode, sharing)
- **Build JVM**: Oracle GraalVM `25.0.5.0.3+1-LTS` (also verified with Temurin `21.0.11+10-LTS`)
- **Build / Harness**: Maven `3.10.2` (`./mvnw`), JMH `1.37`, JOL `0.17`, JaCoCo `0.8.17-SNAPSHOT` (`-Ptia-fork`, base commit `cdbec9a3665793fb13c7493f09e1a19c313cdbf5`)

## Workload

All benchmarks share `RepeatedAnalysisWorkload` against the self-contained `classpath:org/jacoco/core/` corpus from the shaded `-Ptia-fork` benchmark JAR:

- **Coverable classes**: `177` classes (`standardProbeCount > 0`, excluding module descriptors, `package-info`, and test or benchmark helpers)
- **Raw bytecode size**: `485,236 B` (`2,741.4 B/class` mean)
- **Total probes**: `4,468` standard probes (`EntryProbePolicy.NONE`), or `5,435` total probes (`4,468` standard + `967` selective method-entry probes under `EntryProbePolicy.SELECTIVE`)
- **Sessions**: `100` and `1,000` deterministic sessions (seed `0x5EED1234L`), each carrying an `ExecutionDataStore` and matching `ExecutionData` entries for the hit classes
- **Hit class densities (`hitClassPercent`)**:
  - `10%`: `18` classes per session (`1,800` class analyses for 100 sessions; `18,000` for 1,000 sessions)
  - `100%`: `177` classes per session (`17,700` class analyses for 100 sessions; `177,000` for 1,000 sessions)
- **Probe hit densities (`probeHitPercent`)**: `5%` (sparse), `25%` (medium default, matching issue #20), and `75%` (dense), always marking at least 1 probe per hit class
- **Parity check**: `ProbeMappingCacheBenchmarkTest` verifies 100% exact equality of `hitMethods()` and `hitLines()` between stock `Analyzer` and `ProbeMappingCache` (both warm and cold) across all 177 classes with `0` unavailable results and `0` stock fallbacks

## Run Settings

Build the `-Ptia-fork` benchmark uber-JAR:

```bash
./mvnw -V -B -e clean package -pl org.jacoco.benchmarks -am -Ptia-fork -Djacoco.skip=true -DskipTests
```

Measure retained memory per class (JOL `HotSpotLayouter`, 64-bit model, compressed references and compressed class pointers, 8-byte aligned):

```bash
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.ProbeMappingCacheMemoryReport
```

Run JMH suites (`Mode.AverageTime`, `TimeUnit.MILLISECONDS`, 3 warmup iterations of 500 ms, 5 measurement iterations of 500 ms, 3 forks = 15 samples per configuration, 99.9% confidence intervals, `-prof gc`, fail-on-error):

```bash
# Suite 1: Isolated cache construction (NONE and SELECTIVE)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheConstructionBenchmark\.buildCache' \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Suite 2: Stock vs cached reuse vs cached cold at 100 and 1,000 sessions
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheBenchmark\.(stockRepeatedAnalysis|cachedRepeatedAnalysisReuse|cachedRepeatedAnalysisCold)' \
  -p sessionCount=100,1000 -p hitClassPercent=10,100 -p probeHitPercent=25 -p entryProbePolicy=NONE \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Suite 3: Representative probe hit densities (5% sparse and 75% dense at 100 sessions)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheBenchmark\.(stockRepeatedAnalysis|cachedRepeatedAnalysisReuse)' \
  -p sessionCount=100 -p hitClassPercent=10,100 -p probeHitPercent=5,75 -p entryProbePolicy=NONE \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true
```

## Results

### 1. Isolated Cache Construction (177 Classes)

| Policy | Time (ms/op) | 99.9% CI | Time per Class (us) | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc per Class (B) |
|---|---:|---:|---:|---:|---:|---:|
| `NONE` | `8.789` | `± 0.544` | `49.66` | `18,703,118 B/op` | `± 798,503` | `105,667` |
| `SELECTIVE` | `9.543` | `± 0.703` | `53.92` | `19,562,003 B/op` | `± 16,347` | `110,520` |

Adding `EntryProbePolicy.SELECTIVE` (967 tail method-entry probes across 177 classes) adds `+8.6%` to construction time and `+4.6%` to construction allocations.

### 2. Stock vs Cached Repeated Analysis (100 and 1,000 Sessions, `probeHitPercent=25`, `NONE`)

| Sessions | Hit Classes | Analyses / Op | Mode | Time (ms/op) | 99.9% CI | Time / Class (us) | Speedup vs Stock | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc Reduction |
|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|
| `100` | `10%` (18/sess) | `1,800` | Stock `Analyzer` | `59.622` | `± 1.326` | `33.12` | `1.00x` | `89,421,242 B/op` | `± 375,370` | `0.00%` |
| `100` | `10%` (18/sess) | `1,800` | Cached reuse (warm) | `12.826` | `± 0.336` | `7.13` | `4.65x` | `4,403,662 B/op` | `± 5` | `95.08%` (`20.31x`) |
| `100` | `10%` (18/sess) | `1,800` | Cached cold (build + reuse) | `21.370` | `± 0.168` | `11.87` | `2.79x` | `23,749,939 B/op` | `± 266,844` | `73.44%` (`3.77x`) |
| `100` | `100%` (177/sess) | `17,700` | Stock `Analyzer` | `578.421` | `± 6.900` | `32.68` | `1.00x` | `873,363,521 B/op` | `± 48,136` | `0.00%` |
| `100` | `100%` (177/sess) | `17,700` | Cached reuse (warm) | `131.265` | `± 4.297` | `7.42` | `4.41x` | `43,424,703 B/op` | `± 8` | `95.03%` (`20.11x`) |
| `100` | `100%` (177/sess) | `17,700` | Cached cold (build + reuse) | `142.602` | `± 4.850` | `8.06` | `4.06x` | `62,380,494 B/op` | `± 140,936` | `92.86%` (`14.00x`) |
| `1,000` | `10%` (18/sess) | `18,000` | Stock `Analyzer` | `593.213` | `± 11.042` | `32.96` | `1.00x` | `896,895,693 B/op` | `± 6,283,127` | `0.00%` |
| `1,000` | `10%` (18/sess) | `18,000` | Cached reuse (warm) | `134.715` | `± 5.634` | `7.48` | `4.40x` | `44,223,631 B/op` | `± 7` | `95.07%` (`20.28x`) |
| `1,000` | `10%` (18/sess) | `18,000` | Cached cold (build + reuse) | `141.277` | `± 1.500` | `7.85` | `4.20x` | `62,590,354 B/op` | `± 279,631` | `93.02%` (`14.33x`) |
| `1,000` | `100%` (177/sess) | `177,000` | Stock `Analyzer` | `5,696.721` | `± 62.736` | `32.18` | `1.00x` | `8,733,837,381 B/op` | `± 678` | `0.00%` |
| `1,000` | `100%` (177/sess) | `177,000` | Cached reuse (warm) | `1,277.145` | `± 23.523` | `7.22` | `4.46x` | `434,349,376 B/op` | `± 30` | `95.03%` (`20.11x`) |
| `1,000` | `100%` (177/sess) | `177,000` | Cached cold (build + reuse) | `1,310.594` | `± 37.772` | `7.40` | `4.35x` | `447,553,016 B/op` | `± 252,985` | `94.88%` (`19.51x`) |

### 3. Break-Even Point

Using isolated construction (`t_build = 49.66 us/class`, `T_build = 8.789 ms` for all 177 classes) with measured stock (`t_stock`) and warm reuse (`t_reuse`) times:

- **Per-class break-even**: `k* = (t_build - t_reuse) / (t_stock - t_reuse) = 1.64` to `1.70` analyses. A class pays back its build cost on its **2nd analysis** (1 cold build plus 1 cached reuse: `56.9 us` cached vs `65.4 us` stock).
- **Eager full-corpus break-even**:
  - At `100%` hit-class density: `T_build / (T_stock_per_session - T_reuse_per_session) = 2.0` sessions.
  - At `10%` hit-class density: `18.8` to `19.2` sessions if all 177 classes are built upfront.
- **Amortization in cold runs**: Because `ProbeMappingCache` builds lazily on first touch, cold end-to-end speedup rises from `2.79x` at 100 sessions (10% hit classes) to `4.20x` at 1,000 sessions, and from `4.06x` at 100 sessions (100% hit classes) to `4.35x` at 1,000 sessions, closely matching `T_build + T_reuse`.

### 4. Representative Probe Hit Densities (100 Sessions, `NONE`)

| Hit Classes | Probe Hit Density | Stock Time (ms/op) | Warm Reuse Time (ms/op) | Warm Speedup | Stock Alloc (B/op) | Warm Reuse Alloc (B/op) | Alloc Reduction |
|---:|---:|---:|---:|---:|---:|---:|---:|
| `10%` | `5%` (sparse) | `57.168 ± 0.768` | `11.936 ± 0.435` | `4.79x` | `89,467,393` | `2,900,439` | `96.76%` (`30.85x`) |
| `10%` | `25%` (medium) | `59.622 ± 1.326` | `12.826 ± 0.336` | `4.65x` | `89,421,242` | `4,403,662` | `95.08%` (`20.31x`) |
| `10%` | `75%` (dense) | `58.053 ± 1.077` | `13.880 ± 0.302` | `4.18x` | `89,309,784` | `7,688,843` | `91.39%` (`11.62x`) |
| `100%` | `5%` (sparse) | `563.710 ± 13.142` | `118.705 ± 4.829` | `4.75x` | `873,777,414` | `28,400,162` | `96.75%` (`30.77x`) |
| `100%` | `25%` (medium) | `578.421 ± 6.900` | `131.265 ± 4.297` | `4.41x` | `873,363,521` | `43,424,703` | `95.03%` (`20.11x`) |
| `100%` | `75%` (dense) | `579.357 ± 15.633` | `144.798 ± 5.124` | `4.00x` | `873,525,395` | `76,620,607` | `91.23%` (`11.40x`) |

Stock `Analyzer` time and allocation cost remain nearly flat across probe hit densities because every invocation parses the full bytecode and runs all bytecode filters. Cached reuse scales down in both time and allocations as probe hit vectors become sparser.

### 5. Retained Heap Memory per Class (177 Classes, JOL `HotSpotLayouter`)

Measured with OpenJDK JOL `HotSpotLayouter` (`JDK 21, 64-bit model, compressed references, compressed classes, 8-byte aligned`) and cross-checked against live JOL `GraphLayout` (`-Djol.magicFieldOffset=true`, agreeing within `0.04%`):

| Policy | Classes | Total Probes | Empty Cache | Populated Total | Net Entries Retained | Mean Memory / Class | Memory / Probe | Cache / Bytecode Ratio | Single-Entry Marginal (min / p50 / p95 / max) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `NONE` | `177` | `4,468` (4,468 std) | `448 B` | `364,768 B` | `364,320 B` | `2,058.3 B` (`2.01 KiB`) | `81.5 B` | `0.75x` | `1,056 / 1,752 / 4,232 / 7,320 B` |
| `SELECTIVE` | `177` | `5,435` (4,468 std + 967 entry) | `448 B` | `368,984 B` | `368,536 B` | `2,082.1 B` (`2.03 KiB`) | `67.8 B` | `0.76x` | `1,064 / 1,776 / 4,288 / 7,512 B` |

At `~2.0 KiB/class`, caching `20,000` classes retains roughly `40 MiB` of heap memory.
