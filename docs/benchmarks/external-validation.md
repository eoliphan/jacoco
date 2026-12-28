# External Selector Verification and Real-World Validation Report

This report records two external validation efforts for JaCoCo Test Impact Analysis (TIA), referencing issues #12 and #53:

1. Live verification of the starter conservative external selector ([tia-starter-selector.py](../../scripts/tia-starter-selector.py)) against the declared Java and Kotlin mutation fixture corpus (`ExternalSelectorCorpusVerificationTest`).
2. Real-world validation of JaCoCo TIA (`entryprobes=true` and `ProbeMappingDiskStore`) across three open-source Spring Boot and Kotlin repositories under `-Xverify:all` and multi-fork execution (`1`, `2`, and `4` forks).

See [forked-jvm-disk-cache.md](forked-jvm-disk-cache.md) for the synthetic forked-JVM cross-fork disk-cache benchmark.

## Gate Status for Issue #12

Issue #12 (Candidate 1 opt-in in-JVM parallel probe isolation) **remains deferred and gated**.
This report adds external selector verification evidence and real-world Spring Boot and Kotlin measurements.
It does not approve, reject, or authorize implementation of #12.
Explicit maintainer approval is required before any #12 work starts.

## Starter External Selector Verification

`scripts/tia-starter-selector.py` is an executable Python 3 starter selector that implements the `ExternalProcessSelectorAdapter` UTF-8 stdin/stdout wire protocol (`PROTOCOL=1`, version `0.1.0`, ADRs 0005 through 0009).
It validates `PROTOCOL=1` and positive integer line numbers, exiting non-zero with a stderr diagnostic on malformed input or unsupported protocol versions.

### Conservative Selection Policy

1. Select every non-`COMPLETE` test invocation (ADR-0008).
2. Match method targets (`className`, `memberName`, `memberDescriptor`) against `DIRECT_METHOD`, `SHARED_METHOD`, `UNRESOLVED_METHOD`, and `ENTERED_METHOD` evidence.
3. Match line targets (`className`, `changedLines`) against `INLINE_FRAGMENT` evidence whose SMAP source path matches `className` (including Kotlin `*Kt` facade classes and inner classes) with overlapping lines, plus any invocation that hit `className`.
4. Conservatively widen non-method symbol targets without line numbers (such as compile-time inlined constants or source-only annotations) to all invocations, because dynamic bytecode evidence alone cannot observe inlined literals.

### Reproducible Verification Command

Package the agent and test modules on JDK 21, then run `ExternalSelectorCorpusVerificationTest` against `scripts/tia-starter-selector.py`:

```bash
JAVA_21="${JAVA_21:?set JAVA_21 to a JDK 21 home}"

JAVA_HOME="$JAVA_21" PATH="$JAVA_21/bin:$PATH" ./mvnw -V -B -e test-compile package -Ptia-fork \
  -pl org.jacoco.agent,org.jacoco.tia.test -am \
  -DskipTests -Djacoco.skip=true -Dmaven.javadoc.skip=true

JAVA_HOME="$JAVA_21" PATH="$JAVA_21/bin:$PATH" ./mvnw -B -e test -Ptia-fork \
  -pl org.jacoco.tia.test \
  -Dtest=ExternalSelectorCorpusVerificationTest \
  -Djacoco.skip=true \
  -Dtia.selector.name=tia-starter-selector \
  -Dtia.selector.version=0.1.0 \
  -Dtia.selector.command="$(pwd)/scripts/tia-starter-selector.py" \
  -Dtia.selector.config.policy=conservative-evidence-v1 \
  -Dtia.mutation.report.dir=target/tia-starter-selector-report
```

Running `ExternalSelectorCorpusVerificationTest` without `-Dtia.selector.command` preserves the `#53` soundness contract: the report records `SKIPPED_SELECTOR_UNAVAILABLE` with `passingSelectionResult=false`, and JUnit visibly skips the test.

### Declared Corpus Results

Verification ran on corpus `jacoco-tia-java-kotlin-fixtures-v1` (`corpus-sha256:f80e353767d0495c`, `26` declared fixtures):

| Metric | Verified Result |
|---|---|
| Status | `PASSED` |
| Passing Selection Result | `true` |
| Selection Misses | `0` |
| Total Mutants | `21` |
| Killed | `15` |
| Survived | `2` |
| Invalid | `2` |
| Demonstrated Equivalent | `2` |
| Exact `selected == killedBy` (killed mutants) | `13 / 15` |
| Conservatively widened (killed mutants) | `2 / 15` |

