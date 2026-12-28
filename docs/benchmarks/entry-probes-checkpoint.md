# Entry-Probe Cost and Forked-JVM Checkpoint Report

This report records reproducible Java Microbenchmark Harness (JMH) and forked-JVM throughput measurements for issue #54 (parent #11).
It measures two-pass selective method-entry probe instrumentation (`entryprobes=true`) during class loading, measures `ProbeMappingCache` repeated analysis under `EntryProbePolicy.SELECTIVE` across representative hit densities, and repeats the issue #46 forked-JVM checkpoint (`ForkedJvmThroughputRunner`) with `--entry-probes=true` for side-by-side comparison against [forked-jvm-throughput.md](forked-jvm-throughput.md).

## Gate Status for Issue #12

Issue #12 (Candidate 1 opt-in in-JVM parallel probe isolation) **remains gated**.
This report supplies the second forked-JVM checkpoint evidence required after method-entry probes.
It does not approve, reject, or authorize implementation of #12.
A maintainer must approve #12 explicitly after reviewing the #46 and #54 evidence and after #4, #9, and #11 close.

## Performance Objectives (Non-Blocking)

Performance measurements inform engineering tradeoffs and the human decision on #12.
They are recorded separately from mandatory correctness checks and do not block a merge.

- **Two-pass class-loading instrumentation overhead (JMH, `EntryProbeInstrumentationBenchmark`, 3 warmups + 5 measurement iterations x 3 forks = 15 samples, 99.9% CI, `-prof gc`)**:
  - Pure two-pass selective entry probes (`twoPassEntryProbes`) vs stock single-pass (`stockSinglePass`): `+32.8%` (`1.33x`, `+9.90 us/class`) time and `+28.4%` (`+20,834 B/class`) allocations on `CORE` (`183` classes), and `+33.5%` (`1.33x`, `+7.96 us/class`) time and `+39.2%` (`+29,529 B/class`) allocations on `SYNTHETIC_512` (`512` classes).
  - Full agent transform path (`twoPassEntryProbesWithFingerprint` vs #46 `singlePassWithFingerprint`): `+20.1%` (`+7.52 us/class`) time and `+27.4%` (`+3.81 MiB` total, `+21,817 B/class`) allocations on `CORE`, and `+15.7%` (`+5.09 us/class`) time and `+37.2%` (`+14.93 MiB` total, `+30,567 B/class`) allocations on `SYNTHETIC_512`.
  - Instrumented bytecode size growth vs single-pass: `+0.84%` (`+30 B/class`) on `CORE` (`+21.81%` probes) and `+1.66%` (`+42 B/class`) on `SYNTHETIC_512` (`+20.51%` probes).
- **Repeated analysis with `EntryProbePolicy.SELECTIVE` across representative hit densities (JMH, `ProbeMappingCacheBenchmark`, `183` classes, 99.9% CI, `-prof gc`)**:
  - Cache construction (`ProbeMappingCacheConstructionBenchmark`): `+1.6%` time (`10.302` vs `10.136 ms/op`) and `+1.0%` allocations (`18.91` vs `18.73 MB/op`) for `SELECTIVE` vs `NONE`.
  - Warm reuse at `25%` probe hit density (`100` sessions): `+3.2%` to `+3.9%` time and `+18.3%` to `+18.8%` allocations vs `NONE`, while remaining `4.28x` to `4.45x` faster than stock `Analyzer` with `94.14%` to `94.32%` (`17.07x` to `17.62x`) fewer allocations (`3.70x` to `4.72x` faster and `89.71%` to `96.08%` fewer allocations across `5%`, `25%`, and `75%` probe hit densities).
- **Forked-JVM checkpoint repeat (`--entry-probes=true` vs #46 `--entry-probes=false`, `TIA_SPI`)**:
  - Isolated `512`-class loading (`startup-none`): `+15.07 MiB/fork` (`+26.9%`) allocations, matching the JMH transform allocation delta (`+14.93 MiB/512 classes`) within `1%`. `Load Max` increases by `+10.1 ms` (`+5.6%`) at `1` fork, `+48.1 ms` (`+14.6%`) at `4` forks, and `+202.4 ms` (`+29.1%`) at `8` forks.
  - Heavy integration suite (`integration-heavy`, `240` tests): wall time increases by `+3.1%` (`1` fork), `+2.0%` (`2` forks), `+4.2%` (`4` forks), and `+16.2%` (`8` forks). Peak fork count for `TIA_SPI` shifts from `4` forks (`3,263.5 ms` in #46) to `2` forks (`3,370.5 ms`, `1.14x` vs 1-fork), while `8` forks slows to `4,786.8 ms` (`0.80x` vs 1-fork, `19.79 s` cumulative startup, `2.05 GiB` allocations).
  - Fast unit (`unit-fast`) and moderate service (`service-medium`) suites retain peak `TIA_SPI` throughput at `4` forks (`1,652.4 ms`, `145.24 tests/s`, `1.47x` vs 1-fork) and `2` forks (`2,358.9 ms`, `101.74 tests/s`, `1.19x` vs 1-fork), respectively.

## Mandatory Correctness Checks (Blocking)

All correctness gates run independently of performance objectives and must pass before merge:

1. **ASM bytecode verification and layout determinism (`EntryProbeInstrumentationBenchmarkTest`)**:
   - Every class in `CORE` (`183` classes) and `SYNTHETIC_512` (`512` classes) passes ASM `CheckClassAdapter.verify` after both single-pass (`entryprobes=false`) and two-pass (`entryprobes=true`) instrumentation.
   - Instrumented output is byte-for-byte deterministic and invariant to attaching `IProbeLayoutObserver`.
   - Recorded `ProbeLayoutInfo` metadata matches `EntryProbePolicy.NONE` (`0` entry probes) vs `EntryProbePolicy.SELECTIVE` (`1,028` entry probes on `CORE`; `4,096` entry probes on `SYNTHETIC_512`) with identical `standardProbeCount`.
2. **Repeated-analysis parity under `EntryProbePolicy.SELECTIVE` (`ProbeMappingCacheBenchmarkTest`)**:
   - Across `5%`, `25%`, and `75%` probe hit densities on `CORE`, `ProbeMappingCache` matches stock `Analyzer` exactly on standard `hitMethods()` and `hitLines()`, sets `entryEvidenceAvailable() == true`, records positive `enteredMethods()`, and incurs `0` unavailable results and `0` stock fallbacks.
3. **End-to-end forked-JVM verification under `-Xverify:all` (`ForkedJvmThroughputBenchmarkTest`)**:
   - Both `entryprobes=false` and `entryprobes=true` runs execute under `-Xverify:all` across `2` parallel forked JVMs with packaged shaded `jacocoagent.jar` code-source verification (`TiaRT.class` and `RT.class` loaded strictly from extracted `jacocoagent.jar`).
   - `TiaRT.getAgent().getEntryProbePolicy()` is asserted equal to `SELECTIVE` when `entryprobes=true` (and `NONE` when `entryprobes=false`), every resolved `ClassEvidence` matches `entryEvidenceAvailable() == entryProbes`, `totalEnteredMethods > 0` when `entryprobes=true`, `100%` of invocations are `COMPLETE`, `0` unresolved classes and `0` stock fallbacks occur, and per-test standard `(hitMethods, hitLines)` SHA-256 digests match `STOCK_JACOCO` bit-for-bit across all `60` tests.
4. **Build and CI isolation**:
   - Upstream default mode (`./mvnw -V -B -e clean package -pl org.jacoco.benchmarks -am -Djacoco.skip=true -DskipTests -Dmaven.javadoc.skip=true`) builds cleanly with zero Java 21 leakage into `src/`.
   - Java 21 fork mode (`./mvnw -V -B -e clean verify -Ptia-fork -pl org.jacoco.benchmarks -am -Djacoco.skip=true -Dmaven.javadoc.skip=true`) passes `spotless:check`, EPL-2.0 license header checks, `javap -v` `major version: 65` checks, and all `8` Surefire test suites (`33` tests, `0` failures, `0` errors, `0` skipped).

## Toolchain and Host

- **Hardware**: Apple M4 Max (`16` cores, `64 GiB` RAM, `aarch64`), uncontended during all runs
- **OS**: macOS `26.5.2` (build `25F84`, `Darwin 25.5.0`)
- **Benchmark JVM**: OpenJDK `21.0.11+10-LTS` (Eclipse Temurin, OpenJDK 64-Bit Server VM, mixed mode, sharing)
- **Build JVM**: Oracle GraalVM `25.0.5.0.3+1-LTS`
- **Build / Harness**: Maven `3.10.2` (`./mvnw`), JMH `1.37` (compiler blackholes auto-detected), JaCoCo `0.8.17-SNAPSHOT` (`-Ptia-fork`, base commit `2fb470ba60b4e32b0adbc6087c68af8980dc9b68`), ASM `9.11.1`, JUnit Jupiter `5.13.4`, JUnit Platform Launcher `1.13.4`
- **Agent Artifact**: Packaged shaded `jacocoagent.jar` extracted from `org.jacoco.agent` via `AgentJar.extractTo(...)` and code-source verified in every instrumented child JVM

## Workloads

### 1. Class-Loading Instrumentation (`EntryProbeInstrumentationBenchmark`)

- **`CORE` (`classpath:org/jacoco/core/`)**: `183` coverable production classes (`0` coverable interfaces because Java 1.5 interfaces have no code), `510,944 B` raw bytecode (`2,792.0 B/class`), `4,713` standard probes, `1,028` selective method-entry probes (`+21.81%`), `5,741` total probes.
  - Note: `org.jacoco.core` grew from `177` coverable classes in #37 to `183` coverable classes on `tia/main` after probe-layout and collection classes landed. Both `NONE` and `SELECTIVE` are re-measured on the same `183`-class corpus in this report.
- **`SYNTHETIC_512` (`SyntheticServiceJarBuilder`)**: `512` deterministic Java 21 service classes (`ServiceModule0000` through `ServiceModule0511`), `793,008 B` raw bytecode (`1,548.8 B/class`), `19,968` standard probes, `4,096` selective method-entry probes (`+20.51%`), `24,064` total probes. This corpus matches the synthetic application JAR used by `ForkedJvmThroughputRunner`.
- **Modes compared**:
  - `stockSinglePass`: `Instrumenter` with `entryProbes=false` and no layout observer (stock JaCoCo baseline).
  - `singlePassWithFingerprint`: `Instrumenter` with `entryProbes=false` and `IProbeLayoutObserver` recording `ProbeLayoutInfo` into a fresh `RuntimeData` per invocation (matches `CoverageTransformer` in #46).
  - `twoPassEntryProbes`: `Instrumenter` with `entryProbes=true` and no layout observer (isolates `ProbeCounter` pre-pass + tail entry-probe emission).
  - `twoPassEntryProbesWithFingerprint`: `Instrumenter` with `entryProbes=true` and `IProbeLayoutObserver` recording into a fresh `RuntimeData` per invocation (matches `CoverageTransformer` in #54).

### 2. Repeated Analysis with Entry Probes (`ProbeMappingCacheConstructionBenchmark` and `ProbeMappingCacheBenchmark`)

- **Corpus**: Same `183`-class `CORE` corpus (`4,713` standard probes under `NONE`; `5,741` total probes under `SELECTIVE`).
- **Hit densities**: `10%` (`18` classes/session) and `100%` (`183` classes/session) hit-class densities; `5%` (sparse), `25%` (medium default), and `75%` (dense) probe hit densities applied to both standard and tail entry probes; `100` and `1,000` deterministic sessions (seed `0x5EED1234L`).

### 3. Forked-JVM End-to-End Checkpoint (`ForkedJvmThroughputRunner`)

- Identical workload, `520` active application classes (`8` domain/bootstrap classes + `512` generated `ServiceModule` classes; `20,138` standard probes; `24,262` total probes under `EntryProbePolicy.SELECTIVE`), `16` JUnit 5 suite classes (`240` tests total), `6` presets (`startup-none`, `startup-medium`, `startup-heavy`, `unit-fast`, `service-medium`, `integration-heavy`), `3` modes (`BASELINE`, `STOCK_JACOCO`, `TIA_SPI`), and `1, 2, 4, 8` forks as [forked-jvm-throughput.md](forked-jvm-throughput.md), repeated with `--entry-probes=true`.

## Run Settings and Reproducible Commands

Build and verify the `-Ptia-fork` benchmark uber-JAR:

```bash
./mvnw -V -B -e clean verify -Ptia-fork \
  -pl org.jacoco.benchmarks -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

Run the class-loading instrumentation stats and JMH suites on JDK 21 (`3` warmups x `500 ms`, `5` measurements x `500 ms`, `3` forks = `15` samples, `99.9%` CI, `-prof gc`, `-foe true`):

```bash
# Corpus and bytecode size statistics
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.EntryProbeInstrumentationBenchmark --stats

# Two-pass instrumentation JMH (CORE and SYNTHETIC_512)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.EntryProbeInstrumentationBenchmark\.(stockSinglePass|singlePassWithFingerprint|twoPassEntryProbes|twoPassEntryProbesWithFingerprint)' \
  -p corpus=CORE,SYNTHETIC_512 \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Cache construction JMH (NONE vs SELECTIVE)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheConstructionBenchmark\.buildCache' \
  -p entryProbePolicy=NONE,SELECTIVE \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Repeated analysis JMH: NONE vs SELECTIVE vs stock (100 sessions, 25% probe hit density)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheBenchmark\.(stockRepeatedAnalysis|cachedRepeatedAnalysisReuse|cachedRepeatedAnalysisCold)' \
  -p sessionCount=100 -p hitClassPercent=10,100 -p probeHitPercent=25 -p entryProbePolicy=NONE,SELECTIVE \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# Representative probe hit densities under SELECTIVE (5% sparse and 75% dense, 100 sessions)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheBenchmark\.(stockRepeatedAnalysis|cachedRepeatedAnalysisReuse)' \
  -p sessionCount=100 -p hitClassPercent=10,100 -p probeHitPercent=5,75 -p entryProbePolicy=SELECTIVE \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true

# 1,000-session check under SELECTIVE (10% hit classes, 25% probe hits)
java -jar org.jacoco.benchmarks/target/benchmarks.jar \
  'org\.jacoco\.tia\.benchmark\.ProbeMappingCacheBenchmark\.(stockRepeatedAnalysis|cachedRepeatedAnalysisReuse|cachedRepeatedAnalysisCold)' \
  -p sessionCount=1000 -p hitClassPercent=10 -p probeHitPercent=25 -p entryProbePolicy=SELECTIVE \
  -wi 3 -w 500ms -i 5 -r 500ms -f 3 -prof gc -foe true
```

Repeat the four forked-JVM checkpoint suites from #46 with `--entry-probes=true`:

```bash
# Suite 1: Isolated per-fork startup cost (0 tests, 1 warmup + 3 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=startup-none,startup-medium,startup-heavy \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=3 --entry-probes=true --xmx=512m

# Suite 2: Fast unit/slice JUnit 5 suite (240 tests, 1 warmup + 5 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=unit-fast \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=5 --entry-probes=true --xmx=512m

# Suite 3: Moderate service JUnit 5 suite (240 tests, 1 warmup + 5 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=service-medium \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=5 --entry-probes=true --xmx=512m

# Suite 4: Heavy integration JUnit 5 suite (240 tests, 1 warmup + 5 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=integration-heavy \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=5 --entry-probes=true --xmx=512m
```

## Results

### 1. Two-Pass Class-Loading Instrumentation Overhead (JMH)

#### Bytecode Size and Probe Count Impact

| Corpus | Classes | Raw Bytecode | Single-Pass Instrumented | Two-Pass Instrumented | Two-Pass vs Single-Pass | Standard Probes | Selective Entry Probes | Total Probes |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `CORE` | `183` | `510,944 B` (`2,792.0 B/cls`) | `658,691 B` (`+28.92%` vs raw) | `664,236 B` | `+0.84%` (`+30 B/cls`) | `4,713` | `1,028` (`+21.81%`) | `5,741` |
| `SYNTHETIC_512` | `512` | `793,008 B` (`1,548.8 B/cls`) | `1,297,840 B` (`+63.66%` vs raw) | `1,319,344 B` | `+1.66%` (`+42 B/cls`) | `19,968` | `4,096` (`+20.51%`) | `24,064` |

#### Instrumentation Latency and Allocations (`Mode.AverageTime`, `15` Samples, `99.9%` CI, `-prof gc`)

| Corpus | Mode | Time (ms/op) | 99.9% CI | Time / Class (us) | vs Stock | vs #46 Single-Pass + FP | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc / Class (B) | Alloc vs Stock | Alloc vs #46 + FP |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `CORE` (`183`) | `stockSinglePass` | `5.522` | `± 0.053` | `30.17` | `0.0%` (`1.00x`) | `-19.3%` | `13,418,316 B/op` | `± 1` | `73,324` | `0.0%` | `-7.8%` |
| `CORE` (`183`) | `singlePassWithFingerprint` (#46) | `6.843` | `± 0.526` | `37.39` | `+23.9%` (`1.24x`) | `0.0%` | `14,551,119 B/op` | `± 8` | `79,514` | `+8.4%` | `0.0%` |
| `CORE` (`183`) | `twoPassEntryProbes` | `7.333` | `± 0.216` | `40.07` | `+32.8%` (`1.33x`) | `+7.2%` | `17,230,949 B/op` | `± 4` | `94,158` | `+28.4%` | `+18.4%` |
| `CORE` (`183`) | `twoPassEntryProbesWithFingerprint` (#54) | `8.220` | `± 0.183` | `44.92` | `+48.9%` (`1.49x`) | `+20.1%` | `18,543,577 B/op` | `± 3` | `101,331` | `+38.2%` | `+27.4%` |
| `SYNTHETIC_512` (`512`) | `stockSinglePass` | `12.172` | `± 1.360` | `23.77` | `0.0%` (`1.00x`) | `-26.7%` | `38,589,669 B/op` | `± 19` | `75,370` | `0.0%` | `-8.2%` |
| `SYNTHETIC_512` (`512`) | `singlePassWithFingerprint` (#46) | `16.608` | `± 1.373` | `32.44` | `+36.4%` (`1.36x`) | `0.0%` | `42,055,306 B/op` | `± 18` | `82,139` | `+9.0%` | `0.0%` |
| `SYNTHETIC_512` (`512`) | `twoPassEntryProbes` | `16.245` | `± 1.674` | `31.73` | `+33.5%` (`1.33x`) | `-2.2%` | `53,708,510 B/op` | `± 23` | `104,899` | `+39.2%` | `+27.7%` |
| `SYNTHETIC_512` (`512`) | `twoPassEntryProbesWithFingerprint` (#54) | `19.214` | `± 0.418` | `37.53` | `+57.9%` (`1.58x`) | `+15.7%` | `57,705,453 B/op` | `± 1,802` | `112,706` | `+49.5%` | `+37.2%` |

Key findings from two-pass class-loading instrumentation:

- **Cost decomposition**: Pure two-pass `ProbeCounter` pre-scanning plus tail entry-probe emission adds `+7.96` to `+9.90 us/class` (`+32.8%` to `+33.5%`) and `+20.8` to `+29.5 KB/class` (`+28.4%` to `+39.2%`) over stock single-pass instrumentation. Adding `ProbeLayoutFingerprintVisitor` (already active in #46) adds `+7.22` to `+8.67 us/class` and `+6.2` to `+6.8 KB/class`. On top of #46's fingerprinted single-pass agent, enabling `entryprobes=true` adds `+5.09` to `+7.52 us/class` (`+15.7%` to `+20.1%`) and `+21.8` to `+30.6 KB/class` (`+27.4%` to `+37.2%`).
- **Exact reconciliation with real forked-JVM allocations**: On `SYNTHETIC_512`, `twoPassEntryProbesWithFingerprint` allocates `+15,650,147 B` (`+14.93 MiB`) more than `singlePassWithFingerprint`. In the real forked-JVM `startup-none` runs below, enabling `--entry-probes=true` adds `+15.07 MiB` at `1` fork (`55.97 -> 71.04 MiB`) and `+14.97 MiB/fork` at `8` forks (`447.47 -> 567.20 MiB`).
- **Modest bytecode size growth**: Tail-appended method-entry probes expand instrumented class files by only `+30 B/class` (`+0.84%`) on `CORE` and `+42 B/class` (`+1.66%`) on `SYNTHETIC_512`.

### 2. Repeated Analysis and Representative Hit Densities Under `EntryProbePolicy.SELECTIVE` (JMH)

#### Cache Construction (`183` Classes)

| Policy | Time (ms/op) | 99.9% CI | Time / Class (us) | vs `NONE` | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc / Class (B) | Alloc vs `NONE` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `NONE` | `10.136` | `± 0.103` | `55.39` | `0.0%` | `18,726,963 B/op` | `± 352` | `102,333` | `0.0%` |
| `SELECTIVE` | `10.302` | `± 0.080` | `56.30` | `+1.6%` | `18,914,600 B/op` | `± 26,022` | `103,358` | `+1.0%` |

#### Stock vs `NONE` vs `SELECTIVE` (`100` and `1,000` Sessions, `25%` Probe Hit Density)

| Sessions | Hit Classes | Policy | Mode | Time (ms/op) | 99.9% CI | Time / Class (us) | Speedup vs Stock | Allocations (`gc.alloc.rate.norm`) | 99.9% CI | Alloc Reduction vs Stock |
|---:|---:|---|---|---:|---:|---:|---:|---:|---:|---:|
| `100` | `10%` (`18/sess`) | `NONE` | Stock `Analyzer` | `66.537` | `± 1.177` | `36.97` | `1.00x` | `96,004,318 B/op` | `± 399,452` | `0.00%` |
| `100` | `10%` (`18/sess`) | `NONE` | Cached reuse (warm) | `14.768` | `± 0.139` | `8.20` | `4.51x` | `4,600,391 B/op` | `± 30,046` | `95.21%` (`20.87x`) |
| `100` | `10%` (`18/sess`) | `NONE` | Cached cold (build + reuse) | `24.417` | `± 0.647` | `13.56` | `2.73x` | `23,320,226 B/op` | `± 30,614` | `75.71%` (`4.12x`) |
| `100` | `10%` (`18/sess`) | `SELECTIVE` | Stock `Analyzer` | `68.294` | `± 4.566` | `37.94` | `1.00x` | `96,259,367 B/op` | `± 6,253` | `0.00%` |
| `100` | `10%` (`18/sess`) | `SELECTIVE` | Cached reuse (warm) | `15.347` | `± 0.334` | `8.53` | `4.45x` | `5,464,340 B/op` | `± 44,555` | `94.32%` (`17.62x`) |
| `100` | `10%` (`18/sess`) | `SELECTIVE` | Cached cold (build + reuse) | `24.583` | `± 0.239` | `13.66` | `2.78x` | `24,345,972 B/op` | `± 19,261` | `74.71%` (`3.95x`) |
| `100` | `100%` (`183/sess`) | `NONE` | Stock `Analyzer` | `672.361` | `± 66.441` | `36.74` | `1.00x` | `925,783,078 B/op` | `± 50,480` | `0.00%` |
| `100` | `100%` (`183/sess`) | `NONE` | Cached reuse (warm) | `146.536` | `± 1.795` | `8.01` | `4.59x` | `45,860,285 B/op` | `± 6` | `95.05%` (`20.19x`) |
| `100` | `100%` (`183/sess`) | `NONE` | Cached cold (build + reuse) | `156.793` | `± 2.426` | `8.57` | `4.29x` | `64,164,025 B/op` | `± 275,749` | `93.07%` (`14.43x`) |
| `100` | `100%` (`183/sess`) | `SELECTIVE` | Stock `Analyzer` | `647.360` | `± 38.914` | `35.37` | `1.00x` | `925,814,429 B/op` | `± 48,399` | `0.00%` |
| `100` | `100%` (`183/sess`) | `SELECTIVE` | Cached reuse (warm) | `151.215` | `± 3.137` | `8.26` | `4.28x` | `54,234,284 B/op` | `± 222,732` | `94.14%` (`17.07x`) |
| `100` | `100%` (`183/sess`) | `SELECTIVE` | Cached cold (build + reuse) | `161.584` | `± 2.155` | `8.83` | `4.01x` | `72,899,404 B/op` | `± 12,951` | `92.13%` (`12.70x`) |
| `1,000` | `10%` (`18/sess`) | `SELECTIVE` | Stock `Analyzer` | `666.330` | `± 53.936` | `37.02` | `1.00x` | `923,886,283 B/op` | `± 3,911,591` | `0.00%` |
| `1,000` | `10%` (`18/sess`) | `SELECTIVE` | Cached reuse (warm) | `149.775` | `± 3.881` | `8.32` | `4.45x` | `53,303,648 B/op` | `± 8` | `94.23%` (`17.33x`) |
| `1,000` | `10%` (`18/sess`) | `SELECTIVE` | Cached cold (build + reuse) | `172.727` | `± 8.666` | `9.60` | `3.86x` | `71,713,884 B/op` | `± 40,177` | `92.24%` (`12.88x`) |

#### Representative Probe Hit Density Sweep (`100` Sessions, `SELECTIVE`)

| Hit Classes | Probe Hit Density | Stock Time (ms/op) | Warm Reuse Time (ms/op) | Warm Speedup | Stock Alloc (B/op) | Warm Reuse Alloc (B/op) | Alloc Reduction |
|---:|---:|---:|---:|---:|---:|---:|---:|
| `10%` | `5%` (sparse) | `67.141 ± 5.727` | `14.237 ± 0.513` | `4.72x` | `96,051,212` | `3,764,913` | `96.08%` (`25.51x`) |
| `10%` | `25%` (medium) | `68.294 ± 4.566` | `15.347 ± 0.334` | `4.45x` | `96,259,367` | `5,464,340` | `94.32%` (`17.62x`) |
| `10%` | `75%` (dense) | `66.310 ± 3.215` | `17.945 ± 1.391` | `3.70x` | `95,937,925` | `9,626,725` | `89.97%` (`9.97x`) |
| `100%` | `5%` (sparse) | `636.220 ± 41.750` | `138.410 ± 1.940` | `4.60x` | `926,251,167` | `37,358,759` | `95.97%` (`24.79x`) |
| `100%` | `25%` (medium) | `647.360 ± 38.914` | `151.215 ± 3.137` | `4.28x` | `925,814,429` | `54,234,284` | `94.14%` (`17.07x`) |
| `100%` | `75%` (dense) | `675.844 ± 46.061` | `174.571 ± 11.707` | `3.87x` | `925,985,805` | `95,317,556` | `89.71%` (`9.71x`) |

Enabling `EntryProbePolicy.SELECTIVE` adds only `+3.2%` to `+3.9%` to warm cached resolution time and `+18.3%` to `+18.8%` to warm resolution allocations (from boxing tail probe IDs and constructing immutable `enteredMethods` sets). Warm reuse continues to outperform stock `Analyzer` by `3.70x` to `4.72x` in CPU time and `9.71x` to `25.51x` in allocations across all representative hit densities.

### 3. Forked-JVM Checkpoint Repeat (`--entry-probes=true`)

#### 3.1 Isolated Shared Startup and Agent Boot Cost (`0` Tests, `1` Warmup + `3` Measured Trials, `--entry-probes=true`)

| Suite | Forks | Mode | Wall Time (ms) | 95% CI | Boot Max (ms) | Load Max (ms) | Startup Max (ms) | Startup Sum Across Forks (ms) | Startup Breakdown (CPU / Wait / Drain ms) | Total Alloc (MiB) | Cache Builds |
|---|---:|---|---:|---:|---:|---:|---:|---:|---|---:|---:|
| `startup-none` | `1` | `BASELINE` | `118.3` | `± 3.7` | `26.3` | `50.8` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `6.39` | `0` |
| `startup-none` | `1` | `STOCK_JACOCO` | `288.7` | `± 29.9` | `61.3` | `176.0` | `3.5` | `3.5` | `0.0 / 0.0 / 3.5` | `70.14` | `0` |
| `startup-none` | `1` | `TIA_SPI` | `316.7` | `± 20.6` | `66.7` | `190.2` | `5.3` | `5.3` | `0.0 / 0.0 / 5.3` | `71.04` | `0` |
| `startup-none` | `2` | `BASELINE` | `137.0` | `± 8.2` | `31.0` | `59.1` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `12.79` | `0` |
| `startup-none` | `2` | `STOCK_JACOCO` | `393.1` | `± 75.4` | `74.0` | `250.8` | `6.3` | `9.6` | `0.0 / 0.0 / 6.3` | `140.17` | `0` |
| `startup-none` | `2` | `TIA_SPI` | `359.5` | `± 42.5` | `68.3` | `222.8` | `6.7` | `12.0` | `0.0 / 0.0 / 6.7` | `142.17` | `0` |
| `startup-none` | `4` | `BASELINE` | `136.9` | `± 3.7` | `31.0` | `60.8` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `25.58` | `0` |
| `startup-none` | `4` | `STOCK_JACOCO` | `545.2` | `± 116.3` | `70.3` | `411.6` | `7.0` | `19.7` | `0.0 / 0.0 / 7.0` | `280.10` | `0` |
| `startup-none` | `4` | `TIA_SPI` | `508.4` | `± 23.8` | `68.3` | `376.9` | `7.2` | `23.4` | `0.0 / 0.0 / 7.2` | `284.01` | `0` |
| `startup-none` | `8` | `BASELINE` | `194.5` | `± 26.7` | `38.0` | `116.5` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `51.15` | `0` |
| `startup-none` | `8` | `STOCK_JACOCO` | `1,044.7` | `± 325.3` | `99.0` | `866.0` | `27.6` | `76.8` | `0.0 / 0.0 / 27.6` | `560.49` | `0` |
| `startup-none` | `8` | `TIA_SPI` | `1,085.5` | `± 87.8` | `132.0` | `898.7` | `52.6` | `121.9` | `0.0 / 0.0 / 52.6` | `567.20` | `0` |
| `startup-medium` | `1` | `BASELINE` | `672.6` | `± 29.3` | `36.3` | `68.7` | `514.0` | `514.0` | `109.3 / 404.7 / 0.0` | `38.77` | `0` |
| `startup-medium` | `1` | `STOCK_JACOCO` | `930.5` | `± 22.5` | `64.7` | `182.4` | `634.9` | `634.9` | `110.1 / 404.0 / 120.8` | `147.83` | `0` |
| `startup-medium` | `1` | `TIA_SPI` | `972.7` | `± 19.3` | `59.3` | `170.5` | `684.9` | `684.9` | `104.3 / 405.1 / 175.5` | `191.13` | `520` |
| `startup-medium` | `2` | `BASELINE` | `633.2` | `± 20.7` | `28.7` | `54.4` | `500.3` | `998.7` | `97.6 / 404.6 / 0.0` | `77.53` | `0` |
| `startup-medium` | `2` | `STOCK_JACOCO` | `967.7` | `± 14.0` | `66.0` | `199.0` | `656.7` | `1,304.3` | `110.7 / 405.1 / 142.0` | `295.54` | `0` |
| `startup-medium` | `2` | `TIA_SPI` | `1,071.8` | `± 70.9` | `65.0` | `205.7` | `745.4` | `1,484.1` | `112.0 / 404.0 / 232.1` | `382.52` | `1,040` |
| `startup-medium` | `4` | `BASELINE` | `675.0` | `± 20.3` | `34.3` | `74.8` | `515.8` | `2,043.5` | `111.0 / 405.1 / 0.0` | `155.07` | `0` |
| `startup-medium` | `4` | `STOCK_JACOCO` | `1,223.6` | `± 33.1` | `68.3` | `359.4` | `760.1` | `2,968.2` | `137.7 / 405.9 / 226.1` | `590.98` | `0` |
| `startup-medium` | `4` | `TIA_SPI` | `1,461.2` | `± 199.4` | `69.3` | `399.0` | `950.9` | `3,728.5` | `144.3 / 405.1 / 414.5` | `762.42` | `2,080` |
| `startup-medium` | `8` | `BASELINE` | `758.8` | `± 58.9` | `45.3` | `144.6` | `566.8` | `4,270.1` | `163.2 / 405.9 / 0.0` | `310.13` | `0` |
| `startup-medium` | `8` | `STOCK_JACOCO` | `1,888.4` | `± 177.4` | `97.0` | `795.8` | `1,015.4` | `7,422.6` | `235.0 / 406.9 / 420.7` | `1,181.41` | `0` |
| `startup-medium` | `8` | `TIA_SPI` | `2,258.9` | `± 161.7` | `94.7` | `764.4` | `1,365.3` | `10,362.6` | `196.8 / 406.8 / 803.5` | `1,524.48` | `4,160` |
| `startup-heavy` | `1` | `BASELINE` | `1,590.5` | `± 36.9` | `28.7` | `52.4` | `1,462.6` | `1,462.6` | `154.0 / 1,308.6 / 0.0` | `71.02` | `0` |
| `startup-heavy` | `1` | `STOCK_JACOCO` | `1,872.4` | `± 11.7` | `60.0` | `166.1` | `1,599.7` | `1,599.7` | `173.1 / 1,307.1 / 119.5` | `180.02` | `0` |
| `startup-heavy` | `1` | `TIA_SPI` | `2,080.4` | `± 133.5` | `75.0` | `235.5` | `1,707.8` | `1,707.8` | `200.4 / 1,309.3 / 198.0` | `223.30` | `520` |
| `startup-heavy` | `2` | `BASELINE` | `1,601.5` | `± 18.8` | `30.0` | `56.5` | `1,463.4` | `2,925.3` | `153.3 / 1,310.1 / 0.0` | `142.05` | `0` |
| `startup-heavy` | `2` | `STOCK_JACOCO` | `1,949.7` | `± 40.6` | `65.0` | `201.6` | `1,634.2` | `3,257.4` | `188.9 / 1,308.7 / 139.7` | `360.41` | `0` |
| `startup-heavy` | `2` | `TIA_SPI` | `2,168.6` | `± 287.6` | `72.7` | `265.9` | `1,776.4` | `3,532.5` | `213.4 / 1,310.1 / 253.6` | `446.67` | `1,040` |
| `startup-heavy` | `4` | `BASELINE` | `1,618.9` | `± 19.3` | `31.0` | `60.1` | `1,473.8` | `5,885.5` | `163.5 / 1,311.3 / 0.0` | `284.09` | `0` |
| `startup-heavy` | `4` | `STOCK_JACOCO` | `2,249.3` | `± 69.4` | `73.0` | `401.1` | `1,727.9` | `6,838.8` | `203.6 / 1,310.1 / 227.1` | `719.86` | `0` |
| `startup-heavy` | `4` | `TIA_SPI` | `2,485.9` | `± 461.7` | `75.3` | `422.9` | `1,936.8` | `7,681.8` | `218.8 / 1,310.1 / 418.2` | `892.33` | `2,080` |
| `startup-heavy` | `8` | `BASELINE` | `1,724.7` | `± 85.4` | `54.0` | `137.3` | `1,514.6` | `12,000.9` | `206.2 / 1,310.2 / 0.0` | `568.18` | `0` |
| `startup-heavy` | `8` | `STOCK_JACOCO` | `3,026.0` | `± 302.5` | `105.3` | `812.4` | `2,116.5` | `16,413.6` | `348.4 / 1,311.8 / 515.2` | `1,439.63` | `0` |
| `startup-heavy` | `8` | `TIA_SPI` | `3,158.3` | `± 59.5` | `108.7` | `755.8` | `2,332.7` | `17,909.4` | `307.2 / 1,311.0 / 747.7` | `1,782.02` | `4,160` |

#### 3.2 Fast Unit / Slice Suite (`unit-fast`, `240` Tests, `1` Warmup + `5` Measured Trials, `--entry-probes=true`)

| Forks | Mode | Wall Time (ms) | 95% CI | Throughput (tests/s) | vs 1-Fork | vs Baseline | TIA vs Stock | Boot + Load Max (ms) | Test Exec Max (ms) | Coverage Max / Sum (ms) | Total Alloc (MiB) | Cache Builds / Hits |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|---|
| `1` | `BASELINE` | `1,666.6` | `± 163.3` | `144.01` | `1.00x` | `0.0%` | `n/a` | `90.1` | `1,367.5` | `0.1 / 0.1` | `45.19` | `0 / 0` |
| `1` | `STOCK_JACOCO` | `2,435.2` | `± 87.2` | `98.55` | `1.00x` | `+46.1%` | `1.00x` | `241.1` | `1,506.3` | `493.0 / 493.0` | `603.58` | `0 / 0` |
| `1` | `TIA_SPI` | `2,430.7` | `± 202.9` | `98.74` | `1.00x` | `+45.9%` | `1.00x` | `286.9` | `1,573.1` | `339.3 / 339.3` | `268.65` | `299 / 5,813` |
| `2` | `BASELINE` | `1,187.0` | `± 31.2` | `202.19` | `1.40x` | `0.0%` | `n/a` | `81.6` | `935.5` | `0.1 / 0.1` | `66.58` | `0 / 0` |
| `2` | `STOCK_JACOCO` | `2,119.4` | `± 145.6` | `113.24` | `1.15x` | `+78.5%` | `1.00x` | `352.8` | `1,177.2` | `364.1 / 723.1` | `694.96` | `0 / 0` |
| `2` | `TIA_SPI` | `1,906.0` | `± 56.9` | `125.92` | `1.28x` | `+60.6%` | `1.11x` | `301.8` | `1,134.1` | `258.7 / 512.0` | `403.03` | `576 / 5,536` |
| `4` | `BASELINE` | `939.1` | `± 73.7` | `255.57` | `1.77x` | `0.0%` | `n/a` | `108.0` | `619.3` | `0.2 / 0.3` | `107.17` | `0 / 0` |
| `4` | `STOCK_JACOCO` | `1,708.6` | `± 102.4` | `140.47` | `1.43x` | `+81.9%` | `1.00x` | `469.6` | `762.8` | `260.6 / 997.0` | `878.52` | `0 / 0` |
| `4` | `TIA_SPI` | `1,652.4` | `± 107.3` | `145.24` | `1.47x` | `+76.0%` | `1.03x` | `454.8` | `737.0` | `267.0 / 1,005.7` | `658.17` | `1,064 / 5,048` |
| `8` | `BASELINE` | `954.9` | `± 87.7` | `251.34` | `1.75x` | `0.0%` | `n/a` | `184.8` | `567.6` | `0.0 / 0.3` | `186.93` | `0 / 0` |
| `8` | `STOCK_JACOCO` | `2,211.8` | `± 36.2` | `108.51` | `1.10x` | `+131.6%` | `1.00x` | `843.4` | `824.9` | `367.4 / 2,468.0` | `1,237.74` | `0 / 0` |
| `8` | `TIA_SPI` | `2,263.1` | `± 47.8` | `106.05` | `1.07x` | `+137.0%` | `0.98x` | `839.1` | `812.1` | `470.4 / 3,163.8` | `1,126.96` | `1,776 / 4,336` |

#### 3.3 Moderate Service Suite (`service-medium`, `240` Tests, `1` Warmup + `5` Measured Trials, `--entry-probes=true`)

| Forks | Mode | Wall Time (ms) | 95% CI | Throughput (tests/s) | vs 1-Fork | vs Baseline | TIA vs Stock | Boot + Load Max (ms) | Startup Max / Sum (ms) | Test Exec Max (ms) | Coverage Max / Sum (ms) | Total Alloc (MiB) | Cache Builds / Hits |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| `1` | `BASELINE` | `2,018.7` | `± 15.9` | `118.89` | `1.00x` | `0.0%` | `n/a` | `77.3` | `499.1 / 499.1` | `1,261.8` | `0.1 / 0.1` | `77.47` | `0 / 0` |
| `1` | `STOCK_JACOCO` | `2,942.9` | `± 16.4` | `81.55` | `1.00x` | `+45.8%` | `1.00x` | `224.8` | `631.6 / 631.6` | `1,476.8` | `428.9 / 428.9` | `672.10` | `0 / 0` |
| `1` | `TIA_SPI` | `2,816.2` | `± 133.2` | `85.22` | `1.00x` | `+39.5%` | `1.04x` | `233.9` | `692.4 / 692.4` | `1,512.3` | `179.1 / 179.1` | `340.72` | `520 / 6,112` |
| `2` | `BASELINE` | `1,694.6` | `± 13.7` | `141.63` | `1.19x` | `0.0%` | `n/a` | `81.0` | `504.5 / 1,007.5` | `927.4` | `0.1 / 0.1` | `131.21` | `0 / 0` |
| `2` | `STOCK_JACOCO` | `2,469.2` | `± 83.9` | `97.20` | `1.19x` | `+45.7%` | `1.00x` | `261.9` | `684.6 / 1,348.4` | `1,094.2` | `253.7 / 501.3` | `838.93` | `0 / 0` |
| `2` | `TIA_SPI` | `2,358.9` | `± 20.7` | `101.74` | `1.19x` | `+39.2%` | `1.05x` | `259.8` | `729.4 / 1,454.5` | `1,079.0` | `101.4 / 201.5` | `551.43` | `1,040 / 6,112` |
| `4` | `BASELINE` | `1,387.4` | `± 16.4` | `172.99` | `1.46x` | `0.0%` | `n/a` | `89.8` | `508.3 / 2,025.6` | `594.8` | `0.0 / 0.1` | `236.54` | `0 / 0` |
| `4` | `STOCK_JACOCO` | `2,366.2` | `± 184.3` | `101.43` | `1.24x` | `+70.6%` | `1.00x` | `460.4` | `775.8 / 3,013.0` | `790.9` | `173.9 / 650.7` | `1,169.66` | `0 / 0` |
| `4` | `TIA_SPI` | `2,413.1` | `± 166.2` | `99.46` | `1.17x` | `+73.9%` | `0.98x` | `492.9` | `965.1 / 3,701.4` | `693.3` | `67.3 / 259.5` | `965.59` | `2,080 / 6,112` |
| `8` | `BASELINE` | `1,352.8` | `± 26.9` | `177.41` | `1.49x` | `0.0%` | `n/a` | `135.3` | `533.9 / 4,160.0` | `469.5` | `0.1 / 0.3` | `445.87` | `0 / 0` |
| `8` | `STOCK_JACOCO` | `3,062.4` | `± 100.7` | `78.37` | `0.96x` | `+126.4%` | `1.00x` | `883.1` | `1,025.3 / 7,610.2` | `858.5` | `211.9 / 1,235.2` | `1,827.40` | `0 / 0` |
| `8` | `TIA_SPI` | `3,067.4` | `± 84.4` | `78.24` | `0.92x` | `+126.7%` | `1.00x` | `862.0` | `1,348.1 / 10,119.5` | `592.7` | `76.0 / 435.9` | `1,793.04` | `4,160 / 6,112` |

#### 3.4 Heavy Integration Suite (`integration-heavy`, `240` Tests, `1` Warmup + `5` Measured Trials, `--entry-probes=true`)

| Forks | Mode | Wall Time (ms) | 95% CI | Throughput (tests/s) | vs 1-Fork | vs Baseline | TIA vs Stock | Boot + Load Max (ms) | Startup Max / Sum (ms) | Test Exec Max (ms) | Coverage Max / Sum (ms) | Total Alloc (MiB) | Cache Builds / Hits |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| `1` | `BASELINE` | `3,021.5` | `± 85.6` | `79.43` | `1.00x` | `0.0%` | `n/a` | `78.4` | `1,458.3 / 1,458.3` | `1,293.6` | `0.1 / 0.1` | `109.65` | `0 / 0` |
| `1` | `STOCK_JACOCO` | `3,952.2` | `± 93.0` | `60.73` | `1.00x` | `+30.8%` | `1.00x` | `236.4` | `1,599.6 / 1,599.6` | `1,490.0` | `436.5 / 436.5` | `704.39` | `0 / 0` |
| `1` | `TIA_SPI` | `3,831.1` | `± 231.1` | `62.65` | `1.00x` | `+26.8%` | `1.03x` | `253.9` | `1,673.1 / 1,673.1` | `1,518.8` | `182.2 / 182.2` | `372.96` | `520 / 6,112` |
| `2` | `BASELINE` | `2,697.9` | `± 37.4` | `88.96` | `1.12x` | `0.0%` | `n/a` | `92.6` | `1,464.9 / 2,926.5` | `949.3` | `0.1 / 0.2` | `195.70` | `0 / 0` |
| `2` | `STOCK_JACOCO` | `3,437.6` | `± 25.2` | `69.82` | `1.15x` | `+27.4%` | `1.00x` | `274.1` | `1,621.5 / 3,237.9` | `1,098.3` | `261.6 / 517.9` | `903.40` | `0 / 0` |
| `2` | `TIA_SPI` | `3,370.5` | `± 22.6` | `71.21` | `1.14x` | `+24.9%` | `1.02x` | `274.7` | `1,704.9 / 3,404.1` | `1,088.7` | `106.0 / 211.4` | `616.19` | `1,040 / 6,112` |
| `4` | `BASELINE` | `2,377.1` | `± 60.3` | `100.97` | `1.27x` | `0.0%` | `n/a` | `100.9` | `1,470.9 / 5,874.0` | `610.5` | `0.0 / 0.2` | `365.53` | `0 / 0` |
| `4` | `STOCK_JACOCO` | `3,312.1` | `± 59.6` | `72.46` | `1.19x` | `+39.3%` | `1.00x` | `469.8` | `1,725.8 / 6,826.7` | `747.8` | `191.0 / 687.7` | `1,297.45` | `0 / 0` |
| `4` | `TIA_SPI` | `3,400.9` | `± 123.5` | `70.57` | `1.13x` | `+43.1%` | `0.97x` | `485.7` | `1,945.2 / 7,581.0` | `709.3` | `71.4 / 269.7` | `1,095.84` | `2,080 / 6,112` |
| `8` | `BASELINE` | `2,448.2` | `± 91.0` | `98.03` | `1.23x` | `0.0%` | `n/a` | `163.5` | `1,502.9 / 11,943.0` | `546.3` | `0.0 / 0.3` | `703.85` | `0 / 0` |
| `8` | `STOCK_JACOCO` | `4,392.6` | `± 268.7` | `54.64` | `0.90x` | `+79.4%` | `1.00x` | `947.1` | `2,052.0 / 15,810.5` | `1,037.8` | `255.3 / 1,374.5` | `2,085.34` | `0 / 0` |
| `8` | `TIA_SPI` | `4,786.8` | `± 237.6` | `50.14` | `0.80x` | `+95.5%` | `0.92x` | `1,060.2` | `2,610.5 / 19,789.7` | `843.0` | `103.3 / 579.2` | `2,050.62` | `4,160 / 6,112` |

### 4. Side-by-Side Comparison: `#46` (`--entry-probes=false`) vs `#54` (`--entry-probes=true`) for `TIA_SPI`

#### 4.1 Isolated Startup Suites (`TIA_SPI`)

| Suite | Forks | Wall #46 (ms) | Wall #54 (ms) | Wall Delta | Load Max #46 -> #54 (ms) | Startup Drain #46 -> #54 (ms) | Alloc #46 (MiB) | Alloc #54 (MiB) | Alloc Delta |
|---|---:|---:|---:|---:|---|---|---:|---:|---:|
| `startup-none` | `1` | `310.9` | `316.7` | `+5.8 ms (+1.9%)` | `180.1 -> 190.2` (`+5.6%`) | `5.3 -> 5.3` | `55.97` | `71.04` | `+15.07 MiB (+26.9%)` |
| `startup-none` | `2` | `381.0` | `359.5` | `-21.5 ms (-5.6%)` | `243.4 -> 222.8` (`-8.5%`) | `6.4 -> 6.7` | `111.96` | `142.17` | `+30.21 MiB (+27.0%)` |
| `startup-none` | `4` | `464.2` | `508.4` | `+44.2 ms (+9.5%)` | `328.8 -> 376.9` (`+14.6%`) | `8.3 -> 7.2` | `223.77` | `284.01` | `+60.24 MiB (+26.9%)` |
| `startup-none` | `8` | `866.9` | `1,085.5` | `+218.6 ms (+25.2%)` | `696.3 -> 898.7` (`+29.1%`) | `34.1 -> 52.6` | `447.47` | `567.20` | `+119.73 MiB (+26.8%)` |
| `startup-medium` | `1` | `975.2` | `972.7` | `-2.5 ms (-0.3%)` | `168.2 -> 170.5` (`+1.4%`) | `175.5 -> 175.5` | `175.14` | `191.13` | `+15.99 MiB (+9.1%)` |
| `startup-medium` | `2` | `1,067.1` | `1,071.8` | `+4.7 ms (+0.4%)` | `200.8 -> 205.7` (`+2.4%`) | `225.2 -> 232.1` | `350.71` | `382.52` | `+31.81 MiB (+9.1%)` |
| `startup-medium` | `4` | `1,394.3` | `1,461.2` | `+66.9 ms (+4.8%)` | `346.0 -> 399.0` (`+15.3%`) | `414.0 -> 414.5` | `699.65` | `762.42` | `+62.77 MiB (+9.0%)` |
| `startup-medium` | `8` | `2,176.0` | `2,258.9` | `+82.9 ms (+3.8%)` | `705.9 -> 764.4` (`+8.3%`) | `747.6 -> 803.5` | `1,396.81` | `1,524.48` | `+127.67 MiB (+9.1%)` |
| `startup-heavy` | `1` | `1,939.7` | `2,080.4` | `+140.7 ms (+7.3%)` | `164.2 -> 235.5` (`+43.4%`) | `178.7 -> 198.0` | `207.35` | `223.30` | `+15.95 MiB (+7.7%)` |
| `startup-heavy` | `2` | `2,005.1` | `2,168.6` | `+163.5 ms (+8.2%)` | `183.1 -> 265.9` (`+45.2%`) | `216.1 -> 253.6` | `415.23` | `446.67` | `+31.44 MiB (+7.6%)` |
| `startup-heavy` | `4` | `2,309.3` | `2,485.9` | `+176.6 ms (+7.6%)` | `339.9 -> 422.9` (`+24.4%`) | `363.5 -> 418.2` | `829.33` | `892.33` | `+63.00 MiB (+7.6%)` |
| `startup-heavy` | `8` | `3,076.4` | `3,158.3` | `+81.9 ms (+2.7%)` | `667.2 -> 755.8` (`+13.3%`) | `747.2 -> 747.7` | `1,656.82` | `1,782.02` | `+125.20 MiB (+7.6%)` |

#### 4.2 End-to-End 240-Test Suites (`TIA_SPI`)

| Suite | Forks | Wall #46 (ms) | Wall #54 (ms) | Wall Delta | vs Baseline (#46 -> #54) | Coverage Sum #46 -> #54 (ms) | Alloc #46 (MiB) | Alloc #54 (MiB) | Alloc Delta |
|---|---:|---:|---:|---:|---|---|---:|---:|---:|
| `unit-fast` | `1` | `2,293.0` | `2,430.7` | `+137.7 ms (+6.0%)` | `+43.5% -> +45.9%` | `318.1 -> 339.3` | `248.29` | `268.65` | `+20.36 MiB (+8.2%)` |
| `unit-fast` | `2` | `1,963.7` | `1,906.0` | `-57.7 ms (-2.9%)` | `+52.9% -> +60.6%` | `540.1 -> 512.0` | `367.23` | `403.03` | `+35.80 MiB (+9.7%)` |
| `unit-fast` | `4` | `1,860.2` | `1,652.4` | `-207.8 ms (-11.2%)` | `+94.5% -> +76.0%` | `1,187.5 -> 1,005.7` | `591.72` | `658.17` | `+66.45 MiB (+11.2%)` |
| `unit-fast` | `8` | `2,411.9` | `2,263.1` | `-148.8 ms (-6.2%)` | `+160.2% -> +137.0%` | `3,485.6 -> 3,163.8` | `999.43` | `1,126.96` | `+127.53 MiB (+12.8%)` |
| `service-medium`* | `1` | `3,584.4` | `2,816.2` | `-768.2 ms (-21.4%)*` | `+24.4% -> +39.5%` | `238.0 -> 179.1` | `320.01` | `340.72` | `+20.71 MiB (+6.5%)` |
| `service-medium`* | `2` | `3,007.4` | `2,358.9` | `-648.5 ms (-21.6%)*` | `+40.4% -> +39.2%` | `272.4 -> 201.5` | `514.91` | `551.43` | `+36.52 MiB (+7.1%)` |
| `service-medium`* | `4` | `3,594.4` | `2,413.1` | `-1,181.3 ms (-32.9%)*` | `+113.9% -> +73.9%` | `397.9 -> 259.5` | `897.18` | `965.59` | `+68.41 MiB (+7.6%)` |
| `service-medium`* | `8` | `3,027.7` | `3,067.4` | `+39.7 ms (+1.3%)*` | `+43.8% -> +126.7%` | `454.8 -> 435.9` | `1,662.73` | `1,793.04` | `+130.31 MiB (+7.8%)` |
| `integration-heavy` | `1` | `3,715.6` | `3,831.1` | `+115.5 ms (+3.1%)` | `+24.3% -> +26.8%` | `174.8 -> 182.2` | `352.39` | `372.96` | `+20.57 MiB (+5.8%)` |
| `integration-heavy` | `2` | `3,305.7` | `3,370.5` | `+64.8 ms (+2.0%)` | `+24.0% -> +24.9%` | `205.8 -> 211.4` | `579.59` | `616.19` | `+36.60 MiB (+6.3%)` |
| `integration-heavy` | `4` | `3,263.5` | `3,400.9` | `+137.4 ms (+4.2%)` | `+39.6% -> +43.1%` | `256.6 -> 269.7` | `1,028.35` | `1,095.84` | `+67.49 MiB (+6.6%)` |
| `integration-heavy` | `8` | `4,117.7` | `4,786.8` | `+669.1 ms (+16.2%)` | `+75.4% -> +95.5%` | `461.7 -> 579.2` | `1,921.34` | `2,050.62` | `+129.28 MiB (+6.7%)` |

\*Note on `service-medium`: The #46 `service-medium` run experienced transient host CPU contention (`BASELINE` `1`-fork wall time `2,882.3 ± 499.1 ms` vs `2,018.7 ± 15.9 ms` on the uncontended #54 run, and `STOCK_JACOCO` `8`-fork `5,852.7 ± 1,354.3 ms` vs `3,062.4 ± 100.7 ms`). All other suites (`startup-*`, `unit-fast`, `integration-heavy`) matched `BASELINE` wall time within `1%` to `4%`. Deterministic heap allocation totals (`Alloc #46` vs `Alloc #54`) are unaffected by host timing noise and show the exact same `+20.4` to `+20.7 MiB` (`1` fork) to `+127.5` to `+130.3 MiB` (`8` forks) delta across all three `240`-test suites.

## Decision Evidence for Issue #12

1. **At `1` to `2` forks, enabling method-entry probes is low cost end to end**: In `integration-heavy`, `TIA_SPI` wall time grows by `+2.0%` at `2` forks (`3,305.7 -> 3,370.5 ms`, `+24.9%` vs uninstrumented `BASELINE`) and `+3.1%` at `1` fork (`3,715.6 -> 3,831.1 ms`). Per-test coverage resolution (`Coverage Sum`) stays `2.37x` to `2.55x` faster than `STOCK_JACOCO` across all fork counts, and total heap allocations stay `31.8%` to `47.1%` lower than `STOCK_JACOCO` at `1` to `2` forks.
2. **At high fork counts (`4` to `8` forks), two-pass instrumentation compounds per-fork startup saturation**: Every added fork repeats `+15.1 MiB` of two-pass ASM transformation allocations (`+120 MiB` at `8` forks), `520` cold in-memory `ProbeMappingCache` builds (`4,160` builds at `8` forks), and full shared Spring/DB context initialization. In `integration-heavy`, `TIA_SPI` now peaks at `2` forks (`3,370.5 ms`, `1.14x` vs 1-fork) instead of `4` forks (`3,400.9 ms`), and `8` forks regresses `20%` slower than `1` fork (`4,786.8 ms`, `0.80x` vs 1-fork, `+95.5%` vs `BASELINE`, `19.79 s` cumulative startup, `2.05 GiB` allocations).
3. **What remains for the human #12 decision**:
   - Forked JVMs (`forkCount=2` to `4`) handle unit and moderate service suites well with entry probes enabled (`1.19x` to `1.47x` speedup over `1` fork), and disk-persisted `ProbeMappingCache` reuse across forks (landed in #34; measured in [forked-jvm-disk-cache.md](forked-jvm-disk-cache.md)) recovers cold per-fork mapping builds without modifying runtime probe instrumentation.
   - However, when shared Spring or database context startup (`>= 1.5 s` per fork) dominates wall time (`43.7%` to `57.2%` of total wall time in `integration-heavy`), forked-JVM scaling caps at `~1.14x` (`2` forks) and multiplies external container and memory costs linearly.
   - **Explicit maintainer approval is required before any work on #12 begins.** Closing #4, #9, and #11 alone does not authorize #12 implementation.
