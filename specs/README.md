# TIA Runtime Formal Specifications (`specs/`)

This directory holds the executable Quint `0.32.0` specifications, test suites, rejected-design counterexample models, exported ITF traces, and verification records for JaCoCo TIA runtime collection, Reset, snapshot delivery, conservative attribution, retries, late work, and harness reconciliation (issues #25 and #26, parent #4).

## Scope and ADR alignment

### Runtime collection, Reset, and snapshot delivery (`tia_runtime`, issue #25)

Models the Candidate 2 Stage 1 low-level runtime protocol before Java implementation:

- Cached `boolean[]` probe array references held by active method frames across Reset boundaries.
- Weak-memory buffered probe writes (`BASTORE` enters a per-writer store buffer and flushes to shared `liveProbes` without holding the store lock, including after frame exit or between read and clear).
- Single-pass fused `collectHitsAndReset`: acquires `StoreLock`, copies hit-bearing classes into an independent `ExecutionDataSnapshot`, clears only hit-bearing live arrays in place without replacing array references, skips unhit classes, and releases `StoreLock` before consumer delivery.
- Standalone `reset()` and class lookup `getExecutionData()` (both initial synchronized lookup and lock-free entry for already-loaded classes).
- Durable snapshot retention until consumer delivery succeeds or failure is explicitly recorded, with completeness classification (`Complete`, `Incomplete`, `Unknown`) per ADR-0008, ADR-0011, and ADR-0013.

### Test lifecycle, conservative attribution, retries, late work, and missing JVMs (`tia_runtime_attribution`, issue #26)

Models the test lifecycle and harness reconciliation protocol before Java implementation:

- Two JVMs (`JVM 1` hosting Container 1 with Invocations 1 and 2; `JVM 2` hosting Container 2 with Invocation 3), concurrent `Test invocation` execution, and sequential retries (`Attempt 1` and `Attempt 2`) sharing an `Invocation identity`.
- Separate `Attempt evidence` per attempt and `Per-test execution evidence` derived as the union across all attempts, preserving hits from failed attempts (ADR-0007).
- Three explicit attribution forms (ADR-0006): `DirectAttribution`, `SharedAttribution` (for container shared setup, kept distinct from `UnresolvedAttribution`), and `UnresolvedAttribution` with an `Uncertainty scope` hierarchy (`ScopeInvocation`, `ScopeContainer`, `ScopeJvm`, `ScopeRun`) covering every plausible origin up to the whole `Test run`.
- Pooled background worker tasks that outlive their originating `Test invocation` and weak-memory buffered delayed writes arriving during another invocation or after the last invocation (ADR-0006, ADR-0011).
- Snapshot retention until delivery succeeds or failure is recorded, plus `Test harness` reconciliation against `Expected executions` when a JVM never reports, yielding `Incomplete` or `Unknown` completeness for the narrowest justified scope (ADR-0008, ADR-0009, ADR-0013).
- Separate safety invariants for `Attribution soundness` and `Evidence completeness`, plus per-JVM sequential isolation without cross-test contamination.

Out of scope for this milestone (tracked in #27 and downstream tickets): per-context `Probe` tables, `<clinit>` shared evidence, downstream `Test selection`, and Java code.

## Files

- `specs/tia_runtime.qnt`: low-level runtime collection, Reset, weak-memory buffer, lock ordering, and snapshot delivery specification (`module tia_runtime`).
- `specs/tia_runtime_test.qnt`: deterministic scenario tests, witness tests, and a 10,000-sample randomized safety test (`module tia_runtime_test`).
- `specs/tia_runtime_dirty_init.qnt`: rejected-design model (`module tia_runtime_dirty_init`) showing why dirty marking at `$jacocoInit()` fails when an active frame holds a cached probe array across Reset.
- `specs/tia_runtime_attribution.qnt`: test lifecycle, conservative attribution, retries, pooled worker, delayed writes, and missing-JVM reconciliation specification (`module tia_runtime_attribution`).
- `specs/tia_runtime_attribution_test.qnt`: deterministic scenario tests, witness checks, and a 10,000-sample randomized safety test (`module tia_runtime_attribution_test`).
- `specs/tia_runtime_itl_pooled.qnt`: rejected-design model (`module tia_runtime_itl_pooled`) showing why `InheritableThreadLocal` context propagation fails on reused pooled worker threads.
- `specs/traces/*.itf.json`: canonical Informal Trace Format (ITF) traces exported for downstream Java conformance replay.

## Toolchain and environment

- Quint: `0.32.0`
- Quint Rust simulator: `rust-evaluator-v0.6.0`
- Apalache backend: `0.56.1` (build `70cdaf4`, bundled via Quint `0.32.0`)
- TLC backend: `TLC2 Version 2.19` (08 August 2024, bundled via Quint `0.32.0`)
- JVM: Oracle GraalVM `25.0.5.0.3` (macOS `aarch64`, 16 cores)

## Model bounds

### `tia_runtime`

- Classes (`CLASSES`): `Set(1, 2)` (2 classes; exercises hit and unhit class scanning in the same pass)
- Probes per class (`PROBES`): `Set(1, 2)` (2 probes per class; exercises pre-Reset and post-Reset writes on the same cached array)
- Writers (`WRITERS`): `Set(1, 2)` (2 concurrent writer actors)
- Actors (`ALL_ACTORS`): 5 actors (`WriterActor(1)`, `WriterActor(2)`, `CollectorActor`, `ResetterActor`, `ConsumerActor`)
- Locks: 2 locks (`StoreLock`, `ConsumerLock`)
- Sessions (`SESSIONS`): `Set(1, 2)`
- Snapshot cap (`MAX_SNAPSHOTS`): `2`

### `tia_runtime_dirty_init`

- Classes (`CLASSES`): `Set(1)`
- Probes (`PROBES`): `Set(1, 2)`
- Writers: 1 writer with cached frame and weak-memory write buffer

### `tia_runtime_attribution`

- JVMs (`JVMS`): `Set(1, 2)` (`JVM 1` runs concurrent tests, retries, shared setup, pooled worker, and delayed writes; `JVM 2` exercises cross-JVM isolation and missing-JVM reconciliation)
- Containers (`CONTAINERS`): `Set(1, 2)` (`Container 1` = `{1, 2}` on `JVM 1`; `Container 2` = `{3}` on `JVM 2`)
- Invocations (`INVOCATIONS`): `Set(1, 2, 3)` (all 3 are `Expected executions` tracked by the `Test harness`)
- Attempts per invocation (`ATTEMPTS`): `Set(1, 2)` (supports first execution plus retry)
- Probes (`PROBES`): `Set(1, 2, 3)`
- Snapshot cap (`MAX_SNAPSHOTS`): `4`

### `tia_runtime_itl_pooled`

- Invocations (`INVOCATIONS`): `Set(1, 2)`
- Probes (`PROBES`): `Set(1, 2)`
- Pooled worker: 1 worker thread created lazily on first submission (inheriting `InheritableThreadLocal` once at thread creation and retaining it across task reuse)

## Safety invariants

### `tia_runtime`

1. `quiescentCollectionLossless` (ADR-0011): whenever writers stopped, their earlier writes were visible in shared memory, and they stayed stopped through Reset, the collected snapshot captures every visible hit (and every executed hit in a clean interval) without loss.
2. `quiescentReclamation`: immediately after a quiescent Reset (fused `collectHitsAndReset` or standalone `reset()`), zero stale probe bits remain in `liveProbes` and all write buffers are empty.
3. `noCyclicLockWait`: no self-wait or cyclic lock wait exists across `getExecutionData`, fused `collectHitsAndReset`, `reset`, and consumer delivery; the collector never holds `ConsumerLock` and releases `StoreLock` before delivery.
4. `snapshotRetentionAndImmutability` (ADR-0013): every created snapshot stays in `pendingSnapshots` until delivery succeeds or failure is recorded in `resolvedIds`, and both pending snapshots and delivered records match the immutable creation-time hits recorded in `immutableSnapshotHits` across later probe writes and Resets.
5. `deliveryCompletenessSafety` (ADR-0008, ADR-0011, ADR-0013): known delivery loss yields `Incomplete`, uncertain delivery yields `Unknown`, racing writes never yield `Complete` (`Unknown` on `DeliveredOk`), and `Complete` requires both `DeliveredOk` and `wasQuiescent`. Neither known loss nor uncertainty degrades to an empty `Complete` result.
6. `hitsOnlyForLoadedClasses`: live probe hits exist only for classes registered in `loadedClasses`.

`allInvariants` is the conjunction of all six invariants.

### `tia_runtime_attribution`

1. `attributionSoundness` (ADR-0006, separate from `evidenceCompletenessSafety`): every delivered observed hit has `DirectAttribution`, applicable `SharedAttribution`, or `UnresolvedAttribution` whose `Uncertainty scope` covers every plausible originating invocation (up to `ScopeRun`). Shared container setup remains distinct from `UnresolvedAttribution`.
2. `evidenceCompletenessSafety` (ADR-0008, ADR-0009, ADR-0013, separate from `attributionSoundness`): known delivery loss yields `Incomplete`, uncertain delivery yields `Unknown`, non-quiescent collection never yields `Complete`, every missing JVM records an explicit `Incomplete` or `Unknown` gap at the narrowest justified scope (`ScopeJvm(j)` when JVM assignment is known, `ScopeRun` otherwise), and reconciled completeness never degrades missing, failed, or uncertain executions to `Complete`.
3. `attemptRetentionAndUnion` (ADR-0007): every attempt's direct evidence is retained separately per `(inv, att)`, retries never erase hits from an earlier failed attempt, and `perTestAttemptUnion(inv)` equals the exact union across all attempts of `inv`.
4. `snapshotRetention` (ADR-0013): every created snapshot remains in `pendingSnapshots` until delivery succeeds or a failure record is entered in `resolvedSnapshotIds` and `evidenceLog`.
5. `sequentialIsolation`: on any JVM without shared setup, concurrent invocations, background worker work, non-quiescent Resets, or run-wide spillover, every invocation's attributed evidence is a subset of the probes executed by that invocation (zero cross-test contamination).

`allInvariants` is the conjunction of all five invariants.

## Verification commands and results

### 1. Typecheck and tests (CI `formal-specs` parity)

```bash
for spec in specs/*.qnt; do
  quint typecheck "$spec"
  quint test "$spec"
  quint run "$spec" --max-samples=10000
done
```

Results across all six `specs/*.qnt` files:

- All six files pass `quint typecheck` and `quint run --max-samples=10000` with zero errors.
- `tia_runtime_dirty_init`: 1 passing (`dirtyInitCachedFrameCounterexampleTest`).
- `tia_runtime_test`: 10 passing (9 deterministic scenario tests plus `randomizedAllInvariantsTest` over 10,000 samples).
- `tia_runtime_itl_pooled`: 1 passing (`itlPooledWorkerCounterexampleTest`).
- `tia_runtime_attribution_test`: 13 passing (12 deterministic scenario tests covering sequential isolation, retry retention and union, container shared setup, concurrent invocations, pooled worker task outliving test during another invocation, buffered write flushing during another invocation, delayed write drained after last invocation, whole-run scope fallback, narrow-scoped missing JVM crash and uncertain disappearance, unknown-scope missing JVM widening to whole run, and explicit delivery failures, plus `randomizedAllInvariantsTest` over 10,000 samples).

### 2. Randomized simulation (10,000 samples)

#### `tia_runtime`

```bash
quint run specs/tia_runtime.qnt \
  --invariants quiescentCollectionLossless quiescentReclamation noCyclicLockWait snapshotRetentionAndImmutability deliveryCompletenessSafety hitsOnlyForLoadedClasses \
  --witnesses witnessNominalQuiescentComplete witnessCachedWriteAcrossReset witnessRacingWriteUnknown witnessFailedDeliveryKnownLoss witnessFailedDeliveryUncertain witnessLookupDuringDelivery witnessResetDuringDelivery witnessUnhitClassSkipped \
  --max-samples=10000 --max-steps=50 --verbosity=1
```

Result (seed `0x677ba4f4899b921c`, Rust backend, 2,154 ms, 4,643 traces/s):

- No invariant counterexample found across 10,000 sampled traces up to 50 steps.
- Every reachability witness fired in sampled runs:
  - `witnessNominalQuiescentComplete`: 10 / 10,000 (0.10%)
  - `witnessCachedWriteAcrossReset`: 5,265 / 10,000 (52.65%)
  - `witnessRacingWriteUnknown`: 1,948 / 10,000 (19.48%)
  - `witnessFailedDeliveryKnownLoss`: 4,451 / 10,000 (44.51%)
  - `witnessFailedDeliveryUncertain`: 4,579 / 10,000 (45.79%)
  - `witnessLookupDuringDelivery`: 4,541 / 10,000 (45.41%)
  - `witnessResetDuringDelivery`: 5,925 / 10,000 (59.25%)
  - `witnessUnhitClassSkipped`: 6,547 / 10,000 (65.47%)

A deeper 10,000-sample run at `--max-steps=100` (seed `0x2e0eeeead4c10386`, 4,252 ms, 2,352 traces/s) also found no violation and reached all 8 witnesses.

#### `tia_runtime_attribution`

```bash
quint run specs/tia_runtime_attribution.qnt \
  --invariants attributionSoundness evidenceCompletenessSafety attemptRetentionAndUnion snapshotRetention sequentialIsolation \
  --witnesses witnessConcurrentInvocations witnessRetryUnion witnessPooledWorkerDuringOtherInvocation witnessBufferedWriteDuringOtherInvocation witnessDelayedWriteAfterLastInvocation witnessContainerSharedSetup witnessWholeRunFallback witnessMissingJvmKnownCrashScoped witnessMissingJvmUncertainScoped witnessCleanSequentialIsolation witnessDeliveryFailure \
  --max-samples=10000 --max-steps=60 --verbosity=1
```

Result (seed `0x7df0dcd87b8baf78`, Rust backend, 1,045 ms, 9,569 traces/s):

- No invariant counterexample found across 10,000 sampled traces up to 60 steps across all five separate invariants.
- Sampled witness counts:
  - `witnessConcurrentInvocations`: 136 / 10,000 (1.36%)
  - `witnessPooledWorkerDuringOtherInvocation`: 12 / 10,000 (0.12%)
  - `witnessBufferedWriteDuringOtherInvocation`: 38 / 10,000 (0.38%)
  - `witnessDelayedWriteAfterLastInvocation`: 41 / 10,000 (0.41%)
  - `witnessContainerSharedSetup`: 358 / 10,000 (3.58%)
  - `witnessWholeRunFallback`: 7,709 / 10,000 (77.09%)
  - `witnessMissingJvmKnownCrashScoped`: 9 / 10,000 (0.09%)
  - `witnessMissingJvmUncertainScoped`: 16 / 10,000 (0.16%)
  - `witnessDeliveryFailure`: 2,860 / 10,000 (28.60%)
  - `witnessRetryUnion` (1 / 10,000 in the 100-step run below) and `witnessCleanSequentialIsolation` require long sequences without early JVM crashes or delivery failures; both are proved reachable via TLC BFS below and verified deterministically in `tia_runtime_attribution_test`.

A deeper 10,000-sample run at `--max-steps=100` (seed `0xac6b5e71fd28c602`, 1,014 ms, 9,862 traces/s) also found no invariant violation and hit 10 of 11 witnesses (including `witnessRetryUnion`: 1 / 10,000).

### 3. Bounded model checking (`quint verify`)

#### `tia_runtime` safety invariants (Apalache `0.56.1`)

```bash
quint verify specs/tia_runtime.qnt \
  --backend=apalache \
  --invariant=allInvariants \
  --max-steps=6
```

Result: `verified-bounded` within 6 steps (`[ok] No violation found`, 33,555 ms, 16 verification conditions across 21 transitions, `The outcome is: NoError`).

#### `tia_runtime` exhaustive reachability witnesses (TLC `2.19`)

```bash
for w in \
  negWitnessNominalQuiescentComplete \
  negWitnessCachedWriteAcrossReset \
  negWitnessRacingWriteUnknown \
  negWitnessFailedDeliveryKnownLoss \
  negWitnessFailedDeliveryUncertain \
  negWitnessLookupDuringDelivery; do
  quint verify specs/tia_runtime.qnt --backend=tlc --invariant="$w"
done
```

| Negated witness | TLC result | Min BFS depth | Time | Proves reachability of |
| --- | --- | ---: | ---: | --- |
| `negWitnessNominalQuiescentComplete` | Violated (reachable) | 15 | 4,064 ms | Quiescent collection with hits delivered as `Complete` |
| `negWitnessCachedWriteAcrossReset` | Violated (reachable) | 9 | 744 ms | Active frame write to cached probe array across Reset |
| `negWitnessRacingWriteUnknown` | Violated (reachable) | 13 | 1,138 ms | Racing buffered flush during collection yields `Unknown` |
| `negWitnessFailedDeliveryKnownLoss` | Violated (reachable) | 9 | 738 ms | Failed delivery (known loss) recorded as `Incomplete` |
| `negWitnessFailedDeliveryUncertain` | Violated (reachable) | 10 | 765 ms | Failed delivery (uncertain) recorded as `Unknown` |
| `negWitnessLookupDuringDelivery` | Violated (reachable) | 10 | 760 ms | `getExecutionData` succeeds while consumer delivers under `ConsumerLock` |

#### `tia_runtime_attribution` safety invariants (Apalache `0.56.1`)

```bash
quint verify specs/tia_runtime_attribution.qnt \
  --backend=apalache \
  --invariant=allInvariants \
  --max-steps=4
```

Result: `verified-bounded` within 4 steps (`[ok] No violation found`, 166,982 ms, 14 verification conditions across 15 transitions, `The outcome is: NoError`).

Each of the five invariants (`attributionSoundness`, `evidenceCompletenessSafety`, `attemptRetentionAndUnion`, `snapshotRetention`, and `sequentialIsolation`) was also checked independently in 10,000-sample simulations up to 60 steps with zero violations (`attributionSoundness`: 735 ms, seed `0x59f197f00f1061ea`; `evidenceCompletenessSafety`: 799 ms, seed `0x7a102d778c6dd932`; `attemptRetentionAndUnion`: 804 ms, seed `0xa638fd9e1f4f8d39`; `snapshotRetention`: 739 ms, seed `0x37de12832118da18`; `sequentialIsolation`: 780 ms, seed `0x68e7b7842d62ff81`).

#### `tia_runtime_attribution` exhaustive reachability witnesses (TLC `2.19`)

```bash
for w in \
  negWitnessConcurrentInvocations \
  negWitnessRetryUnion \
  negWitnessPooledWorkerDuringOtherInvocation \
  negWitnessBufferedWriteDuringOtherInvocation \
  negWitnessDelayedWriteAfterLastInvocation \
  negWitnessContainerSharedSetup \
  negWitnessWholeRunFallback \
  negWitnessMissingJvmKnownCrashScoped \
  negWitnessMissingJvmUncertainScoped \
  negWitnessCleanSequentialIsolation \
  negWitnessDeliveryFailure; do
  quint verify specs/tia_runtime_attribution.qnt --backend=tlc --invariant="$w"
done
```

| Negated witness | TLC result | Time | Proves reachability of |
| --- | --- | ---: | --- |
| `negWitnessConcurrentInvocations` | Violated (reachable) | 1,149 ms | Concurrent Test invocations produce conservative `UnresolvedAttribution(ScopeJvm(1))` |
| `negWitnessRetryUnion` | Violated (reachable) | 235,863 ms | Failed Attempt 1 + passed Attempt 2 retained separately and unioned |
| `negWitnessPooledWorkerDuringOtherInvocation` | Violated (reachable) | 21,501 ms | Orphaned pooled task executes during another invocation; origin preserved via `UnresolvedAttribution` |
| `negWitnessBufferedWriteDuringOtherInvocation` | Violated (reachable) | 4,257 ms | Buffered write flushes during another invocation; origin preserved via `UnresolvedAttribution` |
| `negWitnessDelayedWriteAfterLastInvocation` | Violated (reachable) | 4,083 ms | Delayed write arrives after last invocation and is drained into `UnresolvedAttribution` |
| `negWitnessContainerSharedSetup` | Violated (reachable) | 718 ms | Shared container setup recorded under `SharedAttribution(1)` distinct from `UnresolvedAttribution` |
| `negWitnessWholeRunFallback` | Violated (reachable) | 696 ms | Uncertainty scope widens to `ScopeRun` when no narrower bound is justified |
| `negWitnessMissingJvmKnownCrashScoped` | Violated (reachable) | 8,082 ms | Missing JVM (known crash) marks `ScopeJvm(2)` as `Incomplete` while JVM 1 remains `Complete` |
| `negWitnessMissingJvmUncertainScoped` | Violated (reachable) | 7,596 ms | Missing JVM (uncertain) marks `ScopeJvm(2)` as `Unknown` while JVM 1 remains `Complete` |
| `negWitnessCleanSequentialIsolation` | Violated (reachable) | 431,809 ms | Sequential tests without shared setup or background work stay isolated with `DirectAttribution` |
| `negWitnessDeliveryFailure` | Violated (reachable) | 744 ms | Failed delivery records explicit `Incomplete` or `Unknown` completeness |

### 4. Rejected-design counterexample: dirty marking at `$jacocoInit()`

Commands:

```bash
quint verify specs/tia_runtime_dirty_init.qnt \
  --backend=apalache \
  --invariant=quiescentCollectionLossless \
  --max-steps=10 \
  --out-itf=specs/traces/rejected_dirty_init_counterexample.itf.json

quint verify specs/tia_runtime_dirty_init.qnt \
  --backend=tlc \
  --invariant=quiescentCollectionLossless

quint verify specs/tia_runtime_dirty_init.qnt \
  --backend=tlc \
  --invariant=quiescentReclamation
```

Results:

- Apalache `0.56.1`: `quiescentCollectionLossless` is `violated` at step 6 (6,230 ms); exported to `specs/traces/rejected_dirty_init_counterexample.itf.json`.
- TLC `2.19`: `quiescentCollectionLossless` is `violated` at depth 6 (657 ms, 781 distinct states explored); `quiescentReclamation` is `violated` at depth 6 (637 ms).
- `quint test specs/tia_runtime_dirty_init.qnt`: `dirtyInitCachedFrameCounterexampleTest` passes, confirming both `quiescentCollectionLossless` and `quiescentReclamation` fail when an active frame writes after Reset.

Why the design fails:

1. An active method frame calls `$jacocoInit()` for class `1`, caching the live `boolean[]` reference and setting `dirtyClasses = {1}`.
2. A Reset clears `dirtyClasses = {}` while the frame still holds the cached array reference (or while a write buffered by that frame has not yet flushed).
3. Either the active frame writes a new probe hit to its cached array without re-calling `$jacocoInit()`, or its buffered write flushes to `liveProbes` after Reset; in both cases `dirtyClasses` remains `{}`.
4. The writer exits and all writes are visible (quiescent state).
5. The next quiescent collection skips class `1` because `1` is absent from `dirtyClasses`, reporting empty `Complete` evidence (`hits = {}`) while `liveProbes` still holds `{ cls: 1, probe: 2 }`. Both quiescent losslessness and quiescent reclamation fail.

### 5. Rejected-design counterexample: `InheritableThreadLocal` on pooled workers

Commands:

```bash
quint verify specs/tia_runtime_itl_pooled.qnt \
  --backend=apalache \
  --invariant=attributionSoundness \
  --max-steps=10 \
  --out-itf=specs/traces/rejected_itl_pooled_counterexample.itf.json

quint verify specs/tia_runtime_itl_pooled.qnt \
  --backend=tlc \
  --invariant=attributionSoundness

quint test specs/tia_runtime_itl_pooled.qnt
```

Results:

- Apalache `0.56.1`: `attributionSoundness` is `violated` at step 6 (2,233 ms); exported to `specs/traces/rejected_itl_pooled_counterexample.itf.json`.
- TLC `2.19`: `attributionSoundness` is `violated` at depth 7 (1,015 ms, 116 distinct states explored).
- `quint test specs/tia_runtime_itl_pooled.qnt`: `itlPooledWorkerCounterexampleTest` passes (exported to `specs/traces/rejected_itl_pooled_reuse.itf.json`).

Why the design fails:

1. Invocation `1` runs on its test thread (`activeTest = SomeInv(1)`) and submits a task to the thread pool.
2. The pool lazily creates a worker thread, which copies the parent thread's `InheritableThreadLocal` once at thread creation (`workerItl = SomeInv(1)`).
3. Invocation `1` finishes (`activeTest = NoInv`), but the pooled worker stays alive with sticky `workerItl = SomeInv(1)`.
4. Invocation `2` starts (`activeTest = SomeInv(2)`) and submits a task hitting probe `2` to the same pool.
5. The pool reuses the existing worker thread without refreshing `InheritableThreadLocal`. When the worker executes Invocation `2`'s task, it attributes probe `2` solely to `DirectAttribution(1)`.
6. Invocation `2` has neither Direct nor Unresolved evidence for probe `2`, violating `attributionSoundness` while falsely contaminating Invocation `1`.

## Non-claims

- Bounded model checking establishes `allInvariants` only within the stated step and domain bounds; it does not prove correctness at greater depths, larger actor or invocation counts, or unbounded runs.
- Simulation is finite random sampling and is not a proof.
- Reachable witnesses prove that scenarios can occur within the bound; they do not prove liveness ("eventually must occur").
- These specifications model the protocol design and do not verify Java code directly.

## Exported ITF traces (`specs/traces/`)

| Trace file | Category | States | Scenario |
| --- | --- | ---: | --- |
| `specs/traces/nominal_quiescent_collect.itf.json` | Nominal (#25) | 17 | Quiescent write, unhit class skipped, fused collect+Reset, `Complete` delivery, zero stale bits |
| `specs/traces/cached_frame_across_reset.itf.json` | Nominal / edge (#25) | 22 | Active frame caches array before Reset, writes probe 2 across Reset without re-lookup, next quiescent collect captures probe 2 |
| `specs/traces/racing_write_unknown.itf.json` | Failure / race (#25) | 15 | Buffered write flushes between scan and clear, wiped by Reset, delivery classified `Unknown` |
| `specs/traces/delivery_known_loss_incomplete.itf.json` | Failure (#25) | 13 | Quiescent snapshot created after Reset, delivery fails with known loss, recorded as `Incomplete` |
| `specs/traces/delivery_uncertain_unknown.itf.json` | Failure (#25) | 13 | Quiescent snapshot created after Reset, delivery outcome uncertain, recorded as `Unknown` |
| `specs/traces/rejected_dirty_init_counterexample.itf.json` | Rejected design (#25) | 7 | Apalache 6-step counterexample where `$jacocoInit()` dirty marking loses a buffered write flushed after Reset and leaves a stale probe bit |
| `specs/traces/rejected_dirty_init_active_frame.itf.json` | Rejected design (#25) | 9 | Deterministic counterexample where an active cached frame writes probe 2 after Reset without re-calling `$jacocoInit()`, violating losslessness and reclamation |
| `specs/traces/attribution_sequential_isolation.itf.json` | Nominal (#26) | 16 | Sequential tests across two JVMs without shared setup or background work get `DirectAttribution`, zero contamination, and `Complete` evidence |
| `specs/traces/attribution_retry_union.itf.json` | Nominal (#26) | 9 | Failed Attempt 1 hits probe 1 and passed Attempt 2 hits probe 2; both attempts kept separately and unioned into `{1, 2}` |
| `specs/traces/attribution_shared_setup.itf.json` | Nominal (#26) | 12 | Container 1 shared setup collected under `SharedAttribution(1)`, distinct from `UnresolvedAttribution`, covering Invocations 1 and 2 |
| `specs/traces/attribution_concurrent_unresolved.itf.json` | Concurrency (#26) | 9 | Invocations 1 and 2 overlap concurrently on JVM 1 and produce conservative `UnresolvedAttribution(ScopeJvm(1))` with `Unknown` completeness |
| `specs/traces/attribution_pooled_worker_late_write.itf.json` | Concurrency / late (#26) | 11 | Pooled worker task submitted by Invocation 1 outlives Invocation 1 and writes during Invocation 2; attributed as `UnresolvedAttribution(ScopeJvm(1))` |
| `specs/traces/attribution_buffered_write_during_other.itf.json` | Race / late (#26) | 11 | Weak-memory buffered write from Invocation 1 flushes during Invocation 2 after non-quiescent Reset; attributed as `UnresolvedAttribution(ScopeJvm(1))` |
| `specs/traces/attribution_delayed_after_last_invocation.itf.json` | Late work (#26) | 13 | Orphaned pooled task from Invocation 1 executes after the last invocation on JVM 1 ends and is drained under `UnresolvedAttribution(ScopeJvm(1))` |
| `specs/traces/attribution_whole_run_fallback.itf.json` | Conservative fallback (#26) | 8 | Post-run spillover without narrower JVM provenance widens to `UnresolvedAttribution(ScopeRun)` covering all invocations |
| `specs/traces/attribution_missing_jvm_incomplete.itf.json` | Failure (#26) | 12 | JVM 2 crashes without reporting; reconciliation marks `ScopeJvm(2)` (`Invocation 3`) `Incomplete` while JVM 1 remains `Complete` |
| `specs/traces/attribution_missing_jvm_unknown.itf.json` | Failure (#26) | 12 | JVM 2 disappears with uncertain status; reconciliation marks `ScopeJvm(2)` (`Invocation 3`) `Unknown` while JVM 1 remains `Complete` |
| `specs/traces/rejected_itl_pooled_counterexample.itf.json` | Rejected design (#26) | 7 | Apalache 6-step counterexample where `InheritableThreadLocal` on a reused pooled worker misattributes Invocation 2's hit to Invocation 1 |
| `specs/traces/rejected_itl_pooled_reuse.itf.json` | Rejected design (#26) | 8 | Deterministic counterexample where a pooled worker created during Invocation 1 retains stale `workerItl = SomeInv(1)` and drops Invocation 2's probe hit |
