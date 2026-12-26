# TIA Runtime Formal Specifications (`specs/`)

This directory holds the executable Quint `0.32.0` specifications, test suites, rejected-design counterexample models, exported ITF traces, and verification records for JaCoCo TIA runtime collection, Reset, snapshot delivery, conservative attribution, retries, late work, harness reconciliation, paged per-context probe isolation, global Spillover, and one-time `<clinit>` shared execution evidence (issues #25, #26, and #27, parent #4).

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

### Per-context isolation, global Spillover, and `<clinit>` (`tia_runtime_isolation`, issue #27)

Models the Candidate 1 in-JVM isolation protocol before any go/no-go decision on #12:

- Paged per-context `Probe` tables (`contextTables` and lazy `contextAllocatedPages` across 2 classes / 2 pages) so concurrent contexts write to separate probe tables with zero cross-context contamination.
- Global `Spillover` bucket (`spilloverProbes`) receiving probe hits from threads without an active context (`NoContext`), including pooled background workers (`WORKER_THREAD`) and unbound threads.
- Conservative `Spillover` `Uncertainty scope` covering all earlier invocations that could have started the work (`startedInvocations`, yielding `ScopeInvocation` or `ScopeJvm`) and widening to `ScopeRun` (the whole `Test run`, including Invocation 3 outside JVM 1) whenever no narrower scope is justified (unknown external origin, no started-invocation bound, or explicit widening) (ADR-0006, ADR-0008).
- One-time per-class `<clinit>` `Shared execution evidence` (`clinitProbes` -> `SharedClinitAttribution(cls)`), remaining strictly distinct from both per-context `DirectAttribution` and `UnresolvedSpillover` (ADR-0006).
- All invariants from the earlier runtime models (#25 and #26) preserved together with a 3-lock wait-for acyclicity check (`ConsumerLock` < `StoreLock` < `ContextLock`) proving context switch adds no cyclic lock wait across `getExecutionData`, `collect`, `reset`, consumer delivery, and context switch.

Out of scope: implementation or approval of #12 (which remains gated on M2/#9 benchmarks and explicit maintainer approval), Java runtime code, and downstream `Test selection`.

## Files

- `specs/tia_runtime.qnt`: low-level runtime collection, Reset, weak-memory buffer, lock ordering, and snapshot delivery specification (`module tia_runtime`).
- `specs/tia_runtime_test.qnt`: deterministic scenario tests, witness tests, and a 10,000-sample randomized safety test (`module tia_runtime_test`).
- `specs/tia_runtime_dirty_init.qnt`: rejected-design model (`module tia_runtime_dirty_init`) showing why dirty marking at `$jacocoInit()` fails when an active frame holds a cached probe array across Reset.
- `specs/tia_runtime_attribution.qnt`: test lifecycle, conservative attribution, retries, pooled worker, delayed writes, and missing-JVM reconciliation specification (`module tia_runtime_attribution`).
- `specs/tia_runtime_attribution_test.qnt`: deterministic scenario tests, witness checks, and a 10,000-sample randomized safety test (`module tia_runtime_attribution_test`).
- `specs/tia_runtime_itl_pooled.qnt`: rejected-design model (`module tia_runtime_itl_pooled`) showing why `InheritableThreadLocal` context propagation fails on reused pooled worker threads.
- `specs/tia_runtime_isolation.qnt`: paged per-context probe tables, global Spillover bucket, one-time `<clinit>` shared execution evidence, and 3-lock context-switch deadlock-freedom specification (`module tia_runtime_isolation`).
- `specs/tia_runtime_isolation_test.qnt`: deterministic scenario tests, witness checks, and a 10,000-sample randomized safety test (`module tia_runtime_isolation_test`).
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

### `tia_runtime_isolation`

- Classes / pages (`CLASSES`): `Set(1, 2)` (2 classes, 2 slots, 2 lazily allocated pages per context table)
- Probes per class (`PROBES`): `Set(1, 2)` (2 probes per class)
- Contexts (`CONTEXTS`): `Set(1, 2)` (2 concurrent per-context paged Probe tables on JVM 1)
- Invocations (`INVOCATIONS`): `Set(1, 2, 3)` (`JVM1_INVOCATIONS = Set(1, 2)` plus Invocation `3` in the same `Test run` outside JVM 1 so `ScopeRun` is strictly wider than `ScopeJvm`)
- Attempts per JVM 1 invocation (`ATTEMPTS`): `Set(1, 2)` (`ALL_ATTEMPT_KEYS = Set(11, 12, 21, 22)`)
- Threads (`THREADS`): `Set(1, 2, 3)` (`TEST_THREADS = Set(1, 2)` able to switch contexts; `WORKER_THREAD = 3` permanently unbound with `NoContext`)
- Actors (`ALL_ACTORS`): 6 actors (`ThreadActor(1)`, `ThreadActor(2)`, `ThreadActor(3)`, `CollectorActor`, `ResetterActor`, `ConsumerActor`)
- Locks: 3 locks (`ConsumerLock`, `StoreLock`, `ContextLock`)
- Snapshot cap (`MAX_SNAPSHOTS`): `4`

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

### `tia_runtime_isolation`

1. `quiescentCollectionLossless` (ADR-0011, carried from #25): whenever writers in a Collection scope (context table, Spillover, or `<clinit>`) stopped, their writes were visible, and no writer resumed through Reset, the snapshot captures every visible hit (and every executed hit in a clean interval) without loss.
2. `quiescentReclamation` (carried from #25): immediately after a quiescent Reset of a context table, Spillover table, `<clinit>` table, or full `resetAll`, zero stale probe bits remain in the reset table(s) and no unflushed writes remain for that scope.
3. `noCyclicLockWait` (carried from #25 and extended to context switch): exhaustive 1-cycle, 2-cycle, and 3-cycle check across all 6 actors and all 3 locks (`ConsumerLock`, `StoreLock`, `ContextLock`); collector never holds `ConsumerLock` and releases `StoreLock` and `ContextLock` before delivery; context switch never holds `StoreLock` or `ConsumerLock` while acquiring or holding `ContextLock`.
4. `snapshotRetentionAndImmutability` (ADR-0013, carried from #25/#26): every created snapshot stays in `pendingSnapshots` until delivery succeeds or failure is recorded in `resolvedSnapshotIds` and `evidenceLog`, and hits match `immutableSnapshotHits` across subsequent probe writes and Resets.
5. `evidenceCompletenessSafety` (ADR-0008, ADR-0011, ADR-0013; separate from `attributionSoundness`): known delivery loss yields `Incomplete`, uncertain delivery yields `Unknown`, non-quiescent collection never yields `Complete` (`Unknown` on `DeliveredOk`), and `Complete` requires `DeliveredOk` and `wasQuiescent`.
6. `hitsOnlyForLoadedClasses` (carried from #25): live probe hits across `contextTables`, `spilloverProbes`, and `clinitProbes` (and allocated pages in `contextAllocatedPages`) belong only to classes in `loadedClasses`.
7. `attributionSoundness` (ADR-0006, ADR-0008; separate from `evidenceCompletenessSafety`): every delivered observed hit is preserved for its true origin (`OriginInvocation(inv)` via `DirectAttribution(inv)` or `UnresolvedSpillover` covering `inv`; `OriginClinit(cls)` via `SharedClinitAttribution(cls)`; `OriginExternalUnknown` via `UnresolvedSpillover(ScopeRun)`), and every `UnresolvedSpillover(sc)` covers all `startedAtCollect` invocations and widens to `ScopeRun` when no narrower scope is justified.
8. `attemptRetentionAndUnion` (ADR-0007, carried from #26): each attempt's direct hits are retained separately per `(inv, att)`, retries never erase hits from an earlier failed attempt, and `perTestAttemptUnion(inv)` equals the union across all attempts.
9. `perContextIsolationAndClinitSeparation` (issue #27 + #26 isolation): concurrent contexts write only to their own probe tables with zero cross-context contamination; `WORKER_THREAD` stays permanently unbound (`NoContext`); `<clinit>` runs at most once per class, writes only to `clinitProbes`, and stays strictly distinct from `Spillover` (`UnresolvedSpillover`) and `DirectAttribution`; direct evidence for each invocation is always a subset of probes executed by that invocation.

`allInvariants` is the conjunction of all nine invariants.

## Verification commands and results

### 1. Typecheck and tests (CI `formal-specs` parity)

```bash
for spec in specs/*.qnt; do
  quint typecheck "$spec"
  quint test "$spec"
  quint run "$spec" --max-samples=10000
done
```

Results across all eight `specs/*.qnt` files:

- All eight files pass `quint typecheck` and `quint run --max-samples=10000` with zero errors.
- `tia_runtime_dirty_init`: 1 passing (`dirtyInitCachedFrameCounterexampleTest`).
- `tia_runtime_test`: 10 passing (9 deterministic scenario tests plus `randomizedAllInvariantsTest` over 10,000 samples).
- `tia_runtime_itl_pooled`: 1 passing (`itlPooledWorkerCounterexampleTest`).
- `tia_runtime_attribution_test`: 13 passing (12 deterministic scenario tests covering sequential isolation, retry retention and union, container shared setup, concurrent invocations, pooled worker task outliving test during another invocation, buffered write flushing during another invocation, delayed write drained after last invocation, whole-run scope fallback, narrow-scoped missing JVM crash and uncertain disappearance, unknown-scope missing JVM widening to whole run, and explicit delivery failures, plus `randomizedAllInvariantsTest` over 10,000 samples).
- `tia_runtime_isolation_test`: 9 passing (8 deterministic scenario tests covering concurrent isolated contexts with multi-page allocation and unhit class skipping, pooled worker Spillover covering an earlier finished invocation without polluting Context 2, Spillover widening to `ScopeRun` for unknown external origin and explicit widening, one-time `<clinit>` shared execution evidence distinct from Spillover, 3-lock context-switch / collection / delivery interleaving without cyclic wait, cached-frame write across Reset with retry retention and union, and racing buffered write with delivery failures and quiescent `resetAll`, plus `randomizedAllInvariantsTest` over 10,000 samples).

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

#### `tia_runtime_isolation`

```bash
quint run specs/tia_runtime_isolation.qnt \
  --invariants quiescentCollectionLossless quiescentReclamation noCyclicLockWait snapshotRetentionAndImmutability evidenceCompletenessSafety hitsOnlyForLoadedClasses attributionSoundness attemptRetentionAndUnion perContextIsolationAndClinitSeparation \
  --witnesses witnessConcurrentContextsIsolated witnessMultiPageAllocation witnessPooledWorkerSpillover witnessSpilloverWholeRun witnessSharedClinit witnessContextSwitchLockInterleaving witnessCachedWriteAcrossReset witnessRacingWriteUnknown witnessRetryUnion witnessDeliveryFailure witnessUnhitClassSkipped \
  --max-samples=10000 --max-steps=60 --verbosity=1
```

Result (seed `0x4c37f2eaf7c1bfbb`, Rust backend, 14,467 ms, 691 traces/s):

- No invariant counterexample found across 10,000 sampled traces up to 60 steps across all nine invariants.
- Sampled witness counts (60 steps):
  - `witnessMultiPageAllocation`: 2,839 / 10,000 (28.39%)
  - `witnessPooledWorkerSpillover`: 1 / 10,000 (0.01%)
  - `witnessSpilloverWholeRun`: 181 / 10,000 (1.81%)
  - `witnessSharedClinit`: 15 / 10,000 (0.15%)
  - `witnessContextSwitchLockInterleaving`: 8,563 / 10,000 (85.63%)
  - `witnessCachedWriteAcrossReset`: 1,783 / 10,000 (17.83%)
  - `witnessRacingWriteUnknown`: 367 / 10,000 (3.67%)
  - `witnessDeliveryFailure`: 8,304 / 10,000 (83.04%)
  - `witnessUnhitClassSkipped`: 9,345 / 10,000 (93.45%)
- Deeper 10,000-sample run at `--max-steps=120` (seed `0x8b758a3e6e29558`, Rust backend, 32,965 ms, 303 traces/s) also found no invariant violation and additionally reached `witnessConcurrentContextsIsolated` (2 / 10,000), `witnessPooledWorkerSpillover` (40 / 10,000), `witnessSpilloverWholeRun` (796 / 10,000), and `witnessSharedClinit` (60 / 10,000). `witnessRetryUnion` requires a multi-attempt sequence with distinct hits and is verified deterministically in `tia_runtime_isolation_test` (`retryUnionAndCachedWriteAcrossResetTest`).
- Each of the nine invariants was also checked independently in 10,000-sample simulations up to 60 steps with zero violations: `attributionSoundness` (16,805 ms, seed `0x48bdd988d5bf80e3`), `evidenceCompletenessSafety` (17,212 ms, seed `0x3bd7072fe53ec3c9`), `noCyclicLockWait` (18,014 ms, seed `0xa6069909731ef9f3`), `perContextIsolationAndClinitSeparation` (13,151 ms, seed `0x2a70dc7d1c459a19`), `quiescentCollectionLossless` (11,976 ms, seed `0x339ba2e9721cc146`), `quiescentReclamation` (14,147 ms, seed `0x4ca9da7f336dc424`), `snapshotRetentionAndImmutability` (10,734 ms, seed `0xe495f5d1d632a24e`), `attemptRetentionAndUnion` (11,468 ms, seed `0x47288689875c0dec`), and `hitsOnlyForLoadedClasses` (11,060 ms, seed `0xab445e56d77d5524`).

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

#### `tia_runtime_isolation` safety invariants (Apalache `0.56.1`)

```bash
quint verify specs/tia_runtime_isolation.qnt \
  --backend=apalache \
  --invariant=allInvariants \
  --max-steps=4
```

Result: `verified-bounded` within 4 steps (`[ok] No violation found`, 214,661 ms, 38 verification conditions across 32 transitions, `The outcome is: NoError`).

#### `tia_runtime_isolation` exhaustive reachability witnesses (TLC `2.19`)

```bash
for w in \
  negWitnessDeliveryFailure \
  negWitnessCachedWriteAcrossReset \
  negWitnessContextSwitchLockInterleaving \
  negWitnessMultiPageAllocation; do
  quint verify specs/tia_runtime_isolation.qnt --backend=tlc --invariant="$w"
done
```

| Negated witness | TLC result | Min BFS depth | Time | Proves reachability of |
| --- | --- | ---: | ---: | --- |
| `negWitnessDeliveryFailure` | Violated (reachable) | 9 | 1,884 ms | Explicit `Incomplete` / `Unknown` completeness on delivery failure |
| `negWitnessCachedWriteAcrossReset` | Violated (reachable) | 9 | 1,607 ms | Active frame write via cached probe array reference across Reset |
| `negWitnessContextSwitchLockInterleaving` | Violated (reachable) | 9 | 2,436 ms | Context switch acquires `ContextLock` while `StoreLock` or `ConsumerLock` is held |
| `negWitnessMultiPageAllocation` | Violated (reachable) | 11 | 14,408 ms | Lazy multi-page allocation across both classes in a per-context Probe table |

Longer multi-phase reachability witnesses (`witnessConcurrentContextsIsolated`, `witnessPooledWorkerSpillover`, `witnessSpilloverWholeRun`, `witnessSharedClinit`, `witnessRacingWriteUnknown`, and `witnessRetryUnion`) are confirmed both in 10,000-sample randomized simulation (`--max-steps=120` above, except `witnessRetryUnion`) and deterministically in `tia_runtime_isolation_test`, with canonical ITF traces exported below.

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
| `specs/traces/isolation_concurrent_contexts.itf.json` | Nominal (#27) | 46 | Concurrent contexts write to separate paged Probe tables, allocate 2 pages, skip unhit class, and deliver `Complete` `DirectAttribution` with zero contamination |
| `specs/traces/isolation_pooled_worker_spillover.itf.json` | Concurrency / Spillover (#27) | 51 | Pooled worker (`NoContext`) executes earlier Invocation 1's orphaned task during Invocation 2 into global Spillover without polluting Context 2; Spillover scope covers `{1, 2}` (`ScopeJvm`) |
| `specs/traces/isolation_spillover_whole_run.itf.json` | Conservative fallback (#27) | 15 | Unbound thread hit without active context (`OriginExternalUnknown`) widens Spillover scope to `ScopeRun` covering all 3 invocations in the Test run |
| `specs/traces/isolation_shared_clinit.itf.json` | Shared setup (#27) | 33 | One-time `<clinit>` triggered while Context 1 is active records into `clinitProbes` and delivers `SharedClinitAttribution(1)` covering `{1, 2}`, distinct from Spillover |
| `specs/traces/isolation_context_switch_lock_order.itf.json` | Lock ordering (#27) | 35 | Consumer delivery (`ConsumerLock`), collector (`StoreLock` -> `ContextLock`), and context switch (`ContextLock`) form an acyclic 2-hop chain and unwind cleanly |
| `specs/traces/isolation_retry_and_cached_reset.itf.json` | Retry / edge (#27) | 56 | Active frame writes to cached context table ref across Reset, failed Attempt 1 and passed Attempt 2 retain separate hits and union into `perTestAttemptUnion(1)` |
| `specs/traces/isolation_racing_and_delivery_failures.itf.json` | Failure / race (#27) | 40 | Racing buffered write yields `Unknown`, delivery failures record `Incomplete` and `Unknown`, and quiescent `resetAll` reclaims all live probe tables |
