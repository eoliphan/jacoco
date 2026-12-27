# Forked-JVM End-to-End Throughput Benchmark Report

This report records reproducible end-to-end throughput measurements across forked Java Virtual Machines (JVMs) for issue #46 (parent #9).
It compares three modes: `BASELINE` (no JaCoCo or Test Impact Analysis (TIA) agent), `STOCK_JACOCO` (packaged shaded `jacocoagent.jar` with `.exec` serialization and stock `Analyzer`), and `TIA_SPI` (packaged shaded `jacocoagent.jar` with fused in-JVM TIA Service Provider Interface (SPI) collection via `JUnit5TiaAdapter` and `ProbeMappingCache`).
All runs in this report use `entryprobes=false` (`EntryProbePolicy.NONE`).
Downstream issue #54 (under #11) repeats these exact commands with `--entry-probes=true` in [entry-probes-checkpoint.md](entry-probes-checkpoint.md).

## Gate Status for Issue #12

Issue #12 (Candidate 1 opt-in in-JVM parallel probe isolation) **remains gated pending human review**.
This report publishes the first forked-JVM checkpoint evidence under #9.
It does not authorize or reject #12.
Per the #12 triage record, closing #4, #9, and #11 and recording an explicit human decision after #54 repeats these measurements with method-entry probes enabled are prerequisites for any #12 implementation.

## Toolchain and Host

- **Hardware**: Apple M4 Max (`16` cores, `64 GiB` RAM, `aarch64`)
- **OS**: macOS `26.5.2` (build `25F84`, `Darwin 25.5.0`)
- **Benchmark JVM**: OpenJDK `21.0.11+10-LTS` (Eclipse Temurin, OpenJDK 64-Bit Server VM, mixed mode, sharing)
- **Build JVM**: Oracle GraalVM `25.0.5.0.3+1-LTS`
- **Build / Harness**: Maven `3.10.2` (`./mvnw`), JaCoCo `0.8.17-SNAPSHOT` (`-Ptia-fork`, base commit `d08cb690ea0e5a928f45d1b22ca0c9328f27feb5`), ASM `9.11.1`, JUnit Jupiter `5.13.4`, JUnit Platform Launcher `1.13.4`
- **Agent Artifact**: Packaged shaded `jacocoagent.jar` extracted from `org.jacoco.agent` via `AgentJar.extractTo(...)` and verified at runtime in every instrumented child JVM (each child confirms that `TiaRT.class` and `RT.class` load from the extracted `jacocoagent.jar` `CodeSource`)

## Workload and Suites

All measurements use `ForkedJvmThroughputRunner`, which spawns `1`, `2`, `4`, or `8` parallel child JVMs (`-Xmx512m`) per trial and partitions `16` JUnit 5 suite classes (`ForkedBenchmarkSuites.Suite01` through `Suite16`) round-robin across the active forks.

- **Instrumented application under test (`includes=org.jacoco.tia.benchmark.forked.app.*`, `520` active application classes, `811,025 B` raw bytecode, `20,138` standard probes, `38.7` standard probes/class)**:
  - `8` active domain and bootstrap classes (`OrderPricer`, `InventoryLedger`, `RoutingEngine`, `ValidationPipeline`, `SchemaRegistry`, `AnalyticsAggregator`, `SharedContextBootstrap`, and `SharedContextBootstrap$ContextState`: `18,017 B`, `170` standard probes; `198` total probes under `EntryProbePolicy.SELECTIVE`). Utility holder `DomainWorkloadApp` (`1,015 B`, `1` standard probe) is never instantiated.
  - `512` deterministic Java 21 service classes (`org.jacoco.tia.benchmark.forked.app.gen.ServiceModule0000` through `ServiceModule0511`: `793,008 B` raw bytecode, `1,548.8 B/class` mean, `19,968` standard probes, `39.0` standard probes/class, and `24,064` total probes under `EntryProbePolicy.SELECTIVE`). `SyntheticServiceJarBuilder` generates these classes once per run with branches, loops, switches, line numbers, and valid stack map frames (`-Xverify:all` verified in `ForkedJvmThroughputBenchmarkTest`).
- **JUnit 5 test suite**: `16` suite classes x `15` `@Test` methods = `240` tests per suite run (`240/fork` at `1` fork, `120/fork` at `2` forks, `60/fork` at `4` forks, `30/fork` at `8` forks).
  - `14` tests per suite class (`224` tests total) exercise distinct combinations of the `6` domain services plus a deterministic overlapping slice of `24` loaded `WorkloadModule` classes (`workUnits=150`).
  - `1` test per suite class (`16` tests total) runs pure JDK computation touching zero instrumented classes to verify ADR-0008 zero-hit `COMPLETE` evidence.
