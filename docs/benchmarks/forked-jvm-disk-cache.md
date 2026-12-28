# Forked-JVM Cross-Fork Disk Cache Reuse Report

This report records reproducible end-to-end forked-JVM throughput measurements for cross-fork `ProbeMappingDiskStore` reuse (issue #34) wired into `ForkedJvmThroughputRunner` and `ForkedJvmWorker` under selective method-entry probes (`--entry-probes=true`, refs #12, #34, #54).
It compares in-memory per-fork caching (`none`), concurrent cold-cache sharing per trial (`cold`), and pre-populated warm disk-cache reuse (`warm`) alongside same-run `BASELINE` and `STOCK_JACOCO` runs across `1`, `2`, `4`, and `8` parallel forked JVMs.

## Gate Status for Issue #12

Issue #12 (Candidate 1 opt-in in-JVM parallel probe isolation) **remains deferred and gated**.
This report measures how much cold mapping-build cost `#34` cross-fork disk caching recovers without changing runtime probe instrumentation.
It does not approve, reject, or authorize implementation of #12.
Explicit maintainer approval is required before any #12 work starts.
For real-world Spring Boot and Kotlin validation and starter external selector verification, see [external-validation.md](external-validation.md).

## Key Findings (Non-Blocking)

- **Zero disk invalidations across the full matrix**: Every `cold` and `warm` trial across `startup-heavy`, `service-medium`, and `integration-heavy` (`1`, `2`, `4`, and `8` forks) recorded `0` disk invalidations, `0` unresolved classes, and `0` stock fallbacks. Every `warm` fork loaded all `520` active classes from `.jpm` files with `0` mapping builds (`520`, `1,040`, `2,080`, and `4,160` disk hits per trial).
- **Startup drain drops by `44%` to `69%` with a warm disk cache**: `TIA_SPI` (`warm`) cuts `startup_drainMs` relative to `TIA_SPI` (`none`) by `44.4%` to `47.6%` at `1` fork, `46.3%` to `49.2%` at `2` forks, `51.9%` to `69.3%` at `4` forks, and `64.9%` to `69.4%` at `8` forks. At every fork count and suite, `warm` startup drain is faster than `STOCK_JACOCO`.
- **Peak throughput shifts back from `2` forks to `4` forks**: In `service-medium`, `TIA_SPI` (`warm`) peaks at `4` forks (`2,034.90 ms`, `117.94 tests/s`, `1.31x` vs `1`-fork, `1.14x` vs `STOCK_JACOCO`), improving on `none` by `-319.0 ms` (`-13.6%`). In `integration-heavy`, `TIA_SPI` (`warm`) peaks at `4` forks (`2,978.32 ms`, `80.58 tests/s`, `1.22x` vs `1`-fork, `1.10x` vs `STOCK_JACOCO`), improving on `none` by `-358.8 ms` (`-10.8%`).
- **Wall time improves up to `-19.6%` at `8` forks**: Relative to `none` at `8` forks, `warm` saves `-549.8 ms` (`-17.2%`) on `startup-heavy`, `-635.2 ms` (`-19.6%`) on `service-medium` (`1.19x` faster than `STOCK_JACOCO`), and `-630.0 ms` (`-15.1%`) on `integration-heavy` (`1.14x` faster than `STOCK_JACOCO`).
- **Heap allocations drop by `~71` to `73 MiB` per fork**: Avoiding cold `ProbeMappingCache` construction saves `71.1` to `71.7 MiB` at `1` fork, `143.8` to `144.2 MiB` at `2` forks, `285.9` to `291.5 MiB` at `4` forks, and `567.6` to `574.6 MiB` at `8` forks (`-19.1%` to `-32.3%` vs `none`, and `-15.7%` to `-59.9%` vs `STOCK_JACOCO`).
- **Concurrent cold-cache sharing breaks even at `4` forks and wins at `8` forks**: At `1` and `2` forks, `cold` adds `+125.6` to `+178.0 ms` from writing `520` to `926` `.jpm` files per trial. At `4` forks, concurrent forks share `33.6%` to `52.2%` of entries (`698.8` to `1,085.6` disk hits) and break even on `service-medium` (`-51.1 ms`) and `integration-heavy` (`-33.7 ms`). At `8` forks, forks share `75.2%` to `80.8%` of entries (`3,130.4` to `3,361.0` disk hits), beating `none` by `-277.1` to `-404.2 ms` (`-7.3%` to `-12.5%`) and cutting allocations by `395.1` to `437.8 MiB`.

## Mandatory Correctness Checks (Blocking)

Verification runs independently of benchmark timing in `ForkedJvmThroughputBenchmarkTest` under `-Xverify:all`:

- `DiskCacheMode.WARM` across `2` parallel forks (both `entryProbes=false` and `entryProbes=true`, using the explicit `1`-fork pre-warm path when `warmupTrials=0`) verifies `cacheDiskHits > 0` on every fork, `cacheBuilds == 0`, `cacheDiskWrites == 0`, `cacheDiskInvalidations == 0`, `cacheStockFallbacks == 0`, `unresolvedClasses == 0`, persistent `.jpm` files in an explicit cache directory, and bit-for-bit per-test SHA-256 parity with `STOCK_JACOCO`.
- `DiskCacheMode.COLD` across `2` parallel forks with `entryProbes=true` verifies `cacheDiskWrites > 0`, `cacheDiskInvalidations == 0`, `cacheStockFallbacks == 0`, `unresolvedClasses == 0`, positive `enteredMethods`, and bit-for-bit per-test SHA-256 parity with `STOCK_JACOCO`.
- `ForkedJvmWorker` fails closed if `stats.diskInvalidations() > 0` in `TIA_SPI` mode.
- CLI parsing tests verify `DiskCacheMode.fromCliName(...)`, `parseDiskCacheModes(...)`, and `RunSpec.validate()` guards while preserving default `--disk-cache=none` behavior for existing `#46` and `#54` commands.

## Toolchain and Host

- **Hardware**: Apple M4 Max (`16` cores, `64 GiB` RAM, `aarch64`), uncontended during all runs
- **OS**: macOS `26.5.2` (build `25F84`, `Darwin 25.5.0`)
- **Benchmark JVM**: OpenJDK `21.0.11+10-LTS` (Eclipse Temurin, OpenJDK 64-Bit Server VM, mixed mode, sharing)
- **Build JVM**: Oracle GraalVM `25.0.5.0.3+1-LTS`
- **Build / Harness**: Maven `3.10.2` (`./mvnw`), JaCoCo `0.8.17-SNAPSHOT` (`-Ptia-fork`, base commit `11bdc554`), ASM `9.11.1`, JUnit Jupiter `5.13.4`, JUnit Platform Launcher `1.13.4`
- **Synthetic SUT**: `512` generated `ServiceModule` classes (`793,008 B`, `1,548.8 B/class`) plus `8` domain/bootstrap classes (`520` active application classes; `24,262` total probes under `EntryProbePolicy.SELECTIVE`)
- **Agent Artifact**: Packaged shaded `jacocoagent.jar` extracted via `AgentJar.extractTo(...)` and code-source verified in every instrumented child JVM

## Reproducible Commands

Build and verify the `-Ptia-fork` benchmark uber-JAR:

```bash
./mvnw -V -B -e clean verify -Ptia-fork \
  -pl org.jacoco.benchmarks -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

Run the three suites sequentially on Temurin 21 (`1` warmup trial + `5` measured trials per configuration, `--entry-probes=true`, `--xmx=512m`):

```bash
JAVA_21="${JAVA_21:?set JAVA_21 to the Temurin 21 JDK home}"

for SUITE in startup-heavy service-medium integration-heavy; do
  "$JAVA_21/bin/java" -cp org.jacoco.benchmarks/target/benchmarks.jar \
    org.jacoco.tia.benchmark.forked.ForkedJvmThroughputRunner \
    --suites="$SUITE" \
    --modes=BASELINE,STOCK_JACOCO,TIA_SPI \
    --disk-cache=none,cold,warm \
    --forks=1,2,4,8 \
    --warmup-trials=1 \
    --trials=5 \
    --entry-probes=true \
    --xmx=512m \
    --java-home="$JAVA_21"
done
```

## Results

All tables below report means across `5` measured trials (`1` warmup trial prior to measurement) with two-tailed Student-t `95%` and `99.9%` confidence intervals (`df = 4`).
`BASELINE` and `STOCK_JACOCO` run once per fork count in the same matrix invocation.

### 1. Isolated Heavy Shared Startup (`startup-heavy`, `0` Tests)

| Forks | Mode | Disk Cache | `wallMs_mean` | `95% CI` | `99.9% CI` | `startup_drainMs` | `startup_maxMs` | `startup_sumMs` | `alloc_sumMiB` | `cache_builds` | `disk_hits` | `disk_writes` | `disk_inv` |
|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `1` | `BASELINE` | `none` | `1,583.75` | `± 3.14` | `± 9.75` | `0.0` | `1,453.2` | `1,453.2` | `71.04` | `0.0` | `0.0` | `0.0` | `0.0` |
| `1` | `STOCK_JACOCO` | `none` | `1,868.97` | `± 9.73` | `± 30.18` | `117.5` | `1,595.9` | `1,595.9` | `180.24` | `0.0` | `0.0` | `0.0` | `0.0` |
| `1` | `TIA_SPI` | `none` | `1,934.61` | `± 6.70` | `± 20.78` | `174.1` | `1,651.3` | `1,651.3` | `223.59` | `520.0` | `0.0` | `0.0` | `0.0` |
| `1` | `TIA_SPI` | `cold` | `2,088.80` | `± 19.14` | `± 59.38` | `319.8` | `1,797.9` | `1,797.9` | `229.16` | `520.0` | `0.0` | `520.0` | `0.0` |
| `1` | `TIA_SPI` | `warm` | `1,854.62` | `± 9.07` | `± 28.12` | `93.5` | `1,570.6` | `1,570.6` | `151.88` | `0.0` | `520.0` | `0.0` | `0.0` |
| `2` | `BASELINE` | `none` | `1,594.32` | `± 3.86` | `± 11.97` | `0.0` | `1,459.7` | `2,916.8` | `142.07` | `0.0` | `0.0` | `0.0` | `0.0` |
| `2` | `STOCK_JACOCO` | `none` | `1,929.81` | `± 10.09` | `± 31.29` | `140.6` | `1,625.2` | `3,244.4` | `360.23` | `0.0` | `0.0` | `0.0` | `0.0` |
| `2` | `TIA_SPI` | `none` | `2,007.79` | `± 17.63` | `± 54.67` | `206.4` | `1,689.3` | `3,372.0` | `447.46` | `1,040.0` | `0.0` | `0.0` | `0.0` |
| `2` | `TIA_SPI` | `cold` | `2,139.31` | `± 15.68` | `± 48.64` | `335.1` | `1,819.2` | `3,631.5` | `442.16` | `925.6` | `114.4` | `925.6` | `0.0` |
| `2` | `TIA_SPI` | `warm` | `1,916.41` | `± 38.44` | `± 119.22` | `104.9` | `1,588.9` | `3,174.8` | `303.70` | `0.0` | `1,040.0` | `0.0` | `0.0` |
| `4` | `BASELINE` | `none` | `1,617.23` | `± 4.59` | `± 14.23` | `0.0` | `1,469.5` | `5,864.5` | `284.14` | `0.0` | `0.0` | `0.0` | `0.0` |
| `4` | `STOCK_JACOCO` | `none` | `2,092.10` | `± 118.60` | `± 367.85` | `173.2` | `1,683.7` | `6,676.6` | `724.32` | `0.0` | `0.0` | `0.0` | `0.0` |
| `4` | `TIA_SPI` | `none` | `2,194.64` | `± 129.88` | `± 402.84` | `275.9` | `1,784.9` | `7,079.9` | `898.26` | `2,080.0` | `0.0` | `0.0` | `0.0` |
| `4` | `TIA_SPI` | `cold` | `2,303.55` | `± 74.78` | `± 231.94` | `391.4` | `1,903.4` | `7,565.2` | `820.12` | `1,381.2` | `698.8` | `1,381.2` | `0.0` |
| `4` | `TIA_SPI` | `warm` | `2,086.01` | `± 71.67` | `± 222.29` | `132.6` | `1,636.3` | `6,495.3` | `607.78` | `0.0` | `2,080.0` | `0.0` | `0.0` |
| `8` | `BASELINE` | `none` | `1,691.82` | `± 23.76` | `± 73.71` | `0.0` | `1,495.9` | `11,888.7` | `568.29` | `0.0` | `0.0` | `0.0` | `0.0` |
| `8` | `STOCK_JACOCO` | `none` | `2,626.28` | `± 151.52` | `± 469.95` | `346.0` | `1,986.5` | `15,413.8` | `1,451.01` | `0.0` | `0.0` | `0.0` | `0.0` |
| `8` | `TIA_SPI` | `none` | `3,204.61` | `± 35.80` | `± 111.05` | `735.5` | `2,306.0` | `17,773.3` | `1,785.32` | `4,160.0` | `0.0` | `0.0` | `0.0` |
| `8` | `TIA_SPI` | `cold` | `2,927.55` | `± 105.35` | `± 326.76` | `531.3` | `2,179.4` | `16,589.2` | `1,390.26` | `1,029.6` | `3,130.4` | `1,029.6` | `0.0` |
| `8` | `TIA_SPI` | `warm` | `2,654.84` | `± 198.64` | `± 616.10` | `258.0` | `1,897.0` | `14,488.2` | `1,217.74` | `0.0` | `4,160.0` | `0.0` | `0.0` |

### 2. Moderate Service Suite (`service-medium`, `240` Tests)

| Forks | Mode | Disk Cache | `wallMs_mean` | `95% CI` | `99.9% CI` | `startup_drainMs` | `startup_maxMs` | `startup_sumMs` | `alloc_sumMiB` | `cache_builds` | `disk_hits` | `disk_writes` | `disk_inv` |
|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `1` | `BASELINE` | `none` | `2,045.49` | `± 11.28` | `± 34.99` | `0.0` | `496.5` | `496.5` | `77.44` | `0.0` | `0.0` | `0.0` | `0.0` |
| `1` | `STOCK_JACOCO` | `none` | `2,964.39` | `± 18.24` | `± 56.56` | `121.5` | `631.5` | `631.5` | `672.14` | `0.0` | `0.0` | `0.0` | `0.0` |
| `1` | `TIA_SPI` | `none` | `2,762.19` | `± 11.83` | `± 36.69` | `175.0` | `685.1` | `685.1` | `340.84` | `520.0` | `0.0` | `0.0` | `0.0` |
| `1` | `TIA_SPI` | `cold` | `2,887.81` | `± 29.30` | `± 90.87` | `314.1` | `824.1` | `824.1` | `346.08` | `520.0` | `0.0` | `520.0` | `0.0` |
| `1` | `TIA_SPI` | `warm` | `2,660.11` | `± 26.74` | `± 82.94` | `97.3` | `609.7` | `609.7` | `269.72` | `0.0` | `520.0` | `0.0` | `0.0` |
| `2` | `BASELINE` | `none` | `1,677.73` | `± 8.07` | `± 25.04` | `0.0` | `497.3` | `993.3` | `131.23` | `0.0` | `0.0` | `0.0` | `0.0` |
| `2` | `STOCK_JACOCO` | `none` | `2,402.21` | `± 29.44` | `± 91.30` | `129.2` | `643.4` | `1,282.9` | `839.20` | `0.0` | `0.0` | `0.0` | `0.0` |
| `2` | `TIA_SPI` | `none` | `2,294.18` | `± 29.90` | `± 92.75` | `192.5` | `706.6` | `1,409.7` | `552.28` | `1,040.0` | `0.0` | `0.0` | `0.0` |
| `2` | `TIA_SPI` | `cold` | `2,467.06` | `± 30.41` | `± 94.31` | `343.7` | `862.2` | `1,718.4` | `545.94` | `923.4` | `116.6` | `923.4` | `0.0` |
| `2` | `TIA_SPI` | `warm` | `2,231.30` | `± 16.19` | `± 50.23` | `103.2` | `622.3` | `1,241.7` | `408.39` | `0.0` | `1,040.0` | `0.0` | `0.0` |
| `4` | `BASELINE` | `none` | `1,361.65` | `± 55.29` | `± 171.49` | `0.0` | `502.2` | `2,000.6` | `236.66` | `0.0` | `0.0` | `0.0` | `0.0` |
| `4` | `STOCK_JACOCO` | `none` | `2,316.59` | `± 89.77` | `± 278.44` | `227.8` | `751.9` | `2,950.9` | `1,173.12` | `0.0` | `0.0` | `0.0` | `0.0` |
| `4` | `TIA_SPI` | `none` | `2,353.95` | `± 156.56` | `± 485.57` | `347.7` | `892.2` | `3,495.9` | `972.83` | `2,080.0` | `0.0` | `0.0` | `0.0` |
| `4` | `TIA_SPI` | `cold` | `2,302.86` | `± 16.32` | `± 50.63` | `393.8` | `937.2` | `3,639.7` | `837.50` | `1,007.6` | `1,072.4` | `1,007.6` | `0.0` |
| `4` | `TIA_SPI` | `warm` | `2,034.90` | `± 27.32` | `± 84.74` | `135.4` | `667.3` | `2,590.0` | `681.36` | `0.0` | `2,080.0` | `0.0` | `0.0` |
| `8` | `BASELINE` | `none` | `1,462.42` | `± 145.77` | `± 452.11` | `0.0` | `528.1` | `4,154.7` | `445.91` | `0.0` | `0.0` | `0.0` | `0.0` |
| `8` | `STOCK_JACOCO` | `none` | `3,098.16` | `± 114.57` | `± 355.34` | `469.8` | `1,079.9` | `7,993.2` | `1,828.58` | `0.0` | `0.0` | `0.0` | `0.0` |
| `8` | `TIA_SPI` | `none` | `3,241.12` | `± 205.34` | `± 636.88` | `896.4` | `1,448.8` | `10,816.8` | `1,798.02` | `4,160.0` | `0.0` | `0.0` | `0.0` |
| `8` | `TIA_SPI` | `cold` | `2,836.89` | `± 102.47` | `± 317.83` | `548.6` | `1,182.1` | `8,674.9` | `1,363.58` | `812.2` | `3,347.8` | `812.2` | `0.0` |
| `8` | `TIA_SPI` | `warm` | `2,605.92` | `± 126.16` | `± 391.31` | `303.5` | `956.7` | `6,841.8` | `1,226.22` | `0.0` | `4,160.0` | `0.0` | `0.0` |

### 3. Heavy Integration Suite (`integration-heavy`, `240` Tests)

| Forks | Mode | Disk Cache | `wallMs_mean` | `95% CI` | `99.9% CI` | `startup_drainMs` | `startup_maxMs` | `startup_sumMs` | `alloc_sumMiB` | `cache_builds` | `disk_hits` | `disk_writes` | `disk_inv` |
|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `1` | `BASELINE` | `none` | `3,046.42` | `± 64.48` | `± 199.98` | `0.0` | `1,460.3` | `1,460.3` | `109.72` | `0.0` | `0.0` | `0.0` | `0.0` |
| `1` | `STOCK_JACOCO` | `none` | `3,955.59` | `± 13.84` | `± 42.93` | `127.9` | `1,608.0` | `1,608.0` | `704.33` | `0.0` | `0.0` | `0.0` | `0.0` |
| `1` | `TIA_SPI` | `none` | `3,764.40` | `± 23.94` | `± 74.24` | `181.3` | `1,660.7` | `1,660.7` | `372.98` | `520.0` | `0.0` | `0.0` | `0.0` |
| `1` | `TIA_SPI` | `cold` | `3,899.18` | `± 33.68` | `± 104.45` | `323.6` | `1,803.6` | `1,803.6` | `378.33` | `520.0` | `0.0` | `520.0` | `0.0` |
| `1` | `TIA_SPI` | `warm` | `3,631.94` | `± 24.47` | `± 75.89` | `95.0` | `1,573.2` | `1,573.2` | `301.64` | `0.0` | `520.0` | `0.0` | `0.0` |
| `2` | `BASELINE` | `none` | `2,657.85` | `± 17.90` | `± 55.53` | `0.0` | `1,463.3` | `2,924.3` | `195.68` | `0.0` | `0.0` | `0.0` | `0.0` |
| `2` | `STOCK_JACOCO` | `none` | `3,409.53` | `± 33.60` | `± 104.21` | `139.2` | `1,626.0` | `3,243.4` | `903.33` | `0.0` | `0.0` | `0.0` | `0.0` |
| `2` | `TIA_SPI` | `none` | `3,304.37` | `± 40.22` | `± 124.76` | `207.9` | `1,692.1` | `3,379.7` | `618.66` | `1,040.0` | `0.0` | `0.0` | `0.0` |
| `2` | `TIA_SPI` | `cold` | `3,482.35` | `± 37.16` | `± 115.26` | `336.3` | `1,823.2` | `3,642.9` | `611.18` | `917.8` | `122.2` | `917.8` | `0.0` |
| `2` | `TIA_SPI` | `warm` | `3,199.93` | `± 22.41` | `± 69.49` | `111.7` | `1,601.0` | `3,196.7` | `474.44` | `0.0` | `1,040.0` | `0.0` | `0.0` |
| `4` | `BASELINE` | `none` | `2,361.11` | `± 27.20` | `± 84.35` | `0.0` | `1,470.0` | `5,868.2` | `365.54` | `0.0` | `0.0` | `0.0` | `0.0` |
| `4` | `STOCK_JACOCO` | `none` | `3,267.32` | `± 40.13` | `± 124.47` | `230.1` | `1,733.5` | `6,832.6` | `1,298.54` | `0.0` | `0.0` | `0.0` | `0.0` |
| `4` | `TIA_SPI` | `none` | `3,337.16` | `± 42.02` | `± 130.34` | `408.4` | `1,897.1` | `7,483.8` | `1,096.32` | `2,080.0` | `0.0` | `0.0` | `0.0` |
| `4` | `TIA_SPI` | `cold` | `3,303.47` | `± 25.08` | `± 77.77` | `400.7` | `1,953.1` | `7,610.0` | `964.24` | `994.4` | `1,085.6` | `994.4` | `0.0` |
| `4` | `TIA_SPI` | `warm` | `2,978.32` | `± 15.20` | `± 47.15` | `125.4` | `1,649.3` | `6,487.6` | `810.46` | `0.0` | `2,080.0` | `0.0` | `0.0` |
| `8` | `BASELINE` | `none` | `2,373.58` | `± 87.60` | `± 271.69` | `0.0` | `1,496.6` | `11,898.1` | `703.89` | `0.0` | `0.0` | `0.0` | `0.0` |
| `8` | `STOCK_JACOCO` | `none` | `4,047.84` | `± 123.30` | `± 382.42` | `463.0` | `2,083.4` | `15,725.1` | `2,089.53` | `0.0` | `0.0` | `0.0` | `0.0` |
| `8` | `TIA_SPI` | `none` | `4,172.07` | `± 68.59` | `± 212.74` | `826.8` | `2,424.3` | `18,613.2` | `2,057.91` | `4,160.0` | `0.0` | `0.0` | `0.0` |
| `8` | `TIA_SPI` | `cold` | `3,866.88` | `± 152.33` | `± 472.47` | `561.9` | `2,187.2` | `16,617.4` | `1,620.09` | `799.0` | `3,361.0` | `799.0` | `0.0` |
| `8` | `TIA_SPI` | `warm` | `3,542.04` | `± 42.27` | `± 131.10` | `253.4` | `1,871.2` | `14,241.2` | `1,483.32` | `0.0` | `4,160.0` | `0.0` | `0.0` |

## Quantitative Analysis

### Warm Disk-Cache Savings vs In-Memory (`warm` vs `none`)

| Suite | Forks | Wall Delta (`warm` vs `none`) | Startup Drain Delta | Alloc Delta (Total / Per Fork) | `warm` vs `STOCK_JACOCO` | `warm` vs `1`-Fork |
|---|---:|---:|---:|---|---:|---:|
| `startup-heavy` | `1` | `-80.0 ms (-4.1%)` | `-80.6 ms (-46.3%)` | `-71.71 MiB (-32.1%, -71.71/fork)` | `1.01x` | `1.00x` |
| `startup-heavy` | `2` | `-91.4 ms (-4.6%)` | `-101.5 ms (-49.2%)` | `-143.76 MiB (-32.1%, -71.88/fork)` | `1.01x` | `0.97x` |
| `startup-heavy` | `4` | `-108.6 ms (-4.9%)` | `-143.3 ms (-51.9%)` | `-290.48 MiB (-32.3%, -72.62/fork)` | `1.00x` | `0.89x` |
| `startup-heavy` | `8` | `-549.8 ms (-17.2%)` | `-477.5 ms (-64.9%)` | `-567.58 MiB (-31.8%, -70.95/fork)` | `0.99x` | `0.70x` |
| `service-medium` | `1` | `-102.1 ms (-3.7%)` | `-77.7 ms (-44.4%)` | `-71.12 MiB (-20.9%, -71.12/fork)` | `1.11x` | `1.00x` |
| `service-medium` | `2` | `-62.9 ms (-2.7%)` | `-89.3 ms (-46.4%)` | `-143.89 MiB (-26.1%, -71.94/fork)` | `1.08x` | `1.19x` |
| `service-medium` | `4` | `-319.0 ms (-13.6%)` | `-212.3 ms (-61.1%)` | `-291.47 MiB (-30.0%, -72.87/fork)` | `1.14x` | `1.31x` |
| `service-medium` | `8` | `-635.2 ms (-19.6%)` | `-592.9 ms (-66.1%)` | `-571.80 MiB (-31.8%, -71.47/fork)` | `1.19x` | `1.02x` |
| `integration-heavy` | `1` | `-132.5 ms (-3.5%)` | `-86.3 ms (-47.6%)` | `-71.34 MiB (-19.1%, -71.34/fork)` | `1.09x` | `1.00x` |
| `integration-heavy` | `2` | `-104.4 ms (-3.2%)` | `-96.2 ms (-46.3%)` | `-144.22 MiB (-23.3%, -72.11/fork)` | `1.07x` | `1.14x` |
| `integration-heavy` | `4` | `-358.8 ms (-10.8%)` | `-283.0 ms (-69.3%)` | `-285.86 MiB (-26.1%, -71.46/fork)` | `1.10x` | `1.22x` |
| `integration-heavy` | `8` | `-630.0 ms (-15.1%)` | `-573.4 ms (-69.4%)` | `-574.59 MiB (-27.9%, -71.82/fork)` | `1.14x` | `1.03x` |

1. **Startup drain removal scales superlinearly under CPU contention**: On `1` fork, reading `520` verified `.jpm` files takes `93.5` to `97.3 ms` instead of `174.1` to `181.3 ms` for full ASM control-flow and filter analysis. At `4` and `8` forks, parallel forks no longer compete for CPU cores and memory bandwidth to run ASM analysis `2,080` to `4,160` times, reducing `startup_drainMs` by `212.3` to `283.0 ms` at `4` forks and `477.5` to `592.9 ms` at `8` forks.
2. **Allocation savings are linear per fork**: Every fork that loads `520` mappings from disk instead of building them in memory avoids `70.95` to `72.87 MiB` of temporary ASM and analysis allocations. At `8` forks, this eliminates more than `0.55 GiB` of heap churn per trial and brings `TIA_SPI` allocations `16.1%` to `32.9%` below `STOCK_JACOCO`.
3. **Cold disk-cache behavior crosses over between `2` and `4` forks**: On `1` fork, atomic temp-file writes for `520` `.jpm` files add `+125.6` to `+154.2 ms` and `+5.2` to `+5.6 MiB` over `none`. On `2` forks, both workers analyze classes largely in parallel, achieving only `11.0%` to `11.8%` cross-fork disk hits. On `4` forks, cross-fork hits rise to `33.6%` to `52.2%`, offsetting write I/O. On `8` forks, cross-fork hits reach `75.2%` to `80.8%` (cutting total builds from `4,160` down to `799.0` to `1,029.6`), so even a cold cache beats in-memory `none` by `-277.1` to `-404.2 ms`.
4. **Remaining per-fork costs for the `#12` decision**: Warm disk caching removes cold mapping-build overhead completely and restores peak forked-JVM throughput to `4` forks on both `service-medium` (`1.31x` vs `1`-fork) and `integration-heavy` (`1.22x` vs `1`-fork). However, `integration-heavy` still spends `6,487.6 ms` cumulative startup at `4` forks (`55.4%` of wall time) and `14,241.2 ms` at `8` forks (`52.8%` of wall time), alongside `363.5` to `802.9 ms` of two-pass class-loading instrumentation. Those irreducible per-fork costs remain the core input for the maintainer decision on #12.
