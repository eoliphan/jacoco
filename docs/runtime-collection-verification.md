# Runtime Collection and Reconciliation Verification

This document records the jcstress concurrency cases, outcome classifications, and PIT mutation scope for the runtime collection path (`#44`, parent `#9`), expected-execution evidence reconciliation (`#42`, parent `#9`), and the external selector adapter and mutant-vs-selection comparator (`#53`, parent `#11`).

For the `ProbeMappingCache` property-based verification suites and expanded PIT mutation counts (`#35`, `#36`, parent `#7`), see [probe-mapping-cache-verification.md](probe-mapping-cache-verification.md).

## jcstress Concurrency Suite

All cases live under `org.jacoco.tia.test/src/org/jacoco/tia/jcstress/` and run on both `x86_64` and `arm64` in the `Heavy Verification` workflow job (`.github/workflows/tia-ci.yml`). Outcomes are published as per-architecture workflow artifacts (`jcstress-outcomes-x86_64` and `jcstress-outcomes-arm64`).

Run locally:

```bash
./mvnw -V -B verify -Ptia-fork,jcstress \
  -pl org.jacoco.tia.test -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

### Outcome Explanations and ADR-0011 Alignment

#### `SessionIdPublicationStress`

Tests volatile release-acquire publication between a preceding probe write (`probes[0] = true`) and `RuntimeData.setSessionId("s1")` / `RuntimeData.getSessionId()`.

- `0, 0` (`ACCEPTABLE`): Reader observed initial `"<none>"` before either write became visible.
- `0, 1` (`ACCEPTABLE`): Reader observed initial `"<none>"` after the probe write became visible and before `setSessionId("s1")` became visible.
- `1, 1` (`ACCEPTABLE`): Reader observed `"s1"` and observed the preceding probe write via the volatile happens-before edge on `RuntimeData.sessionId`.
- `1, 0` (`FORBIDDEN`): Volatile `RuntimeData.sessionId` prevents observing `"s1"` without the preceding probe write.

#### `SessionIdCollectVisibilityStress`

Tests `probes[17] = true; data.setSessionId("s1")` racing with `RuntimeData.captureHitsAndReset(false)`.

- `0, 0` (`ACCEPTABLE`): Collector read `"<none>"` before the probe write became visible.
- `0, 1` (`ACCEPTABLE`): Collector read `"<none>"` after the probe write became visible and before `setSessionId("s1")`.
- `1, 1` (`ACCEPTABLE`): Collector read `"s1"` via the volatile `sessionId` load before scanning probes and captured the preceding probe hit.
- `1, 0` (`FORBIDDEN`): `captureHitsAndReset` reads volatile `sessionId` before `collectStoreHitsAndReset()`; observing `"s1"` without the prior probe hit violates happens-before.

#### `ProbeWriteVsCollectNonQuiescentStress`

Tests an already-hot class (`probes[0] = true`) with a concurrent probe write (`probes[17] = true`) racing against non-quiescent `RuntimeData.collectHitsAndReset(..., false)`. Result tuple is `(snap0, snap17, live17, metadataAndResetOk)`.

- `1, 1, 0, 1` (`ACCEPTABLE`): The racing write became visible before `probes.clone()`; both hits were captured, live probes were reset, and `EvidenceCompleteness.UNKNOWN` was reported for `UncertaintyScope.JVM`.
- `1, 0, 1, 1` (`ACCEPTABLE`): The racing write landed after `Arrays.fill(probes, false)`; `probes[0]` was preserved, `UNKNOWN` was reported, and the late write remained live for the next collection.
- `1, 0, 0, 1` (`ACCEPTABLE_INTERESTING`): Demonstrates the exact [ADR-0011](adr/0011-quiescent-collection.md) read-then-reset race window. The writer updated its cached array between `probes.clone()` and `Arrays.fill(probes, false)` while the collector held the store lock. Pre-existing `probes[0]` remained preserved, and the outcome reported `UNKNOWN` completeness for `UncertaintyScope.JVM` as ADR-0011 requires.
- `1, 1, 1, 1` (`FORBIDDEN`): Coherence forbids `probes.clone()` observing the single write while `Arrays.fill(probes, false)` leaves it set.
- `0, .*, .*, .*` (`FORBIDDEN`): Pre-existing hits must never be lost during collection.
- `1, .*, .*, 0` (`FORBIDDEN`): Non-quiescent collection must clear `probes[0]` and report `UNKNOWN` for `UncertaintyScope.JVM`.

#### `ProbeWriteVsCollectColdClassStress`

Tests an initially cold class (`probes` all `false`) with a single racing write (`probes[20] = true`) against `RuntimeData.captureHitsAndReset(false)`. Result tuple is `(capturedInSnapshot, liveProbeStillSet)`.

- `1, 0` (`ACCEPTABLE`): The write became visible before `hasHits()` and `probes.clone()`; the hit was captured and cleared.
- `0, 1` (`ACCEPTABLE`): `hasHits()` observed an unhit array and skipped `Arrays.fill`, preserving the racing write in the live array for the next collection.
- `0, 0` (`FORBIDDEN`): Skipping reset on unhit classes prevents clearing an array without capturing a single racing write.
- `1, 1` (`FORBIDDEN`): Coherence forbids capturing the single write in `probes.clone()` while `Arrays.fill` leaves it set.

#### `ProbeWriteVsCollectQuiescentStress`

Tests the positive [ADR-0011](adr/0011-quiescent-collection.md) quiescent boundary: the writer sets `probes[0] = true` and `probes[17] = true`, publishes `quiescentBoundary = true`, and stops writing. The collector runs `collectHitsAndReset(..., true, UncertaintyScope.INVOCATION)` only after observing `quiescentBoundary`. Result tuple is `(ranAtBoundary, capturedAll, liveClean, complete)`.

- `0, 0, 0, 0` (`ACCEPTABLE`): Collector checked before the writer reached the quiescent boundary and deferred collection.
- `1, 1, 1, 1` (`ACCEPTABLE`): At the quiescent boundary, collector captured every hit losslessly, reset the live array, and reported `COMPLETE` with `null` affected scope.
- `1, 0, .*, .*` (`FORBIDDEN`): ADR-0011 forbids losing any hit once writers have stopped with visible writes before collection.
- `1, 1, 0, .*` (`FORBIDDEN`): Quiescent collection must leave the live array clean when writers stay stopped through reset.
- `1, 1, 1, 0` (`FORBIDDEN`): Delivered quiescent collection from a clean interval must report `COMPLETE` with `null` affected scope.

#### `SnapshotStabilityUnderProbeWritesStress`

Tests [ADR-0013](adr/0013-snapshot-delivery.md) detached snapshot stability while a second thread mutates the live probe array and calls `RuntimeData.reset()`. Result tuple is `(intactDuringRead, mutatorRan, intactAtArbiter)`.

- `1, 0, 1` (`ACCEPTABLE`): Collector inspected the detached snapshot before the mutator observed publication; the snapshot remained intact.
- `1, 1, 1` (`ACCEPTABLE`): Mutator overwrote live probes and reset `RuntimeData` concurrently with inspection; the detached snapshot remained immutable.
- `0, .*, .*` (`FORBIDDEN`): Live probe writes or `reset()` must not affect a detached snapshot during concurrent reads.
- `1, .*, 0` (`FORBIDDEN`): Live probe writes or `reset()` must not alter a detached snapshot after capture.

#### `VolatilePublicationSmokeStress`

Harness smoke test from `#23` verifying baseline volatile release-acquire publication.