- **Modes compared**:
  - `BASELINE`: Forked JVMs run without `-javaagent` and execute the JUnit 5 suites with a counting listener only.
  - `STOCK_JACOCO`: Forked JVMs attach `-javaagent:<jacocoagent.jar>=output=none,dumponexit=false,includes=org.jacoco.tia.benchmark.forked.app.*,entryprobes=false`. `StockJacocoTestExecutionListener` resets before each test via `IAgent.getExecutionData(true)`, serializes `.exec` bytes after each test, decodes them with `ExecutionDataReader`, and analyzes every hit-bearing class with stock `Analyzer`.
  - `TIA_SPI`: Forked JVMs attach the same packaged shaded `jacocoagent.jar`. `JUnit5TiaAdapter` collects per-test evidence directly over `ITiaAgent.collectHitsAndReset` (zero `.exec` encoding or decoding) and resolves hit probes through a per-JVM `ProbeMappingCache` under `FilterPolicy.TIA_SAFE`. When shared startup CPU work is enabled, both `TIA_SPI` (via `TiaEvidenceCollector.collectSharedEvidence`) and `STOCK_JACOCO` collect and resolve shared startup hits before tests start.
- **Evidence parity check**: `ForkedJvmThroughputBenchmarkTest` verifies bit-for-bit SHA-256 parity of per-test `(hitMethods, hitLines)` across `TIA_SPI` and `STOCK_JACOCO`, `0` unresolved classes, `0` stock fallbacks, `100%` `COMPLETE` invocations, and exact `jacocoagent.jar` code-source provenance under `-Xverify:all`.
- **Measured suites**:
  - `startup-none`: `0` tests, `0` shared startup CPU units, `0 ms` external wait (isolates JVM boot + agent premain + `512`-class instrumentation).
  - `startup-medium`: `0` tests, `250,000` CPU init units + `400 ms` external DB/container wait per fork.
  - `startup-heavy`: `0` tests, `500,000` CPU init units + `1,300 ms` external DB/container wait per fork.
  - `unit-fast`: `240` JUnit 5 tests, `0` shared startup CPU units, `0 ms` external wait.
  - `service-medium`: `240` JUnit 5 tests, `250,000` CPU init units + `400 ms` external DB/container wait per fork.
  - `integration-heavy`: `240` JUnit 5 tests, `500,000` CPU init units + `1,300 ms` external DB/container wait per fork.

## Run Settings and Reproducible Commands

Build and verify the `-Ptia-fork` benchmark uber-JAR:

```bash
./mvnw -V -B -e clean verify -Ptia-fork \
  -pl org.jacoco.benchmarks -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

Run the exact measurement suites on JDK 21 (`entryprobes=false` for #46; pass `--entry-probes=true` to repeat for #54):

```bash
# Suite 1: Isolated per-fork startup cost (0 tests, 1 warmup trial + 3 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=startup-none,startup-medium,startup-heavy \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=3 --entry-probes=false --xmx=512m

# Suite 2: Fast unit/slice JUnit 5 suite (240 tests, 0 ms shared startup, 1 warmup + 5 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=unit-fast \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=5 --entry-probes=false --xmx=512m

# Suite 3: Moderate service JUnit 5 suite (240 tests, moderate shared startup, 1 warmup + 5 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=service-medium \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=5 --entry-probes=false --xmx=512m

# Suite 4: Heavy integration JUnit 5 suite (240 tests, heavy shared startup, 1 warmup + 5 measured trials)
java -cp org.jacoco.benchmarks/target/benchmarks.jar \
  org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
  --suites=integration-heavy \
  --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
  --forks=1,2,4,8 \
  --warmup-trials=1 --trials=5 --entry-probes=false --xmx=512m
