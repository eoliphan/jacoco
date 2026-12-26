# Probe Algebra Formal Specification Verification Record (Issue #28)

This record documents the Quint model in [`specs/probe_algebra.qnt`](probe_algebra.qnt) for issue `#28` (parent `#5`).

## Scope and ADR Alignment

In scope (`#28`):

- Extended probe array layout `[0..N_std-1 | N_std..N_std+M_entry-1]` across all four empty and nonempty quadrants: `(N_std = 0, M_entry = 0)`, `(N_std = 0, M_entry > 0)`, `(N_std > 0, M_entry = 0)`, and `(N_std > 0, M_entry > 0)`.
- Stock single-predecessor Control flow forest backward Coverage inference matching `InstructionsBuilder`, `Instruction`, `MethodCoverageImpl`, `SourceNodeImpl`, and `ClassCoverageImpl` (`ADR-0001`, `ADR-0003`).
- Standard coverage non-interference: for a fixed standard prefix `p[0..N_std-1]`, every modeled tail layout and tail hit vector preserves standard Probe ID meanings and per-element standard coverage (instruction, branch, line, method, complexity, and class).
- Separate Method-entry observation resolution to target executable methods without mutating standard counters.
- Distinction between an unavailable missing tail (`TailUnavailable`, `EntryUnavailable`) and a present tail with zero hits (`TailNoHits`, `EntryNotHit`).
- Probe layout compatibility determined by class identity (`classId`, `className`) and per-ID `ProbeMeaning`, not by total probe count alone (`ADR-0002`, `ADR-0010`, `ADR-0014`).
- Rejected design modules with reproducible counterexamples.

Out of scope for `#28`:

- Coverage filter composition (`ignore`, `merge`, `replaceBranches`), Kotlin SMAP cross-class inline fragments, and `STANDARD` vs `TIA_SAFE` filter policies (`#29` / `#5`).
- Java production code, bytecode instrumentation, and downstream test selection soundness (`ADR-0005`).
- Universal mathematical claims beyond the documented model bounds.

## Toolchain and Versions

- Specification tool: Quint `0.32.0` (`/opt/homebrew/bin/quint`)
- Simulation backend: Quint Rust evaluator `v0.6.0`
- Model checking backend: Apalache `0.56.1` (build `70cdaf4`)
- JVM runtime: Oracle GraalVM `25.0.5.0.3` (`aarch64`, macOS)

## Model Bounds and Assumptions

| Dimension | Bound | Notes |
|---|---|---|
| Class CFG topologies (`CFG_IDS`) | 5 (`0..4`) | Abstract-only empty class (`N_std=0`), executable class with zero standard probes (`N_std=0`), linear chain + `-g:none` + abstract method (`N_std=2`), multi-tree branching forest (`N_std=4`), and shared-line branching class (`N_std=4`). |
| Instructions per class (`MAX_INSNS`) | `<= 5` (`0..4`) | Each instruction has 0, 1, or 2 outgoing branches (`NoEdge`, `EdgeToInsn`, `EdgeToProbe`). |
| Single-predecessor forest depth | `<= 4` | Fixed-point backward propagation unrolls 4 passes; `cfgForestWellFormed` asserts exact fixed-point convergence on every state. |
| Standard probes (`MAX_STD_PROBES`) | `0..4` | Each ID in `[0..N_std-1]` binds to a unique `(methodId, insnId, branchId)` edge. |
| Tail Method-entry probes (`MAX_ENTRY_PROBES`) | `0..2` | Tail layouts cover empty `[]`, selective `[m0]` and `[m1]`, full `[m0, m1]`, and reordered `[m1, m0]`. Abstract/non-code methods never receive entry probes. |
| Total Probe IDs (`MAX_TOTAL_PROBES`) | `0..6` (`0..5`) | Disjoint contiguous partition `[0..N_std-1]` and `[N_std..N_std+M_entry-1]`. |
| Source lines (`LINE_UNIVERSE`) | `{10, 20, 30, 40}` plus `UNKNOWN_LINE (-1)` | Covers shared lines within a method, shared lines across methods, and `-g:none`. |
| Peer layout cases (`PEER_KINDS`) | 8 | Exact copy, standard-only, alternate tail, swapped tail with same count, permuted standard probes with same count, shifted `(N_std, M_entry)` split with same count, mismatched `classId`, and aliased `className`. |

Key assumptions:

- Stock `ClassAnalyzer` ignores `visitTotalProbeCount` and reads `probes[pid]` only for standard probes in `[0..N_std-1]`.
- Execution data with `execPresent = false` corresponds to `probes == null` in `ClassAnalyzer` (all standard probes treated as unhit; tail entry observations unavailable).
- Tail entry probes are assigned only to executable methods (`containsCode = true`), enforcing the `MethodAnalyzer.accept()` guard on abstract and native methods.

## Modules and Named Definitions