## PIT Mutation Testing

PIT runs via `org.jacoco.tia.test/pom.xml` (`-Ptia-fork,pitest`) with `../org.jacoco.core/src-java21` included in `<additionalSources>` so `ProbeScannerJava21` is mutated and linked in HTML reports. The default mutation threshold is enforced at `90%`.

Run locally:

```bash
./mvnw -V -B verify -Ptia-fork,pitest \
  -pl org.jacoco.tia.test -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

### Mutation Scope and Counts

| Class | Category | Mutations | Killed | Score | Survived | No Coverage |
|---|---|---:|---:|---:|---:|---:|
| `org.jacoco.core.data.ExecutionData` | Touched data class | 18 | 18 | 100.0% | 0 | 0 |
| `org.jacoco.core.data.ExecutionDataStore` | Touched data class | 19 | 19 | 100.0% | 0 | 0 |
| `org.jacoco.core.data.ProbeScanner` | New TIA data logic | 7 | 7 | 100.0% | 0 | 0 |
| `org.jacoco.core.data.ProbeScannerJava21` | New TIA data logic | 18 | 15 | 83.3% | 3 | 0 |
| `org.jacoco.core.runtime.CollectionOutcome` | New TIA runtime logic | 23 | 23 | 100.0% | 0 | 0 |
| `org.jacoco.core.runtime.DeliveryOutcome` | New TIA runtime enum | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.core.runtime.EvidenceCompleteness` | New TIA runtime enum | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.core.runtime.ExecutionDataSnapshot` | New TIA runtime logic | 17 | 17 | 100.0% | 0 | 0 |
| `org.jacoco.core.runtime.RuntimeData` | Touched runtime class | 41 | 41 | 100.0% | 0 | 0 |
| `org.jacoco.core.runtime.UncertaintyScope` | New TIA runtime enum | 3 | 2 | 66.7% | 1 | 0 |
| `org.jacoco.tia.AttributionKind` | New TIA reconciliation enum | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.CompletenessGap` | New TIA reconciliation logic | 1 | 1 | 100.0% | 0 | 0 |
| `org.jacoco.tia.CompletenessGapReason` | New TIA reconciliation enum | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.EvidenceAttribution` | New TIA reconciliation logic | 18 | 18 | 100.0% | 0 | 0 |
| `org.jacoco.tia.EvidenceReconciler` | New TIA reconciliation logic | 190 | 180 | 94.7% | 9 | 1 |
| `org.jacoco.tia.ExpectedExecution` | New TIA reconciliation logic | 5 | 5 | 100.0% | 0 | 0 |
| `org.jacoco.tia.JvmLifecycleStatus` | New TIA reconciliation enum | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.JvmReport` | New TIA reconciliation logic | 14 | 14 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeHits` | New TIA companion logic | 8 | 8 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ReconciledInvocationEvidence` | New TIA reconciliation logic | 43 | 43 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ReconciledRunEvidence` | New TIA reconciliation logic | 14 | 14 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ScopeTarget` | New TIA reconciliation logic | 22 | 22 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ScopedEvidence` | New TIA reconciliation logic | 30 | 30 | 100.0% | 0 | 0 |
| `org.jacoco.tia.TiaEvidenceCollector` | Touched TIA collector logic | 56 | 56 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.ChangedTarget` | New TIA selector/comparator logic (`#53`) | 13 | 13 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.ComparisonStatus` | New TIA selector/comparator enum (`#53`) | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.selector.CorpusScope` | New TIA selector/comparator logic (`#53`) | 5 | 5 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.ExternalProcessSelectorAdapter` | New TIA selector/comparator logic (`#53`) | 60 | 56 | 93.3% | 4 | 0 |
| `org.jacoco.tia.selector.ExternalSelectorAdapter` | New TIA selector boundary interface (`#53`) | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.selector.ExternalSelectorConfig` | New TIA selector/comparator logic (`#53`) | 20 | 20 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.MutantClassification` | New TIA selector/comparator enum (`#53`) | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.selector.MutantComparisonEntry` | New TIA selector/comparator logic (`#53`) | 2 | 2 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.MutantDescriptor` | New TIA selector/comparator logic (`#53`) | 5 | 5 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.MutantExecutionResult` | New TIA selector/comparator logic (`#53`) | 16 | 16 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.MutantSelectionComparator` | New TIA selector/comparator logic (`#53`) | 16 | 16 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.MutantSelectionReport` | New TIA selector/comparator logic (`#53`) | 17 | 17 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.MutantSelectionReportFormatter` | New TIA selector/comparator logic (`#53`) | 34 | 33 | 97.1% | 1 | 0 |
| `org.jacoco.tia.selector.SelectionMiss` | New TIA selector/comparator logic (`#53`) | 3 | 3 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.SelectionRequest` | New TIA selector/comparator record (`#53`) | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.selector.SelectionResult` | New TIA selector/comparator logic (`#53`) | 9 | 9 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.SelectorAvailability` | New TIA selector/comparator logic (`#53`) | 7 | 7 | 100.0% | 0 | 0 |
| `org.jacoco.tia.selector.SelectorProvenance` | New TIA selector/comparator logic (`#53`) | 8 | 8 | 100.0% | 0 | 0 |
| **Subtotal (`#42` reconciliation + collector)** | | **393** | **383** | **97.5%** | **9** | **1** |
| **Subtotal (`#53` selector adapter + comparator)** | | **215** | **210** | **97.7%** | **5** | **0** |
| **Subtotal (`ProbeMappingCache` / codec / disk-store / filter / line-map, see [probe-mapping-cache-verification.md](probe-mapping-cache-verification.md))** | | **1225** | **1130** | **92.2%** | **74** | **21** |
| **Total (all PIT targets)** | | **1987** | **1873** | **94.3%** | **92** | **22** |
| **Subtotal (all new TIA production logic)** | | **1943** | **1829** | **94.1%** | **92** | **22** |