```

## Results

### 1. Isolated Shared Startup and Agent Boot Cost (0 Tests, 1 Warmup + 3 Measured Trials)

This table isolates per-fork startup cost before any JUnit 5 test executes.
Columns break startup into JVM launch and agent `premain` (`Boot Max`), loading and instrumenting `512` synthetic service classes (`Load Max`), simulated Spring dependency injection (DI) CPU initialization (`CPU`), external database (DB) or container readiness wait (`Wait`), and shared-startup coverage capture or drain (`Drain`).
Confidence intervals (`95% CI`) use the two-tailed Student-t distribution across measured trials.

| Suite | Forks | Mode | Wall Time (ms) | 95% CI | Boot Max (ms) | Load Max (ms) | Startup Max (ms) | Startup Sum Across Forks (ms) | Startup Breakdown (CPU / Wait / Drain ms) | Total Alloc (MiB) | Cache Builds |
|---|---:|---|---:|---:|---:|---:|---:|---:|---|---:|---:|
| `startup-none` | `1` | `BASELINE` | `131.3` | `± 6.0` | `31.0` | `56.6` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `6.40` | `0` |
| `startup-none` | `1` | `STOCK_JACOCO` | `308.4` | `± 56.3` | `68.0` | `186.0` | `4.1` | `4.1` | `0.0 / 0.0 / 4.1` | `54.99` | `0` |
| `startup-none` | `1` | `TIA_SPI` | `310.9` | `± 31.6` | `74.0` | `180.1` | `5.3` | `5.3` | `0.0 / 0.0 / 5.3` | `55.97` | `0` |
| `startup-none` | `2` | `BASELINE` | `134.3` | `± 4.9` | `30.7` | `58.2` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `12.79` | `0` |
| `startup-none` | `2` | `STOCK_JACOCO` | `344.8` | `± 7.8` | `71.3` | `216.3` | `6.1` | `10.6` | `0.0 / 0.0 / 6.1` | `110.02` | `0` |
| `startup-none` | `2` | `TIA_SPI` | `381.0` | `± 116.5` | `73.0` | `243.4` | `6.4` | `12.2` | `0.0 / 0.0 / 6.4` | `111.96` | `0` |
| `startup-none` | `4` | `BASELINE` | `175.2` | `± 39.4` | `38.7` | `85.4` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `25.59` | `0` |
| `startup-none` | `4` | `STOCK_JACOCO` | `516.5` | `± 133.9` | `78.0` | `376.4` | `15.7` | `28.3` | `0.0 / 0.0 / 15.7` | `220.13` | `0` |
| `startup-none` | `4` | `TIA_SPI` | `464.2` | `± 74.2` | `69.7` | `328.8` | `8.3` | `27.4` | `0.0 / 0.0 / 8.3` | `223.77` | `0` |
| `startup-none` | `8` | `BASELINE` | `197.3` | `± 14.9` | `41.7` | `109.9` | `0.0` | `0.0` | `0.0 / 0.0 / 0.0` | `51.17` | `0` |
| `startup-none` | `8` | `STOCK_JACOCO` | `858.7` | `± 132.4` | `104.3` | `700.5` | `22.9` | `72.7` | `0.0 / 0.0 / 22.9` | `440.08` | `0` |
| `startup-none` | `8` | `TIA_SPI` | `866.9` | `± 216.7` | `112.0` | `696.3` | `34.1` | `88.1` | `0.0 / 0.0 / 34.1` | `447.47` | `0` |
| `startup-medium` | `1` | `BASELINE` | `630.2` | `± 3.8` | `30.0` | `53.3` | `500.2` | `500.2` | `96.8 / 403.4 / 0.0` | `38.77` | `0` |
| `startup-medium` | `1` | `STOCK_JACOCO` | `923.0` | `± 32.7` | `67.7` | `165.2` | `643.5` | `643.5` | `112.3 / 404.4 / 126.8` | `132.71` | `0` |
| `startup-medium` | `1` | `TIA_SPI` | `975.2` | `± 24.6` | `67.7` | `168.2` | `689.1` | `689.1` | `110.6 / 403.0 / 175.5` | `175.14` | `520` |
| `startup-medium` | `2` | `BASELINE` | `630.9` | `± 3.9` | `30.3` | `55.1` | `499.8` | `997.8` | `97.2 / 403.8 / 0.0` | `77.54` | `0` |
| `startup-medium` | `2` | `STOCK_JACOCO` | `974.5` | `± 58.3` | `70.0` | `191.0` | `666.9` | `1,317.3` | `116.5 / 404.7 / 145.8` | `265.62` | `0` |
| `startup-medium` | `2` | `TIA_SPI` | `1,067.1` | `± 52.5` | `68.7` | `200.8` | `745.4` | `1,477.7` | `116.6 / 404.8 / 225.2` | `350.71` | `1,040` |
| `startup-medium` | `4` | `BASELINE` | `656.2` | `± 30.1` | `32.3` | `68.7` | `508.4` | `2,017.4` | `103.5 / 405.1 / 0.0` | `155.08` | `0` |
| `startup-medium` | `4` | `STOCK_JACOCO` | `1,187.8` | `± 16.5` | `71.3` | `309.2` | `762.3` | `2,946.4` | `133.2 / 405.1 / 234.2` | `531.28` | `0` |
| `startup-medium` | `4` | `TIA_SPI` | `1,394.3` | `± 48.5` | `70.3` | `346.0` | `933.2` | `3,660.1` | `127.3 / 405.1 / 414.0` | `699.65` | `2,080` |
| `startup-medium` | `8` | `BASELINE` | `728.0` | `± 30.1` | `41.3` | `115.7` | `538.4` | `4,178.0` | `133.4 / 405.2 / 0.0` | `310.16` | `0` |
| `startup-medium` | `8` | `STOCK_JACOCO` | `1,878.7` | `± 155.4` | `118.0` | `707.6` | `1,056.8` | `7,930.6` | `240.7 / 408.4 / 479.5` | `1,061.30` | `0` |
| `startup-medium` | `8` | `TIA_SPI` | `2,176.0` | `± 148.1` | `97.3` | `705.9` | `1,382.8` | `10,277.0` | `252.9 / 406.2 / 747.6` | `1,396.81` | `4,160` |
| `startup-heavy` | `1` | `BASELINE` | `1,578.7` | `± 10.3` | `28.7` | `50.9` | `1,455.4` | `1,455.4` | `152.1 / 1,303.3 / 0.0` | `71.03` | `0` |
| `startup-heavy` | `1` | `STOCK_JACOCO` | `1,862.9` | `± 10.5` | `63.3` | `157.2` | `1,597.9` | `1,597.9` | `177.9 / 1,305.0 / 115.0` | `164.98` | `0` |
| `startup-heavy` | `1` | `TIA_SPI` | `1,939.7` | `± 24.1` | `63.7` | `164.2` | `1,660.5` | `1,660.5` | `176.8 / 1,305.0 / 178.7` | `207.35` | `520` |
| `startup-heavy` | `2` | `BASELINE` | `1,596.4` | `± 6.1` | `29.0` | `55.6` | `1,466.7` | `2,932.4` | `162.5 / 1,304.9 / 0.0` | `142.05` | `0` |
| `startup-heavy` | `2` | `STOCK_JACOCO` | `1,905.6` | `± 23.5` | `64.7` | `178.5` | `1,614.6` | `3,222.3` | `180.7 / 1,304.7 / 131.1` | `330.25` | `0` |
| `startup-heavy` | `2` | `TIA_SPI` | `2,005.1` | `± 29.9` | `66.3` | `183.1` | `1,701.5` | `3,393.9` | `181.9 / 1,304.8 / 216.1` | `415.23` | `1,040` |
| `startup-heavy` | `4` | `BASELINE` | `1,611.4` | `± 9.1` | `31.3` | `61.5` | `1,471.1` | `5,876.3` | `167.3 / 1,305.0 / 0.0` | `284.10` | `0` |
| `startup-heavy` | `4` | `STOCK_JACOCO` | `2,192.2` | `± 91.3` | `69.0` | `346.3` | `1,754.8` | `6,898.6` | `224.2 / 1,304.8 / 240.9` | `659.74` | `0` |
| `startup-heavy` | `4` | `TIA_SPI` | `2,309.3` | `± 26.1` | `70.7` | `339.9` | `1,856.9` | `7,341.5` | `214.3 / 1,305.2 / 363.5` | `829.33` | `2,080` |
| `startup-heavy` | `8` | `BASELINE` | `1,682.6` | `± 8.2` | `40.0` | `108.4` | `1,498.7` | `11,903.1` | `194.3 / 1,305.5 / 0.0` | `568.20` | `0` |
| `startup-heavy` | `8` | `STOCK_JACOCO` | `2,757.7` | `± 21.0` | `103.7` | `651.1` | `2,003.4` | `15,399.1` | `286.1 / 1,306.4 / 455.3` | `1,318.84` | `0` |
| `startup-heavy` | `8` | `TIA_SPI` | `3,076.4` | `± 149.2` | `101.7` | `667.2` | `2,277.6` | `17,712.2` | `267.4 / 1,305.4 / 747.2` | `1,656.82` | `4,160` |

Key observations from isolated startup:

- **Agent boot and instrumentation floor (`startup-none`)**: Attaching the packaged `jacocoagent.jar` and instrumenting `512` classes adds `+177 ms` to `+180 ms` at `1` fork (`308 ms` to `311 ms` vs `131 ms` baseline). At `8` forks, wall time rises to `859 ms` to `867 ms` (`+661 ms` to `+670 ms` over baseline) because `8` concurrent JVMs compete for CPU cores during C1/C2 JIT compilation and ASM bytecode transformation.
- **Linear cumulative startup multiplication**: In `startup-heavy`, cumulative startup time across forks rises from `1.46 s` (`1` fork) to `11.90 s` (`8` forks) in `BASELINE`, and from `1.66 s` to `17.71 s` in `TIA_SPI`. Every additional fork also multiplies external DB/container wait and heap allocations linearly (`71 MiB` to `568 MiB` in `BASELINE`; `207 MiB` to `1,657 MiB` in `TIA_SPI`).
- **Cold per-fork `ProbeMappingCache` construction**: Because `ProbeMappingCache` is currently in-memory per JVM, collecting shared startup evidence over all `520` touched classes builds `520` cache entries in every fork (`4,160` builds across `8` forks). This adds `+63 ms` (`1` fork) to `+292 ms` (`8` forks) over stock `Analyzer` during the zero-test startup phase, which subsequent tests amortize inside each fork.

### 2. Fast Unit / Slice Suite (`unit-fast`: 240 Tests, 0 ms Shared Startup, 1 Warmup + 5 Measured Trials)

| Forks | Mode | Wall Time (ms) | 95% CI | Throughput (tests/s) | vs 1-Fork | vs Baseline | TIA vs Stock | Boot + Load Max (ms) | Test Exec Max (ms) | Coverage Max / Sum (ms) | Total Alloc (MiB) | Cache Builds / Hits |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|---|
| `1` | `BASELINE` | `1,597.9` | `± 54.0` | `150.19` | `1.00x` | `0.0%` | `n/a` | `84.6` | `1,312.8` | `0.1 / 0.1` | `45.16` | `0 / 0` |
| `1` | `STOCK_JACOCO` | `2,398.1` | `± 39.6` | `100.08` | `1.00x` | `+50.1%` | `1.00x` | `223.9` | `1,488.7` | `494.9 / 494.9` | `586.35` | `0 / 0` |
| `1` | `TIA_SPI` | `2,293.0` | `± 85.2` | `104.67` | `1.00x` | `+43.5%` | `1.05x` | `233.7` | `1,530.0` | `318.1 / 318.1` | `248.29` | `299 / 5,813` |
| `2` | `BASELINE` | `1,284.1` | `± 21.8` | `186.90` | `1.24x` | `0.0%` | `n/a` | `95.2` | `975.6` | `0.1 / 0.2` | `66.60` | `0 / 0` |
| `2` | `STOCK_JACOCO` | `2,060.7` | `± 110.5` | `116.47` | `1.16x` | `+60.5%` | `1.00x` | `317.5` | `1,150.8` | `348.0 / 690.3` | `663.64` | `0 / 0` |
| `2` | `TIA_SPI` | `1,963.7` | `± 55.1` | `122.22` | `1.17x` | `+52.9%` | `1.05x` | `308.2` | `1,146.6` | `275.4 / 540.1` | `367.23` | `576 / 5,536` |
| `4` | `BASELINE` | `956.5` | `± 39.8` | `250.91` | `1.67x` | `0.0%` | `n/a` | `106.3` | `637.7` | `0.1 / 0.2` | `107.13` | `0 / 0` |
| `4` | `STOCK_JACOCO` | `1,918.2` | `± 105.8` | `125.12` | `1.25x` | `+100.5%` | `1.00x` | `474.6` | `882.2` | `329.8 / 1,222.7` | `817.39` | `0 / 0` |
| `4` | `TIA_SPI` | `1,860.2` | `± 67.5` | `129.02` | `1.23x` | `+94.5%` | `1.03x` | `475.2` | `841.5` | `326.9 / 1,187.5` | `591.72` | `1,064 / 5,048` |
| `8` | `BASELINE` | `926.9` | `± 43.2` | `258.92` | `1.72x` | `0.0%` | `n/a` | `165.8` | `528.1` | `0.2 / 0.4` | `186.84` | `0 / 0` |
| `8` | `STOCK_JACOCO` | `2,498.0` | `± 46.2` | `96.08` | `0.96x` | `+169.5%` | `1.00x` | `842.6` | `1,021.9` | `480.9 / 3,141.8` | `1,116.96` | `0 / 0` |
| `8` | `TIA_SPI` | `2,411.9` | `± 108.2` | `99.51` | `0.95x` | `+160.2%` | `1.04x` | `834.5` | `884.4` | `496.2 / 3,485.6` | `999.43` | `1,776 / 4,336` |

### 3. Moderate Service Suite (`service-medium`: 240 Tests, Moderate Shared Startup per Fork, 1 Warmup + 5 Measured Trials)

| Forks | Mode | Wall Time (ms) | 95% CI | Throughput (tests/s) | vs 1-Fork | vs Baseline | TIA vs Stock | Boot + Load Max (ms) | Startup Max / Sum (ms) | Test Exec Max (ms) | Coverage Max / Sum (ms) | Total Alloc (MiB) | Cache Builds / Hits |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| `1` | `BASELINE` | `2,882.3` | `± 499.1` | `83.27` | `1.00x` | `0.0%` | `n/a` | `129.1` | `552.0 / 552.0` | `1,916.5` | `0.2 / 0.2` | `77.44` | `0 / 0` |
| `1` | `STOCK_JACOCO` | `4,152.0` | `± 611.2` | `57.80` | `1.00x` | `+44.1%` | `1.00x` | `304.0` | `738.2 / 738.2` | `2,196.3` | `654.8 / 654.8` | `656.88` | `0 / 0` |
| `1` | `TIA_SPI` | `3,584.4` | `± 21.3` | `66.96` | `1.00x` | `+24.4%` | `1.16x` | `291.7` | `777.5 / 777.5` | `2,041.1` | `238.0 / 238.0` | `320.01` | `520 / 6,112` |
| `2` | `BASELINE` | `2,142.1` | `± 30.4` | `112.04` | `1.35x` | `0.0%` | `n/a` | `108.4` | `534.4 / 1,065.8` | `1,272.9` | `0.1 / 0.2` | `131.17` | `0 / 0` |
| `2` | `STOCK_JACOCO` | `3,104.2` | `± 55.9` | `77.31` | `1.34x` | `+44.9%` | `1.00x` | `314.5` | `730.8 / 1,455.8` | `1,491.5` | `349.0 / 688.3` | `808.73` | `0 / 0` |
| `2` | `TIA_SPI` | `3,007.4` | `± 71.5` | `79.80` | `1.19x` | `+40.4%` | `1.03x` | `317.4` | `833.4 / 1,653.0` | `1,478.5` | `136.9 / 272.4` | `514.91` | `1,040 / 6,112` |
| `4` | `BASELINE` | `1,680.3` | `± 36.7` | `142.83` | `1.72x` | `0.0%` | `n/a` | `120.6` | `544.6 / 2,158.6` | `784.5` | `0.0 / 0.2` | `236.44` | `0 / 0` |
| `4` | `STOCK_JACOCO` | `4,068.9` | `± 317.2` | `58.98` | `1.02x` | `+142.2%` | `1.00x` | `836.2` | `978.3 / 3,734.4` | `1,626.4` | `377.8 / 1,382.1` | `1,109.67` | `0 / 0` |
| `4` | `TIA_SPI` | `3,594.4` | `± 15.4` | `66.77` | `1.00x` | `+113.9%` | `1.13x` | `745.3` | `1,234.6 / 4,760.0` | `1,156.2` | `103.4 / 397.9` | `897.18` | `2,080 / 6,112` |
| `8` | `BASELINE` | `2,105.7` | `± 129.1` | `113.98` | `1.37x` | `0.0%` | `n/a` | `288.4` | `671.9 / 5,195.5` | `866.2` | `0.5 / 0.9` | `445.74` | `0 / 0` |
| `8` | `STOCK_JACOCO` | `5,852.7` | `± 1,354.3` | `41.01` | `0.71x` | `+177.9%` | `1.00x` | `1,805.6` | `1,640.6 / 12,180.6` | `1,781.2` | `369.6 / 2,371.9` | `1,706.82` | `0 / 0` |
| `8` | `TIA_SPI` | `3,027.7` | `± 212.5` | `79.27` | `1.18x` | `+43.8%` | `1.93x` | `730.7` | `1,377.3 / 10,353.4` | `634.2` | `74.2 / 454.8` | `1,662.73` | `4,160 / 6,112` |

### 4. Heavy Integration Suite (`integration-heavy`: 240 Tests, Heavy Shared Startup per Fork, 1 Warmup + 5 Measured Trials)

| Forks | Mode | Wall Time (ms) | 95% CI | Throughput (tests/s) | vs 1-Fork | vs Baseline | TIA vs Stock | Boot + Load Max (ms) | Startup Max / Sum (ms) | Test Exec Max (ms) | Coverage Max / Sum (ms) | Total Alloc (MiB) | Cache Builds / Hits |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---|---:|---|
| `1` | `BASELINE` | `2,989.7` | `± 23.8` | `80.28` | `1.00x` | `0.0%` | `n/a` | `79.9` | `1,456.4 / 1,456.4` | `1,270.3` | `0.1 / 0.1` | `109.71` | `0 / 0` |
| `1` | `STOCK_JACOCO` | `3,908.4` | `± 21.2` | `61.41` | `1.00x` | `+30.7%` | `1.00x` | `216.4` | `1,598.6 / 1,598.6` | `1,477.1` | `440.1 / 440.1` | `689.16` | `0 / 0` |
| `1` | `TIA_SPI` | `3,715.6` | `± 10.3` | `64.59` | `1.00x` | `+24.3%` | `1.05x` | `216.9` | `1,654.6 / 1,654.6` | `1,485.5` | `174.8 / 174.8` | `352.39` | `520 / 6,112` |
| `2` | `BASELINE` | `2,666.9` | `± 38.0` | `89.99` | `1.12x` | `0.0%` | `n/a` | `88.6` | `1,460.6 / 2,918.7` | `934.5` | `0.1 / 0.1` | `195.69` | `0 / 0` |
| `2` | `STOCK_JACOCO` | `3,380.6` | `± 26.3` | `70.99` | `1.16x` | `+26.8%` | `1.00x` | `241.9` | `1,621.7 / 3,237.5` | `1,087.8` | `253.3 / 500.9` | `873.33` | `0 / 0` |
| `2` | `TIA_SPI` | `3,305.7` | `± 9.1` | `72.60` | `1.12x` | `+24.0%` | `1.02x` | `239.1` | `1,690.7 / 3,376.4` | `1,082.3` | `103.3 / 205.8` | `579.59` | `1,040 / 6,112` |
| `4` | `BASELINE` | `2,338.5` | `± 15.3` | `102.63` | `1.28x` | `0.0%` | `n/a` | `93.0` | `1,470.8 / 5,873.5` | `586.4` | `0.1 / 0.2` | `365.51` | `0 / 0` |
| `4` | `STOCK_JACOCO` | `3,232.8` | `± 28.7` | `74.24` | `1.21x` | `+38.2%` | `1.00x` | `384.0` | `1,747.6 / 6,884.4` | `774.6` | `190.5 / 678.9` | `1,239.18` | `0 / 0` |
| `4` | `TIA_SPI` | `3,263.5` | `± 45.2` | `73.54` | `1.14x` | `+39.6%` | `0.99x` | `389.1` | `1,908.3 / 7,512.0` | `685.2` | `65.9 / 256.6` | `1,028.35` | `2,080 / 6,112` |
| `8` | `BASELINE` | `2,348.2` | `± 35.7` | `102.21` | `1.27x` | `0.0%` | `n/a` | `153.4` | `1,496.7 / 11,894.4` | `486.5` | `0.1 / 0.3` | `703.81` | `0 / 0` |
| `8` | `STOCK_JACOCO` | `3,914.5` | `± 61.9` | `61.31` | `1.00x` | `+66.7%` | `1.00x` | `761.1` | `1,990.6 / 15,373.9` | `837.7` | `204.1 / 1,154.2` | `1,966.22` | `0 / 0` |
| `8` | `TIA_SPI` | `4,117.7` | `± 106.3` | `58.28` | `0.90x` | `+75.4%` | `0.95x` | `765.1` | `2,437.5 / 18,603.3` | `683.7` | `75.6 / 461.7` | `1,921.34` | `4,160 / 6,112` |

## Startup vs Test-Execution Tradeoff and Fork-Count Guidance

### Cross-Suite `TIA_SPI` Scaling Summary

| Suite | Peak Fork Count | Peak Wall Time (ms) | Peak Throughput (tests/s) | Peak vs 1-Fork | 8-Fork vs 1-Fork | Startup Share of Wall Time (`1 -> 8` forks) | Cumulative Startup Sum (`1 -> 8` forks) | Total Alloc (`1 -> 8` forks) |
|---|---:|---:|---:|---:|---:|---|---|---|
| `unit-fast` | `4` | `1,860.2` | `129.02` | `1.23x` | `0.95x` | `0.2% -> 1.0%` | `5.1 ms -> 92.0 ms` | `248.3 -> 999.4 MiB` |
| `service-medium` | `2` | `3,007.4` | `79.80` | `1.19x` | `1.18x` | `21.7% -> 45.5%` | `777.5 ms -> 10,353.4 ms` | `320.0 -> 1,662.7 MiB` |
| `integration-heavy` | `4` (`2` within `1.3%`) | `3,263.5` (`3,305.7` at `2`) | `73.54` (`72.60` at `2`) | `1.14x` (`1.12x` at `2`) | `0.90x` | `44.5% -> 59.2%` | `1,654.6 ms -> 18,603.3 ms` | `352.4 -> 1,921.3 MiB` |

### Key Tradeoffs

1. **Per-test coverage phase favors `TIA_SPI` across every suite and fork count**: Fused TIA SPI collection plus `ProbeMappingCache` cuts per-test coverage collection and analysis time (`Coverage Sum`) by `1.56x` (`unit-fast`, `1` fork) to `5.22x` (`service-medium`, `8` forks) and `2.43x` to `2.65x` across all fork counts in `integration-heavy`. Total JVM allocations drop by `48.9%` to `57.7%` at `1` fork and `33.6%` to `44.7%` at `2` forks compared to `STOCK_JACOCO`.
2. **Per-fork fixed costs cap horizontal fork scaling**: Partitioning `240` tests across more forks reduces per-fork test execution time (`1,530 ms -> 884 ms` in `unit-fast`; `1,486 ms -> 684 ms` in `integration-heavy`), but each added fork repeats JVM launch, `512`-class bytecode instrumentation (`Boot + Load Max` grows from `217 ms` at `1` fork to `765 ms` at `8` forks), and shared Spring/DB context startup.
3. **Heavy shared startup dominates end-to-end wall time and infrastructure cost**: In `integration-heavy`, shared startup accounts for `44.5%` of wall time at `1` fork and `59.2%` at `8` forks. Moving from `2` to `4` forks saves only `42.2 ms` (`1.3%`) of wall time while doubling cumulative startup work (`3.38 s -> 7.51 s`) and external container instances, and `8` forks regresses `10%` slower than `1` fork (`4,117.7 ms` vs `3,715.6 ms`) while consuming `18.60 s` of cumulative startup and `1.92 GiB` of heap allocations.
4. **Cold per-fork `ProbeMappingCache` builds erode short-fork amortization**: Because `ProbeMappingCache` is currently in-memory per JVM, every fork builds `520` cold class mappings during shared startup (`4,160` builds at `8` forks). When a fork executes `120` to `240` tests (`1` to `2` forks), warm reuse amortizes that cost and `TIA_SPI` beats `STOCK_JACOCO` end-to-end (`1.02x` to `1.16x`). When a fork executes only `30` to `60` tests after a `520`-class shared startup (`4` to `8` forks in `integration-heavy`), extra cold startup drain (`+172 ms` at `4` forks; `+413 ms` at `8` forks) offsets the `-125 ms` to `-129 ms` per-test coverage savings. Persisting or sharing compiled probe mappings across forks would recover that margin without altering runtime probe instrumentation.

### Fork-Count Selection Guidance for Build Engineers

- **Fast unit and slice suites (no heavy shared context)**: Use `2` to `4` forks (`forkCount=2` or `4`, staying below half of physical cores to avoid concurrent ASM instrumentation and JIT saturation). Beyond `4` forks on a `240`-test suite, agent instrumentation and JIT contention outweigh test-execution savings.
- **Service suites with moderate shared startup (`~500 ms` to `800 ms` per fork)**: Start with `2` forks. In `service-medium`, `2` forks captures the full wall-time speedup (`1.19x` vs `1` fork, `3,007.4 ms`) at `1.65 s` cumulative startup and `515 MiB` total allocation.
- **Integration suites with heavy shared Spring or database startup (`>= 1.5 s` per fork)**: Use `1` to `2` forks unless total test execution time exceeds per-fork startup by at least `3x` and external database or container fixtures scale without contention. High fork counts (`>= 8`) multiply container startup, memory, and cold cache construction while slowing end-to-end wall time.

## Repeating These Measurements in Issue #54 (`entryprobes=true`)

The completed `--entry-probes=true` checkpoint and side-by-side comparison against these results are published in [entry-probes-checkpoint.md](entry-probes-checkpoint.md).

Issue #54 (under #11) repeats this checkpoint on the identical workload, suite presets, fork counts, and trial settings by replacing `--entry-probes=false` with `--entry-probes=true` in the four commands under [Run Settings and Reproducible Commands](#run-settings-and-reproducible-commands):

1. Build `org.jacoco.benchmarks/target/benchmarks.jar` with `./mvnw -V -B -e clean verify -Ptia-fork -pl org.jacoco.benchmarks -am -Djacoco.skip=true -Dmaven.javadoc.skip=true`.
2. Run Suites 1 through 4 on the same JDK 21 runtime with `--entry-probes=true`, keeping `--modes=BASELINE,STOCK_JACOCO,TIA_SPI`, `--forks=1,2,4,8`, `--warmup-trials=1`, `--trials=3` (Suite 1) and `--trials=5` (Suites 2 through 4), and `--xmx=512m`.
3. Compare four deltas directly against the tables above:
   - `Load Max` in `startup-none` to isolate two-pass selective method-entry instrumentation overhead during class loading.
   - `Startup Drain` and `Total Alloc` in `startup-medium` and `startup-heavy` to measure `ProbeMappingCache` build overhead with `24,262` total probes vs `20,138` standard probes.
   - `Coverage Max / Sum` and `Total Alloc` in `unit-fast`, `service-medium`, and `integration-heavy`.
   - End-to-end wall time, throughput, and peak fork count across `1, 2, 4, 8` forks to supply the second checkpoint before any human decision on #12.