- **Exact matches (`13/15` killed mutants)**: Java and Kotlin shared container initialization (`SHARED_METHOD`), runtime constants, Java records and Kotlin data classes, generated annotations, joined async workers, implicit exceptions via method-entry probes (`ENTERED_METHOD`: `java-implicit-npe`, `kotlin-implicit-div-zero`), and Kotlin SMAP inline attribution (`INLINE_FRAGMENT`: `kotlin-inline-callee-scale`).
- **Conservative widening (`2/15` killed mutants)**: `java-inlined-constant` and `kotlin-inlined-constant` widened to all `22` test invocations with `0` selection misses.

### Downstream Validation Note (Moderne Prethink)

`scripts/tia-starter-selector.py` is a starter dynamic-evidence selector, not Moderne Prethink.
Real downstream validation against Moderne Prethink remains a separate step in an environment with a valid Moderne license.
In that environment, Moderne Prethink's static Lossless Semantic Tree (LST) dependency graph is expected to narrow the compile-time constant and source-annotation widening cases while maintaining `0` selection misses on the same `ExternalProcessSelectorAdapter` v1 protocol.

## Real-World Open-Source Spring Boot and Kotlin Validation

### Host and Pinned Repositories

All runs executed on Apple M4 Max (`16` cores, `64 GiB` RAM, `aarch64`), macOS `26.5.2`, Eclipse Temurin `21.0.11+10-LTS`, with Docker active for Testcontainers.

| Repository | Pinned Commit | Stack and Build Tool | Tests | App Classes | Notes |
|---|---|---|---:|---:|---|
| `spring-projects/spring-petclinic` | `3be767b` | Spring Boot `4.2.0`, Java 17 target on JDK 21, JPA/Hibernate, H2, MySQL (`mysql:26.10`) and Postgres Testcontainers, Mockito, Maven Surefire | `84` | `43` | Real Docker Testcontainers tests |
| `spring-petclinic/spring-petclinic-kotlin` | `a2a8457` | Spring Boot `4.2.1`, Kotlin `2.5.0`, SpringMockK `5.0.1`, JPA, Gradle `9.9.4` | `54` | `38` | `139` real Kotlin SMAP inline fragments |
| `spring-petclinic/spring-petclinic-rest` | `04e7c08` | Spring Boot `4.2.0`, MapStruct `1.6.3`, OpenAPI Generator `7.28.0`, Spring Security, H2/HSQLDB/JPA/Spring Data JPA, Mockito, Maven Surefire | `335` | `91` | Generated DTOs, mappers, Spring CGLIB proxies |

### Bytecode Safety and Runtime-Generated Proxy Finding

Every repository ran under strict JVM bytecode verification (`-Xverify:all`) with `entryprobes=true`.
All `473/473` tests passed with `0` JVM crashes and `0` stock fallbacks.

When runtime-generated proxies and mocks inside the application package were not excluded, TIA class resolution could not read their bytecode from disk and recorded `INVALID_CLASS_BYTES`, marking affected invocations incomplete:

| Repository | Proxy Exclusion | Complete Invocations | Unresolved Classes | Unresolved Events | Entered Methods | Inline Fragments |
|---|---|---:|---:|---:|---:|---:|
| `spring-petclinic` | Off | `40 / 84` (`47.6%`) | `3` (Mockito mocks) | `58` | `1,898` | `0` |
| `spring-petclinic` | On | `84 / 84` (`100.0%`) | `0` | `0` | `1,898` | `0` |
| `spring-petclinic-kotlin` | Off | `21 / 54` (`38.9%`) | `8` (MockK/ByteBuddy subclasses) | `122` | `1,282` | `139` |
| `spring-petclinic-kotlin` | On | `54 / 54` (`100.0%`) | `0` | `0` | `1,282` | `139` |
| `spring-petclinic-rest` | Off | `25 / 335` (`7.5%`) | `27` (Spring CGLIB proxies and Mockito mocks) | `4,258` | `11,508` | `0` |
| `spring-petclinic-rest` | On | `335 / 335` (`100.0%`) | `0` | `0` | `11,508` | `0` |

With runtime-generated proxy exclusion enabled, evidence completeness reached `100%` across all three repositories (`473/473` `COMPLETE`, `0` unresolved classes, `0` stock fallbacks).

**Integration guidance**: exclude runtime-generated proxy and mock class patterns (`$$SpringCGLIB$$`, `$$EnhancerBySpringCGLIB$$`, `$HibernateProxy$`, `$MockitoMock$`, `$Subclass`) using `-javaagent` `excludes` or `JUnit5TiaAdapter.Builder.classNameFilter(...)`.

### Multi-Fork Scaling and Cross-Fork Disk-Cache Results

Each repository ran across `1`, `2`, and `4` parallel forks with `2` measured trials per mode (`baseline`, `stock`, `tia_mem`, `tia_disk_cold`, `tia_disk_warm`), `entryprobes=true`, and runtime-generated proxy exclusion enabled.
Every TIA run recorded `100%` complete invocations (`84`, `54`, and `335` tests respectively), `0` unresolved classes, `0` stock fallbacks, and `0` disk invalidations.