### Justified Exclusions

1. **PIT `<excludedMethods>` on `org.jacoco.core.runtime.RuntimeData`**:
   - `generateArgumentArray`, `generateAccessCall`: Untouched upstream ASM bytecode-emission helpers used during class instrumentation to call `RuntimeData.equals(Object[])`. They are outside the runtime collection path and are tested by `org.jacoco.core.test/RuntimeDataTest` and `org.jacoco.core.test.validation`.
2. **PIT `<excludedClasses>` and `<excludedTestClasses>` test and harness infrastructure**:
   - `*Test`, `*Tests`, `*TestCase`, `*Properties`, `org.jacoco.tia.jcstress.*`, `*_jcstress`, `*_jcstress_*`: Test code and generated jcstress harness classes are excluded so PIT mutates production classes only.
   - `org.jacoco.tia.fuzz.*`, `org.jacoco.tia.ProbeMappingInstrumenterIntegrationTest`, `org.jacoco.tia.ShadedAgentTiaSpiIntegrationTest`, `org.jacoco.tia.attribution.AttributionCorpusIntegrationTest`, `org.jacoco.tia.mutation.*`: Excluded from PIT test minions because PIT's built-in `DisableJacocoTransformer` unconditionally rewrites `org.jacoco.core.instr.Instrumenter.instrument(...)` to a no-op, which breaks tests that assert on `Instrumenter` output, and because packaged-agent subprocess and bytecode-mutation integration tests are not in-process minion unit tests. (`ProbeMappingCacheTest` and `EntryProbeMappingTest` run inside PIT minions.)