- `probe_algebra_model`: Pure domain types, stock single-predecessor forest analysis, tail layout builders, separate Method-entry observation helpers, Probe ID meaning compatibility predicates, and the 5 `ClassCfg` topologies.
- `probe_algebra` (default main module for CI `formal-specs`):
  - Inductive domain invariant: `typeOK`.
  - Named safety invariants (7, plus `allInvariants`):
    - `cfgForestWellFormed`
    - `layoutPartitionWellFormed`
    - `standardMeaningsPreserved`
    - `standardCoverageNonInterference`
    - `methodEntryResolvesSeparately`
    - `missingTailIsUnavailableNotZeroHits`
    - `compatibilityDependsOnMeaningNotCount`
  - Named reachability witnesses (10):
    - `witnessEmptyStdEmptyTail`
    - `witnessEmptyStdNonemptyTail`
    - `witnessNonemptyStdEmptyTail`
    - `witnessNonemptyStdNonemptyTail`
    - `witnessBackwardInferenceThroughChain`
    - `witnessImplicitExceptionEntryOnly`
    - `witnessMissingTailUnavailable`
    - `witnessZeroHitTailAvailable`
    - `witnessSameCountDifferentMeaningRejected`
    - `witnessDifferentCountPrefixCompatible`
  - Scenario and randomized CI tests (12 `run ...Test` definitions):
    - `emptyStdAndEmptyTailTest`
    - `emptyStdAndNonemptyTailTest`
    - `backwardForestInferenceAndNonInterferenceTest`
    - `implicitExceptionEntrySeparateFromStandardTest`
    - `missingTailDiffersFromZeroHitTailTest`
    - `selectiveTailUnavailableForOmittedMethodTest`
    - `sameCountSwappedTailRejectedTest`
    - `sameCountPermutedStdAndSplitShiftRejectedTest`
    - `differentCountStandardPrefixCompatibleTest`
    - `classIdentityMismatchRejectedTest`
    - `absentExecutionDataTest`
    - `randomizedAllInvariantsTest` (checks `typeOK and allInvariants` across 20 transitions in `quint test` for CI parity)
- Rejected design modules (each with its own `init`, `step`, and failing invariant):
  - `probe_algebra_rejected_prefix_entry` (`rejectedPrefixStandardNonInterference`): prefix-placed entry probes shift standard Probe IDs and corrupt stock coverage.
  - `probe_algebra_rejected_entry_folded_into_std` (`rejectedFoldedStandardNonInterference`): folding tail Method-entry hits into standard counters perturbs standard coverage on implicit-exception aborts.
  - `probe_algebra_rejected_missing_tail_as_false` (`rejectedMissingTailDistinction`): coercing an absent tail to `EntryNotHit` conflates missing tail observations with zero hits.
  - `probe_algebra_rejected_count_only_compat` (`rejectedCountOnlyRejectsMismatchedMeanings`, `rejectedCountOnlyAllowsCompatiblePrefix`): checking compatibility by `(classId, className, totalProbes)` causes both false positives on swapped/permuted Probe ID meanings and false negatives on compatible standard prefixes.

## Verification Commands and Results

All commands run from the repository root with Quint `0.32.0`.

### 1. Typecheck, Scenario, and Randomized CI Tests

```bash
quint typecheck specs/probe_algebra.qnt
quint test specs/probe_algebra.qnt
```

- `quint typecheck`: passed with 0 errors across all 6 modules (`probe_algebra_model`, `probe_algebra`, and 4 rejected-design modules).
- `quint test`: 12 passing tests (`132,408ms`, 11 deterministic scenario tests plus `randomizedAllInvariantsTest` over 10,000 randomized 20-step traces checking `typeOK and allInvariants`).

### 2. Simulation (10,000 Samples, Invariants, and Witnesses)

CI `formal-specs` command:

```bash
quint run specs/probe_algebra.qnt --max-samples=10000
```

- Result: `[ok] No violation found` across 10,000 samples (`max-steps=20`, trace length 21).

Full invariant and witness simulation command:

```bash
quint run specs/probe_algebra.qnt --max-samples=10000 --max-steps=20 \
  --invariants typeOK cfgForestWellFormed layoutPartitionWellFormed standardMeaningsPreserved standardCoverageNonInterference methodEntryResolvesSeparately missingTailIsUnavailableNotZeroHits compatibilityDependsOnMeaningNotCount \
  --witnesses witnessEmptyStdEmptyTail witnessEmptyStdNonemptyTail witnessNonemptyStdEmptyTail witnessNonemptyStdNonemptyTail witnessBackwardInferenceThroughChain witnessImplicitExceptionEntryOnly witnessMissingTailUnavailable witnessZeroHitTailAvailable witnessSameCountDifferentMeaningRejected witnessDifferentCountPrefixCompatible
```

