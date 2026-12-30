# JaCoCo TIA Fork Changelog

This changelog tracks changes on `tia/main` in `eoliphan/jacoco` relative to upstream `jacoco/jacoco` (`master`, `0.8.17-SNAPSHOT`).
Upstream changes remain tracked in [org.jacoco.doc/docroot/doc/changes.html](org.jacoco.doc/docroot/doc/changes.html).

## Unreleased (`tia/main`, synced with upstream `540d3fc3`)

### Compatibility and Build Modes

- Preserved upstream default build compatibility: without `-Ptia-fork`, Maven compiles with `bytecode.version=1.5` (`J2SE-1.5`), runs `animal-sniffer`, and leaves stock JaCoCo agent, JMX `IAgent`, and `.exec` behavior unchanged.
- Added opt-in Java 21 LTS Maven profile `-Ptia-fork` (`org.jacoco.build/pom.xml`, PR `#14`, `#59`):
  - Activates Java 21 compilation (`JavaSE-21`), `src-java21/` source roots (such as `ProbeScannerJava21`), and companion modules `org.jacoco.tia` and `org.jacoco.tia.test`.
  - Disables `animal-sniffer` only when `-Ptia-fork` is active.
  - Verified in dual-mode CI (JDK 21 and JDK 25, upstream default and `-Ptia-fork`) via `.github/workflows/tia-ci.yml`.
- Synced upstream `jacoco/jacoco:master` through `540d3fc3` (`#2417`, `#2418`, `#2419`, `#2420`, PR `#100`), including `maven-surefire-plugin` `3.7.0` and upstream `org.jacoco.benchmarks` additions.

### Core and Agent Runtime Additions (Opt-In)

- **Opt-in tail-appended method-entry probes** (`entryprobes=true`, default `false`; PRs `#72`, `#74`, `#77`, `#78`, `#87`, `#95`):
  - Added `AgentOptions.ENTRYPROBES` (`entryprobes=true`) and `MethodProbesVisitor.visitEntryProbe(int)` to capture implicit-exception method entries (such as uncaught `NullPointerException`, `ArithmeticException`, `ArrayIndexOutOfBoundsException`, `ClassCastException`, or first-line callee throws) before standard probes execute.
  - Appends entry probes to the tail of each class's probe array (`[0..N_std-1 | N_std..N_std+M_entry-1]`), preserving probe-ID alignment with stock `Analyzer` and `.exec` reports.
  - Skips methods without code and proven-safe straight-line constant or empty returns; extends to Java 8/11 interfaces with parity across `Instrumenter`, `ProbeCounter`, and `ClassProbesAdapter`.
- **Fused single-pass collection and stable snapshots** (PRs `#71`, `#76`, `#79`):
  - Added `RuntimeData.collectHitsAndReset` with single-pass hit scanning (`ProbeScanner` / Java 21 `ProbeScannerJava21`), zero-fill skipping on unhit classes, lock release before consumer callbacks, and `volatile` visibility on `RuntimeData.sessionId`.
  - Added explicit `CollectionOutcome`, `DeliveryOutcome`, `EvidenceCompleteness`, `UncertaintyScope`, and `ExecutionDataSnapshot` contracts (ADRs `0008`, `0011`, `0013`).
- **Unshaded zero-serialization in-JVM TIA SPI** (PR `#81`):
  - Exposed unshaded public `org.jacoco.agent.rt.TiaRT`, `ITiaAgent`, `TiaEvidenceSnapshot`, `TiaClassHits`, and `TiaClassLayoutProvenance` on the shaded agent JAR without modifying `IAgent` or JMX MBean parity.
- **Probe layout fingerprinting** (PRs `#75`, `#81`):
  - Added `ProbeLayoutFingerprintBuilder` and `ProbeLayoutInfo` so cached probe mappings and runtime observations validate probe semantics independently of array length (ADRs `0010`, `0014`).

### Java 21 TIA Companion Module (`org.jacoco.tia`)