3. **Zero-mutation enums, interfaces, and trivial records in scope**:
   - `org.jacoco.core.runtime.DeliveryOutcome`, `org.jacoco.core.runtime.EvidenceCompleteness`, `org.jacoco.tia.AttributionKind`, `org.jacoco.tia.CompletenessGapReason`, `org.jacoco.tia.JvmLifecycleStatus`, `org.jacoco.tia.selector.ComparisonStatus`, `org.jacoco.tia.selector.MutantClassification`: Pure enumerations with no executable branch logic.
   - `org.jacoco.tia.selector.ExternalSelectorAdapter`: Pure interface with no executable bytecode.
   - `org.jacoco.tia.selector.SelectionRequest`: Pure three-field record whose only constructor checks are `Objects.requireNonNull` calls filtered by PIT's implicit null-check filter.
   - See [probe-mapping-cache-verification.md](probe-mapping-cache-verification.md) for the zero-mutation enums, interfaces, data-carrier records, and synthetic switch tables in the `ProbeMappingCache` scope.
4. **Documented equivalent survivors (not excluded from PIT)**:
   - `ProbeScannerJava21#hasHits` line 29 (`ConditionalsBoundaryMutator` `len < 16` -> `len <= 16` and `NegateConditionalsMutator` `len < 16` -> `len >= 16`): Performance dispatch threshold between `hasHitsLoop` and `Arrays.mismatch`; both paths compute the same boolean result for every array length.
   - `ProbeScannerJava21#hasHits` line 32 (`ConditionalsBoundaryMutator` `len <= 4096` -> `len < 4096`): Single-chunk fast path versus chunked loop; for `len == 4096` the chunked loop executes one identical `Arrays.mismatch` call over `[0, 4096)`.
   - `UncertaintyScope#widenToAtLeast` line 42 (`ConditionalsBoundaryMutator` `ordinal() < minimum.ordinal()` -> `ordinal() <= minimum.ordinal()`): For enum constants, equal ordinals imply `this == minimum`, so both branches return the same enum value.
   - `EvidenceReconciler` remaining 10 defensive/redundant-guard survivors (9 survived, 1 no-coverage: `observedJvmIds` null-add guards, fallback widening branches where subsequent `justifyUnresolvedScope` or `ScopeTarget.widest` produces the same conservative scope, and overlapping non-quiescent/unclean flags).
   - `ExternalProcessSelectorAdapter#executeProcess` and `#startStreamDrainer` remaining 4 process-housekeeping survivors (`out.flush()` immediately before try-with-resources `out.close()`, `stdoutReader.join(5000L)`, `stderrReader.join(5000L)`, and `thread.setDaemon(true)`): Defensive stream-drain and daemon-thread safeguards that do not alter observable stdout/stderr behavior on short-lived test subprocesses.