- Result: `[ok] No violation found` across 10,000 samples (`5,233ms`, 1,911 traces/second, `max-steps=20`, seed `0xd424acefdfd93698`, Rust backend `v0.6.0`).
- Simulation is sampled and not exhaustive; model checking results follow below.
- Witness reachability across 10,000 explored traces:
  - `witnessEmptyStdEmptyTail`: 8,344 / 10,000 (83.44%)
  - `witnessEmptyStdNonemptyTail`: 3,485 / 10,000 (34.85%)
  - `witnessNonemptyStdEmptyTail`: 6,676 / 10,000 (66.76%)
  - `witnessNonemptyStdNonemptyTail`: 8,961 / 10,000 (89.61%)
  - `witnessBackwardInferenceThroughChain`: 7,696 / 10,000 (76.96%)
  - `witnessImplicitExceptionEntryOnly`: 4,693 / 10,000 (46.93%)
  - `witnessMissingTailUnavailable`: 9,444 / 10,000 (94.44%)
  - `witnessZeroHitTailAvailable`: 8,244 / 10,000 (82.44%)
  - `witnessSameCountDifferentMeaningRejected`: 8,572 / 10,000 (85.72%)
  - `witnessDifferentCountPrefixCompatible`: 8,246 / 10,000 (82.46%)

### 3. Model Checking with Apalache (`0.56.1`)

Inductive verification (unbounded trace depth over the documented finite model bounds):

```bash
quint verify specs/probe_algebra.qnt --backend=apalache \
  --inductive-invariant=typeOK --invariant=allInvariants
```

- Obligation `[1/3]` (`init => typeOK`): `NoError`.
- Obligation `[2/3]` (`typeOK /\ step => typeOK'`): `NoError`.
- Obligation `[3/3]` (`typeOK => allInvariants`, checking all 7 named invariants): `NoError` (all 7 state invariants hold).
- Total result: `[ok] No violation found (90,912ms)`.
- Claim scope: verified inductively for all trace depths within the finite model bounds tabulated above (not beyond those bounds).

Bounded model checking (`--max-steps=2`, covering `init` through 2 transitions across the full reachable state-space diameter):

```bash
quint verify specs/probe_algebra.qnt --backend=apalache --max-steps=2 \
  --invariants layoutPartitionWellFormed standardMeaningsPreserved missingTailIsUnavailableNotZeroHits
```

- Result: `[ok] No violation found (24,252ms)` across States 0..2 (`The outcome is: NoError`).
- Together with the inductive verification above (`90,912ms`), every named invariant in `allInvariants` is verified by Apalache `0.56.1` well within the 30-minute command limit.

### 4. Rejected Designs (Reproducible Counterexamples)

Each rejected design lives in its own module with its own `init`, `step`, and failing invariant. All 5 checks produce expected counterexamples under Apalache (`0.56.1`, `--max-steps=2`) and exit non-zero (`1`):

| Rejected design module | Invariant checked | Command | Apalache result | Counterexample summary |
|---|---|---|---|---|
| `probe_algebra_rejected_prefix_entry` | `rejectedPrefixStandardNonInterference` | `quint verify specs/probe_algebra.qnt --main=probe_algebra_rejected_prefix_entry --backend=apalache --max-steps=2 --invariant=rejectedPrefixStandardNonInterference` | Violation at State 0 (`6,180ms`) | Prefix entry probes occupy IDs `0..1` and shift standard probes to `2..3`, violating standard Probe ID meaning preservation immediately. |
| `probe_algebra_rejected_entry_folded_into_std` | `rejectedFoldedStandardNonInterference` | `quint verify specs/probe_algebra.qnt --main=probe_algebra_rejected_entry_folded_into_std --backend=apalache --max-steps=2 --invariant=rejectedFoldedStandardNonInterference` | Violation at State 1 (`4,856ms`) | `rejStdHits` all `false` and `rejTailHits[2] = true` marks method `0` covered in standard counters, contradicting stock analysis. |
| `probe_algebra_rejected_missing_tail_as_false` | `rejectedMissingTailDistinction` | `quint verify specs/probe_algebra.qnt --main=probe_algebra_rejected_missing_tail_as_false --backend=apalache --max-steps=2 --invariant=rejectedMissingTailDistinction` | Violation at State 1 (`4,002ms`) | `rejTailPresent = false` returns `EntryNotHit` instead of `EntryUnavailable`. |
| `probe_algebra_rejected_count_only_compat` | `rejectedCountOnlyRejectsMismatchedMeanings` | `quint verify specs/probe_algebra.qnt --main=probe_algebra_rejected_count_only_compat --backend=apalache --max-steps=2 --invariant=rejectedCountOnlyRejectsMismatchedMeanings` | Violation at State 1 (`4,802ms`) | `PeerSwappedTailSameCount` matches `(classId, className, totalProbes = 4)` while swapping tail target methods; count-only compatibility falsely accepts it. |
| `probe_algebra_rejected_count_only_compat` | `rejectedCountOnlyAllowsCompatiblePrefix` | `quint verify specs/probe_algebra.qnt --main=probe_algebra_rejected_count_only_compat --backend=apalache --max-steps=2 --invariant=rejectedCountOnlyAllowsCompatiblePrefix` | Violation at State 1 (`4,902ms`) | `PeerAlternateTail` preserves standard prefix meanings on `0..1` with `totalProbes = 3 != 4`; count-only compatibility falsely rejects it. |

## Maintenance Rule

Update [`specs/probe_algebra.qnt`](probe_algebra.qnt) and re-run the commands above before extending the model for filter composition (`#29`) or changing tail probe layout rules, probe layout compatibility checks, or method-entry observation handling in Java (`#6`, `#10`, `#47`).

