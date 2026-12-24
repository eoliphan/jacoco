# TIA Runtime Formal Specification (`specs/tia_runtime.qnt`)

This directory holds the executable Quint `0.32.0` specification, test suite, rejected-design counterexample model, exported ITF traces, and verification record for JaCoCo TIA runtime collection, Reset, and snapshot delivery (issue #25, parent #4).

## Scope and ADR alignment

The specification models the Candidate 2 Stage 1 runtime protocol before Java implementation:

- Cached `boolean[]` probe array references held by active method frames across Reset boundaries.
- Weak-memory buffered probe writes (`BASTORE` enters a per-writer store buffer and flushes to shared `liveProbes` without holding the store lock, including after frame exit or between read and clear).
- Single-pass fused `collectHitsAndReset`: acquires `StoreLock`, copies hit-bearing classes into an independent `ExecutionDataSnapshot`, clears only hit-bearing live arrays in place without replacing array references, skips unhit classes, and releases `StoreLock` before consumer delivery.
- Standalone `reset()` and class lookup `getExecutionData()` (both initial synchronized lookup and lock-free entry for already-loaded classes).
- Durable snapshot retention until consumer delivery succeeds or failure is explicitly recorded, with completeness classification (`Complete`, `Incomplete`, `Unknown`) per ADR-0008, ADR-0011, and ADR-0013.

Out of scope for this milestone (tracked in #26 and #27): concurrent `Test invocation` lifecycles, retries, pooled worker spillover, per-context probe tables, `<clinit>` shared evidence, harness reconciliation for missing JVMs, and Java code.

## Files

- `specs/tia_runtime.qnt`: main runnable specification (`module tia_runtime`) with state machine, safety invariants, and reachability witnesses.
- `specs/tia_runtime_test.qnt`: deterministic scenario tests, witness tests, and a 10,000-sample randomized safety test (`module tia_runtime_test`).
- `specs/tia_runtime_dirty_init.qnt`: rejected-design model (`module tia_runtime_dirty_init`) demonstrating why dirty marking at array access (`$jacocoInit()`) fails when an active frame holds a cached probe array across Reset.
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
- Snapshot cap (`MAX_SNAPSHOTS`): `2` (sufficient for multi-Reset cycles and concurrent pending snapshot retention)

### `tia_runtime_dirty_init`

- Classes (`CLASSES`): `Set(1)`
- Probes (`PROBES`): `Set(1, 2)`
- Writers: 1 writer with cached frame and weak-memory write buffer

## Safety invariants

1. `quiescentCollectionLossless` (ADR-0011): whenever writers stopped, their earlier writes were visible in shared memory, and they stayed stopped through Reset, the collected snapshot captures every visible hit (and every executed hit in a clean interval) without loss.
2. `quiescentReclamation`: immediately after a quiescent Reset (fused `collectHitsAndReset` or standalone `reset()`), zero stale probe bits remain in `liveProbes` and all write buffers are empty.
3. `noCyclicLockWait`: no self-wait or cyclic lock wait exists across `getExecutionData`, fused `collectHitsAndReset`, `reset`, and consumer delivery; the collector never holds `ConsumerLock` and releases `StoreLock` before delivery.
4. `snapshotRetentionAndImmutability` (ADR-0013): every created snapshot stays in `pendingSnapshots` until delivery succeeds or failure is recorded in `resolvedIds`, and both pending snapshots and delivered records match the immutable creation-time hits recorded in `immutableSnapshotHits` across later probe writes and Resets.
5. `deliveryCompletenessSafety` (ADR-0008, ADR-0011, ADR-0013): known delivery loss yields `Incomplete`, uncertain delivery yields `Unknown`, racing writes never yield `Complete` (`Unknown` on `DeliveredOk`), and `Complete` requires both `DeliveredOk` and `wasQuiescent`. Neither known loss nor uncertainty degrades to an empty `Complete` result.
6. `hitsOnlyForLoadedClasses`: live probe hits exist only for classes registered in `loadedClasses`.

`allInvariants` is the conjunction of all six invariants.

## Verification commands and results

### 1. Typecheck and tests (CI `formal-specs` parity)

```bash
quint typecheck specs/tia_runtime.qnt
quint typecheck specs/tia_runtime_test.qnt
quint typecheck specs/tia_runtime_dirty_init.qnt
quint test specs/tia_runtime_dirty_init.qnt
quint test specs/tia_runtime_test.qnt
```

Results:

- All three files pass `quint typecheck` with zero errors.
- `tia_runtime_dirty_init`: 1 passing (`dirtyInitCachedFrameCounterexampleTest`).
- `tia_runtime_test`: 10 passing (9 deterministic scenario tests covering nominal quiescent collection, cached frame across Reset, mid-collect buffered flush race, writer resuming before Reset finishes, known delivery loss, uncertain delivery, lock-free delivery with callback lookup and snapshot immutability, quiescent standalone reset, and session ID capture, plus `randomizedAllInvariantsTest` over 10,000 samples).

### 2. Randomized simulation (10,000 samples)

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

A deeper 10,000-sample run at `--max-steps=100` (seed `0x2e0eeeead4c10386`, 4,252 ms, 2,352 traces/s) also found no violation and reached all 8 witnesses (`witnessCachedWriteAcrossReset` in 85.95% of traces, `witnessFailedDeliveryKnownLoss` in 54.97%, `witnessFailedDeliveryUncertain` in 55.83%).

### 3. Bounded model checking (`quint verify`)

#### Safety invariants (Apalache `0.56.1`)

```bash
quint verify specs/tia_runtime.qnt \
  --backend=apalache \
  --invariant=allInvariants \
  --max-steps=6
```

Result: `verified-bounded` within 6 steps (`[ok] No violation found`, 33,555 ms, 16 verification conditions across 21 transitions, `The outcome is: NoError`).

#### Exhaustive reachability witnesses (TLC `2.19`)

Each negated witness (`not(witness)`) was checked with TLC breadth-first search. A violation of the negated invariant proves the target scenario is reachable and reports its minimum step depth:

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

## Non-claims

- Bounded model checking establishes `allInvariants` only within the stated step and domain bounds; it does not prove correctness at greater depths, larger actor or class counts, or unbounded runs.
- Simulation is finite random sampling and is not a proof.
- Reachable witnesses prove that scenarios can occur within the bound; they do not prove liveness ("eventually must occur").
- These specifications model the protocol design and do not verify Java code directly.

## Exported ITF traces (`specs/traces/`)

| Trace file | Category | States | Scenario |
| --- | --- | ---: | --- |
| `specs/traces/nominal_quiescent_collect.itf.json` | Nominal | 17 | Quiescent write, unhit class skipped, fused collect+Reset, `Complete` delivery, zero stale bits |
| `specs/traces/cached_frame_across_reset.itf.json` | Nominal / edge | 22 | Active frame caches array before Reset, writes probe 2 across Reset without re-lookup, next quiescent collect captures probe 2 |
| `specs/traces/racing_write_unknown.itf.json` | Failure / race | 15 | Buffered write flushes between scan and clear, wiped by Reset, delivery classified `Unknown` |
| `specs/traces/delivery_known_loss_incomplete.itf.json` | Failure | 13 | Quiescent snapshot created after Reset, delivery fails with known loss, recorded as `Incomplete` |
| `specs/traces/delivery_uncertain_unknown.itf.json` | Failure | 13 | Quiescent snapshot created after Reset, delivery outcome uncertain, recorded as `Unknown` |
| `specs/traces/rejected_dirty_init_counterexample.itf.json` | Rejected design | 7 | Apalache 6-step counterexample where `$jacocoInit()` dirty marking loses a buffered write flushed after Reset and leaves a stale probe bit |
| `specs/traces/rejected_dirty_init_active_frame.itf.json` | Rejected design | 9 | Deterministic counterexample where an active cached frame writes probe 2 after Reset without re-calling `$jacocoInit()`, violating losslessness and reclamation |