- **Analysis-time `ProbeMappingCache` and disk persistence** (PRs `#75`, `#80`, `#82`, `#83`, `#85`, `#87`, `#90`, `#96`):
  - Caches `probeId -> method / line / Kotlin SMAP fragment / entry-probe` mappings across tests without repeating ASM CFG and filter analysis.
  - Added `FilterPolicy.TIA_SAFE` to retain generated-code dependency evidence (`record`, `enum`, `@Generated`) while keeping `FilterPolicy.STANDARD` aligned with stock `Analyzer` (ADR `0012`).
  - Preserves pre-filter Kotlin SMAP cross-class inline attribution (`CallerKt -> CalleeKt`) separately from filtered lines.
  - Added `ProbeMappingDiskStore` (atomic `.jpm` persistence codec with fail-closed layout validation) for cross-fork and cross-build mapping reuse.
  - Falls back safely to stock analysis on unsupported filter compositions and rejects mismatched class names, probe counts, or layout fingerprints without poisoning the cache.
- **JUnit 5 adapter and multi-JVM reconciliation** (PRs `#86`, `#88`):
  - Added `JUnit5TiaAdapter` (`TestExecutionListener`), `TiaEvidenceCollector`, and `EvidenceReconciler` with per-attempt union retention across retries (ADR `0007`) and reconciliation of expected executions against observed JVM reports (ADR `0009`).
- **External selector wire boundary (`PROTOCOL=1`)** (PR `#94`):
  - Added `ExternalProcessSelectorAdapter`, `ExternalSelectorConfig`, `MutantSelectionComparator`, and `MutantSelectionReportFormatter` with fail-closed unavailable handling (`SKIPPED_SELECTOR_UNAVAILABLE`, `passingSelectionResult=false`, ADR `0005`).

### External Selectors and Verification Scripts (`scripts/`)

- Added [scripts/tia-starter-selector.py](scripts/tia-starter-selector.py) (`PROTOCOL=1`, `0.1.0`, PR `#98`): conservative dynamic-evidence selector (`0` misses, `13/15` exact, `2/15` widened on compile-time inlined constants).
- Added [scripts/tia-moderne-prethink-selector.py](scripts/tia-moderne-prethink-selector.py) (`PROTOCOL=1`, `0.1.0+moderne-<cliVersion>`, PR `#99`): hybrid Moderne Prethink `TestMapping` + Lossless Semantic Tree (LST) + JaCoCo TIA selector (`0` misses, `15/15` exact on the declared Java/Kotlin corpus; narrowed real `spring-petclinic` compile-time constants by `78.6%` to `88.1%` and recovered runtime-proxied Spring Data JPA repository callers).
- Added [scripts/run-validation-corpus.sh](scripts/run-validation-corpus.sh) (PR `#78`): runs discovered validation suites under `-Xverify:all` with `entryprobes` both off and on.

### Formal Models, Quality Gates, and Benchmarks

- **Quint formal specifications** (`specs/tia_runtime.qnt`, `specs/probe_algebra.qnt`, PRs `#57`, `#64`, `#65`, `#68`, `#70`, `#73`, `#92`): verified in CI and replayed as ITF traces against Java runtime code.
- **Self-coverage and mutation gates**:
  - Added standalone aggregate XML self-coverage verifier (`org.jacoco.doc/self-coverage/`, `-Pself-coverage-check`, PRs `#14`, `#60`) enforcing package line and branch floors (raising `agent.rt` and `agent.rt.internal` to `85%` line coverage).
  - Added `jqwik` bytecode CFG fuzzer (`PR #77`), OpenJDK `jcstress` on `x86_64` and `arm64` (`PRs #69`, `#79`), and PIT `>= 90%` mutation gates across overall, new TIA production logic, and `ProbeMappingCache` (`PRs #67`, `#79`, `#96`).
- **Benchmarks and external validation reports** (`docs/benchmarks/`):
  - Repeated analysis (`probe-mapping-cache.md`, PR `#84`), TIA SPI collection (`tia-spi-collection.md`, PR `#89`), forked-JVM throughput (`forked-jvm-throughput.md`, PR `#93`), entry-probe checkpoint (`entry-probes-checkpoint.md`, PR `#95`), cross-fork disk cache (`forked-jvm-disk-cache.md`, PR `#97`), and external Spring Boot, Kotlin, and Moderne Prethink validation (`external-validation.md`, PRs `#98`, `#99`).

### Deferred / Gated

- **Issue `#12` (Candidate 1: opt-in in-JVM parallel test probe isolation)** remains open and `gated`. Forked-JVM disk-cache benchmarks (`PR #97`) and real-world Spring Boot and Kotlin measurements (`PR #98`) keep TIA overhead at `0.5%` to `3.2%` of total build wall time at `1` fork, so in-JVM probe isolation has not been authorized.