For Maven Surefire reused forks that execute multiple `TestPlan`s per JVM, per-fork metrics take the latest `fork-*.properties` report per unique PID so cumulative per-JVM counters are not double-counted.
Tables below report two-trial means (`wallMs` for end-to-end build wall time; `tiaOhMs`, cache counters, and `allocMiB` summed across the active fork JVMs).

#### 1. `spring-projects/spring-petclinic` (`84` Tests, `43` Classes)

| Forks | Mode | `wallMs` | `tiaOhMs` | `cacheBuilds` | `cacheDiskHits` | `cacheDiskWrites` | `cacheDiskInvalidations` | `allocMiB` |
|---:|---|---:|---:|---:|---:|---:|---:|---:|
| `1` | `baseline` | `18,299.5` | `-` | `-` | `-` | `-` | `-` | `-` |
| `1` | `stock` | `17,950.0` | `-` | `-` | `-` | `-` | `-` | `-` |
| `1` | `tia_mem` | `19,098.7` | `118.5` | `43.0` | `0.0` | `0.0` | `0` | `1,577.9` |
| `1` | `tia_disk_cold` | `19,093.8` | `132.3` | `43.0` | `0.0` | `43.0` | `0` | `1,585.3` |
| `1` | `tia_disk_warm` | `18,510.2` | `88.9` | `0.0` | `43.0` | `0.0` | `0` | `1,570.5` |
| `2` | `baseline` | `16,070.4` | `-` | `-` | `-` | `-` | `-` | `-` |
| `2` | `stock` | `16,001.2` | `-` | `-` | `-` | `-` | `-` | `-` |
| `2` | `tia_mem` | `16,290.5` | `178.5` | `55.0` | `0.0` | `0.0` | `0` | `2,213.6` |
| `2` | `tia_disk_cold` | `16,759.0` | `251.4` | `43.0` | `12.0` | `43.0` | `0` | `2,217.5` |
| `2` | `tia_disk_warm` | `16,432.0` | `150.3` | `0.0` | `55.0` | `0.0` | `0` | `2,213.0` |
| `4` | `baseline` | `16,362.7` | `-` | `-` | `-` | `-` | `-` | `-` |
| `4` | `stock` | `25,745.3` | `-` | `-` | `-` | `-` | `-` | `-` |
| `4` | `tia_mem` | `16,854.9` | `409.8` | `75.0` | `0.0` | `0.0` | `0` | `3,249.8` |
| `4` | `tia_disk_cold` | `16,835.1` | `406.3` | `43.5` | `31.5` | `43.5` | `0` | `3,251.0` |
| `4` | `tia_disk_warm` | `16,212.0` | `245.5` | `0.0` | `77.0` | `0.0` | `0` | `3,225.9` |

Note: `spring-petclinic` `4`-fork `stock` trial 1 took `34,713.1 ms` due to Testcontainers startup variance (trial 2 took `16,777.5 ms`).

#### 2. `spring-petclinic/spring-petclinic-kotlin` (`54` Tests, `38` Classes, `139` Inline Fragments)

| Forks | Mode | `wallMs` | `tiaOhMs` | `cacheBuilds` | `cacheDiskHits` | `cacheDiskWrites` | `cacheDiskInvalidations` | `allocMiB` |
|---:|---|---:|---:|---:|---:|---:|---:|---:|
| `1` | `baseline` | `9,345.7` | `-` | `-` | `-` | `-` | `-` | `-` |
| `1` | `stock` | `9,795.2` | `-` | `-` | `-` | `-` | `-` | `-` |
| `1` | `tia_mem` | `10,350.9` | `154.7` | `38.0` | `0.0` | `0.0` | `0` | `1,154.7` |
| `1` | `tia_disk_cold` | `9,964.6` | `131.9` | `38.0` | `0.0` | `38.0` | `0` | `1,135.8` |
| `1` | `tia_disk_warm` | `10,906.7` | `95.7` | `0.0` | `38.0` | `0.0` | `0` | `1,143.4` |
| `2` | `baseline` | `9,130.9` | `-` | `-` | `-` | `-` | `-` | `-` |
| `2` | `stock` | `10,384.8` | `-` | `-` | `-` | `-` | `-` | `-` |
| `2` | `tia_mem` | `10,323.0` | `169.4` | `51.0` | `0.0` | `0.0` | `0` | `1,737.0` |
| `2` | `tia_disk_cold` | `9,515.9` | `206.4` | `38.0` | `13.0` | `38.0` | `0` | `1,711.3` |
| `2` | `tia_disk_warm` | `9,428.0` | `104.0` | `0.0` | `51.0` | `0.0` | `0` | `1,707.7` |
| `4` | `baseline` | `10,537.3` | `-` | `-` | `-` | `-` | `-` | `-` |
| `4` | `stock` | `10,726.2` | `-` | `-` | `-` | `-` | `-` | `-` |
| `4` | `tia_mem` | `10,279.9` | `278.2` | `65.0` | `0.0` | `0.0` | `0` | `2,591.1` |
| `4` | `tia_disk_cold` | `10,464.8` | `376.5` | `38.0` | `27.0` | `38.0` | `0` | `2,592.3` |
| `4` | `tia_disk_warm` | `10,105.5` | `162.5` | `0.0` | `65.0` | `0.0` | `0` | `2,566.1` |

#### 3. `spring-petclinic/spring-petclinic-rest` (`335` Tests, `91` Classes)

| Forks | Mode | `wallMs` | `tiaOhMs` | `cacheBuilds` | `cacheDiskHits` | `cacheDiskWrites` | `cacheDiskInvalidations` | `allocMiB` |
|---:|---|---:|---:|---:|---:|---:|---:|---:|
| `1` | `baseline` | `8,709.6` | `-` | `-` | `-` | `-` | `-` | `-` |
| `1` | `stock` | `8,537.2` | `-` | `-` | `-` | `-` | `-` | `-` |
| `1` | `tia_mem` | `8,610.7` | `322.1` | `91.0` | `0.0` | `0.0` | `0` | `2,365.4` |
| `1` | `tia_disk_cold` | `8,578.7` | `358.3` | `91.0` | `0.0` | `91.0` | `0` | `2,366.3` |
| `1` | `tia_disk_warm` | `8,412.5` | `270.3` | `0.0` | `91.0` | `0.0` | `0` | `2,347.8` |
| `2` | `baseline` | `7,984.7` | `-` | `-` | `-` | `-` | `-` | `-` |
| `2` | `stock` | `8,215.4` | `-` | `-` | `-` | `-` | `-` | `-` |
| `2` | `tia_mem` | `8,631.3` | `475.6` | `134.0` | `0.0` | `0.0` | `0` | `3,541.1` |
| `2` | `tia_disk_cold` | `8,500.5` | `511.3` | `91.0` | `43.5` | `91.0` | `0` | `3,469.3` |
| `2` | `tia_disk_warm` | `8,399.1` | `362.3` | `0.0` | `134.0` | `0.0` | `0` | `3,524.1` |
| `4` | `baseline` | `8,843.2` | `-` | `-` | `-` | `-` | `-` | `-` |
| `4` | `stock` | `9,699.5` | `-` | `-` | `-` | `-` | `-` | `-` |
| `4` | `tia_mem` | `9,652.6` | `858.4` | `175.0` | `0.0` | `0.0` | `0` | `4,836.1` |
| `4` | `tia_disk_cold` | `9,840.2` | `891.5` | `91.0` | `86.0` | `91.0` | `0` | `4,825.3` |
| `4` | `tia_disk_warm` | `9,419.8` | `576.8` | `0.0` | `177.5` | `0.0` | `0` | `4,876.2` |

### Summary and Implications for Issue #12

1. **Low share of build wall time**: At `1` fork, warm disk-cached TIA collection and resolution costs `88.9 ms` (`0.48%` of wall time) on `spring-petclinic`, `95.7 ms` (`0.88%`) on `spring-petclinic-kotlin`, and `270.3 ms` (`3.21%`) on `spring-petclinic-rest` (`80.2` to `272.5 ms` across individual trials).
2. **Cross-fork disk cache cuts TIA overhead with zero invalidations**: Across `1`, `2`, and `4` forks, `tia_disk_warm` reduces cumulative TIA overhead (`tiaOhMs`) relative to `tia_mem` by `15.8%` to `41.6%` on two-trial means (`15.8%` to `40.1%` on `spring-petclinic`, `38.2%` to `41.6%` on `spring-petclinic-kotlin`, and `16.1%` to `32.8%` on `spring-petclinic-rest`, and up to `56.8%` relative to `tia_disk_cold`), with `0` mapping builds and `0` disk invalidations.
3. **Cold disk cache shares mappings across forks**: At `4` forks, `tia_disk_cold` reuses `27.0` to `86.0` `.jpm` entries across concurrent forks (`41.5%` to `48.6%` of total class-mapping loads) with `0` disk invalidations.
4. **Decision impact for #12**: In real Spring Boot and Testcontainers test suites, Spring context startup, container boot, and test execution dominate total wall time while TIA overhead stays at `0.5%` to `3.2%` (`1` fork). These results support keeping issue #12 deferred and gated.
