# Probe Algebra Formal Specification Verification Record (Issues #28 and #29)

This record documents the Quint model in [`specs/probe_algebra.qnt`](probe_algebra.qnt) for issues `#28` and `#29` (parent `#5`).

## Scope and ADR Alignment

In scope (`#28` and `#29`):

- Extended `Probe layout` `[0..N_std-1 | N_std..N_std+M_entry-1]` across all four empty and nonempty quadrants: `(N_std = 0, M_entry = 0)`, `(N_std = 0, M_entry > 0)`, `(N_std > 0, M_entry = 0)`, and `(N_std > 0, M_entry > 0)`.
- Stock single-predecessor `Control flow` forest backward `Coverage inference` matching `InstructionsBuilder`, `Instruction`, `MethodCoverageImpl`, `SourceNodeImpl`, and `ClassCoverageImpl` (`ADR-0001`, `ADR-0003`).
- `Coverage equivalence` (standard-analyzer non-interference): for a fixed standard prefix `p[0..N_std-1]` and fixed filter policy, every modeled tail layout and tail hit vector preserves standard `Probe ID` meanings and per-element standard coverage (instruction, branch, line, method, complexity, and class), both unfiltered (`#28`) and after `Coverage filter` composition (`#29`).
- Separate `Method-entry probe` observation resolution to target executable methods without mutating standard counters or leaking into standard cached probe sets.
- Distinction between an unavailable missing tail (`TailUnavailable`, `EntryUnavailable`) and a present tail with zero hits (`TailNoHits`, `EntryNotHit`).
- `Probe layout compatibility` determined by `Class ID`, class name, and per-ID `ProbeMeaning`, not by total probe count alone (`ADR-0002`, `ADR-0010`, `ADR-0014`).
- `Coverage filter` composition covering `ignore`, disjoint equivalence-class `merge`, and in-place `replaceBranches` over arbitrary `HashMap` iteration orders, with `applyMerges()` executed before `applyReplacements()` and merged `Instruction` values written back to all equivalence-class members (`MethodCoverageCalculator.java`).
- `TIA equivalence`: agreement between the precomputed static boolean-OR `Probe mapping` cache and operational `InstructionsBuilder` + `MethodCoverageCalculator` for binary instruction, method, class-line, and method-line hits across all modeled non-chaining filter compositions.
- Explicit analysis of chaining `replaceBranches` graphs and iteration orders, stating a sufficient non-chaining restriction and retaining reproducible counterexamples where chaining breaks order independence or static boolean-OR equivalence.
- Pre-filter Kotlin SMAP cross-class inline fragments computed before filtering (`ClassAnalyzer.calculateFragments`), skipping self-identity mappings and remaining distinct from filtered caller line results (`KotlinInlineFilter`).
- Strict separation of `STANDARD` (`PolicyStandard`) and `TIA_SAFE` (`PolicyTiaSafe`) filter policies (`ADR-0012`) in cache lookup and equivalence comparison.
- Audit of all 37 upstream JaCoCo filters in `Filters.all()` against the non-chaining restriction before `#6` (`#30`–`#34`) cache work starts.
- Rejected design modules with reproducible Apalache counterexamples.

Out of scope:

- Java `ProbeMappingCache` implementation (`#6`, `#30`–`#34`), bytecode instrumentation changes (`#10`, `#47`), and changes to upstream JaCoCo filters.
- Downstream `Test selection` soundness (`ADR-0005`).
- Universal mathematical claims beyond the documented finite model bounds.

## Sufficient Restriction for Static Boolean-OR Equivalence

Let `D = replacements.keySet()` be the set of instructions in a method that have a `replaceBranches` entry after `IFilter.filter()` completes (noting that `MethodCoverageCalculator.replaceBranches()` stores into a `HashMap`, so the last write per key wins deterministically in `FilterSet` order). For each `u` in `D`, let `Reads(u)` be the set of source instructions referenced by any `Replacements.InstructionBranch` in `replacements.get(u)`.

**Sufficient restriction (`isNonChainingFilter`):**

```text
For every u in D: (Reads(u) \ {u}) intersect D = empty set
```

Why this restriction suffices:

1. **Self-reads (`u` in `Reads(u)`) are safe.** `MethodCoverageCalculator.applyReplacements()` visits each key `u` in `D` once and reads `instructions.get(u)` before calling `instructions.put(u, replaced)`. Self-reads therefore always read the post-merge pre-replacement instruction `instructions_1[u]`.
2. **Order independence across all `HashMap` iteration orders.** Every source instruction read by `u` is either `u` itself (not yet overwritten) or outside `D` (never overwritten by `applyReplacements()`). Every permutation of `D` therefore yields the same `instructions` map.
3. **Exact static boolean-OR equivalence.** Backward propagation in the single-predecessor `InstructionsBuilder` forest is a static boolean OR over `[0..N_std-1]`. Phase 1 (`applyMerges()`) unions branch bitsets across each disjoint equivalence class and writes the merged `Instruction` back to every member, preserving static OR. Phase 2 (`applyReplacements()`) under `isNonChainingFilter` unions post-merge branch probe sets simultaneously without iteration-order sensitivity. Phase 3 (`ignore` plus non-representative exclusion) drops ignored instructions and computes per-method and per-line binary hits as static unions of kept instruction probe sets.
4. **Pre-filter Kotlin SMAP fragments.** `ClassAnalyzer.calculateFragments()` runs before `filter.filter()`, so each cross-class SMAP target line is a static boolean OR over pre-filter instruction probe sets, independent of `ignore`, `merge`, `replaceBranches`, and `STANDARD` vs `TIA_SAFE`.

Sufficiency vs necessity:

- Violating `isNonChainingFilter` can break both `HashMap` iteration-order independence and static boolean-OR equivalence on binary method and line hits (demonstrated by `chainUpstreamStringSwitchExhaustive`, `chainMutualCycle`, `probe_algebra_rejected_chaining_order`, and `probe_algebra_rejected_chaining_static_or`).
- Special idempotent chains can still happen to be order-independent by boolean OR idempotence (`(a | b) | b = a | b`), as demonstrated by `chainUpstreamIdempotentOverlap`. `isNonChainingFilter` is therefore a **sufficient** condition, not a strictly necessary one.
- **Required guard for `#6` / `#31`:** At cache-build time, inspect the recorded `replacements` map in `O(|replacements|)` time. Use the static boolean-OR mapping only when `isNonChainingFilter` holds; when any `u` in `D` reads a distinct `v != u` in `D`, reject the static mapping for that method/class and fall back to stock `Analyzer` analysis (or report unavailable evidence when fallback is unsafe).

## Upstream JaCoCo Filter Audit (37 Filters in `Filters.all()`)

Every filter registered in `org.jacoco.core.internal.analysis.filter.Filters.all()` (17 common, 1 non-Kotlin, 19 Kotlin; 37 total) was inspected at source level:

- **31 filters** call only `output.ignore(...)`. They never call `merge` or `replaceBranches`, and never read `probes`.
- **1 filter (`FinallyFilter`)** calls `output.ignore(...)` and `output.merge(...)`. `MethodCoverageCalculator.applyMerges()` runs before `applyReplacements()` and copies merged coverage to every equivalence-class member, preserving static boolean-OR equivalence.
- **5 filters** call `output.replaceBranches(...)` (in addition to `ignore`):
  1. `ExhaustiveSwitchFilter` (common): replaces `LOOKUPSWITCH`/`TABLESWITCH` `sw` via `Replacements.ignoreDefaultBranch(sw)`. Self-read only (`Reads(sw) = {sw}`).
  2. `KotlinWhenFilter` (Kotlin): replaces `LOOKUPSWITCH`/`TABLESWITCH` `sw` via `Replacements.ignoreDefaultBranch(sw)`. Self-read only (`Reads(sw) = {sw}`).
  3. `StringSwitchFilter` (common): replaces `ASTORE` `start`; reads `(sw, 0)`, jump instructions (`IFNE`/`IFEQ`/`GOTO`) inside `(start.getNext()..cursor)`, and an optional `IFNULL` instruction right after `start`.
  4. `KotlinWhenStringFilter` (Kotlin): replaces `LOOKUPSWITCH`/`TABLESWITCH` `sw`; reads `(sw, 0)` and jump instructions (`IFEQ`/`GOTO`) inside `(sw.getNext()..cursor)`.
  5. `KotlinSafeCallOperatorFilter` (Kotlin): replaces `IFNULL` (and optional `IFNONNULL`) instructions; reads self and `(nullTarget, 0)`, where `nullTarget` is `POP`, `ACONST_NULL`, or a non-`JUMP_INSN`/non-switch instruction at the Elvis RHS label.

### Violation Report Before Cache Work (`#6`, `#30`–`#34`)

No single upstream filter violates `isNonChainingFilter` on its own. However, because `Filters.all()` runs all common and Kotlin filters sequentially into one `MethodCoverageCalculator` without checking prior `ignore` or `replaceBranches` entries, **current upstream cross-filter compositions can violate `isNonChainingFilter`**:

1. **Order-sensitive violation: `StringSwitchFilter` + `ExhaustiveSwitchFilter` (common / ECJ) or `StringSwitchFilter` + `KotlinWhenFilter` (Kotlin).**
   - `StringSwitchFilter` replaces `ASTORE` (`u`) reading `(sw, 0)` (the switch default branch) and ignores `sw`.
   - Neither `ExhaustiveSwitchFilter` nor `KotlinWhenFilter` skips already-ignored instructions. If `sw.dflt` leads to `MatchException` / `IncompatibleClassChangeError` (same line, e.g., ECJ `switch (str)` with a same-line default throw) or `NoWhenBranchMatchedException` / `throwNoWhenBranchMatchedException` (e.g., Kotlin `when (str) { ... else -> throw NoWhenBranchMatchedException() }`; `KotlinWhenFilter.java:45` notes it cannot distinguish handwritten throws), that second filter also calls `replaceBranches(sw, Replacements.ignoreDefaultBranch(sw))`.
   - `ignoreDefaultBranch(sw)` shifts old branch `(sw, 1)` into new branch `(sw, 0)`. This forms an order-sensitive chain `ASTORE -> sw`: iterating `ASTORE` before `sw` reads old `(sw, 0)`, while iterating `sw` before `ASTORE` reads old `(sw, 1)`. Both branch coverage and binary method/line hits can diverge across `HashMap` iteration orders (verified in `probe_algebra_rejected_chaining_order` and `probe_algebra_rejected_chaining_static_or`).
2. **Idempotent structural violation: `StringSwitchFilter` + `KotlinWhenStringFilter` (Kotlin single-hashCode `when (String)`).**
   - On a Kotlin 1.5+ single-hashCode `when (s)` using `IFEQ dflt` on the last comparison (`ASTORE s; ALOAD s; String.hashCode; LOOKUPSWITCH sw; ...; IFEQ dflt`), `StringSwitchFilter` replaces `ASTORE` reading `(sw, 0)` and `KotlinWhenStringFilter` also replaces `sw` with the same branch-0 union `{(sw, 0), (IFEQ, 1)}`.
   - This violates strict `isNonChainingFilter` (`ASTORE -> sw`), although both `HashMap` orders yield identical boolean coverage by OR idempotence (`chainUpstreamIdempotentOverlap`).
3. **Potential cross-filter chain: `StringSwitchFilter` + `KotlinSafeCallOperatorFilter` (Kotlin nullable `when (String?)`).**
   - `StringSwitchFilter` on nullable `when` matches `DUP; IFNULL label` where `label` begins with `POP` (seen in `KotlinWhenStringTarget/1.6.20/nullable_case.txt`) and adds `(ifNull, 1)` to `replacements[ASTORE]`. If surrounding bytecode causes `KotlinSafeCallOperatorFilter.findChains()` to include that same `IFNULL` (via a shared `POP` label or preceding `IFNONNULL`), `KotlinSafeCallOperatorFilter` writes `replacements[ifNull]` reading `(nullTarget, 0)`, forming an order-sensitive chain `ASTORE -> ifNull`.
   - Conversely, `KotlinSafeCallOperatorFilter.isUnoptimizedSafeCallFollowedByElvis()` excludes jump and switch targets for `nullTarget` but does not syntactically exclude `ASTORE`. Standard `kotlinc` emits a push before `ASTORE`, so this does not arise in normal Kotlin output, but synthetic bytecode could chain `ifNull -> ASTORE`.

Additional implementation finding for `#6`: `KotlinInlineFilter` (`firstGeneratedLineNumber`) and `KotlinSerializableFilter` (`lineNumber`) maintain per-class mutable instance state (`IFilter.java:21`). The cache builder must instantiate a fresh `Filters.all()` per class just as `ClassAnalyzer` does.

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
| Single-predecessor forest depth | `<= 4` | Both `propagateCoverage` and `propagateProbeSets` unroll 4 passes; `cfgForestWellFormed` asserts exact fixed-point convergence on every state. |
| Standard probes (`MAX_STD_PROBES`) | `0..4` | Each ID in `[0..N_std-1]` binds to a unique `(methodId, insnId, branchId)` edge. |
| Tail Method-entry probes (`MAX_ENTRY_PROBES`) | `0..2` | Tail layouts cover empty `[]`, selective `[m0]` and `[m1]`, full `[m0, m1]`, and reordered `[m1, m0]`. Abstract/non-code methods never receive entry probes. |
| Total Probe IDs (`MAX_TOTAL_PROBES`) | `0..6` (`0..5`) | Disjoint contiguous partition `[0..N_std-1]` and `[N_std..N_std+M_entry-1]`. |
| Source lines (`LINE_UNIVERSE`) | `{10, 20, 30, 40}` plus `UNKNOWN_LINE (-1)` | Covers shared lines within a method, shared lines across methods, and `-g:none`. |
| Peer layout cases (`PEER_KINDS`) | 8 | Exact copy, standard-only, alternate tail, swapped tail with same count, permuted standard probes with same count, shifted `(N_std, M_entry)` split with same count, mismatched `classId`, and aliased `className`. |
| Non-chaining filter scenarios (`FILTER_IDS`) | 6 (`0..5`) | No filter (`0`), structural + generated-code ignore (`1`), `FinallyFilter` merge (`2`), merge-before-multi-target-replace + policy (`3`), pre-filter Kotlin SMAP + `KotlinInlineFilter` (`4`), and `KotlinSafeCallOperatorFilter` shared-target multi-replace (`5`). |
| Chaining filter scenarios | 3 | Upstream `StringSwitchFilter` + `ExhaustiveSwitchFilter`/`KotlinWhenFilter` chain, mutual cycle `i0 <-> i1`, and idempotent upstream `StringSwitchFilter` + `KotlinWhenStringFilter` overlap. |
| Replacement iteration orders | 2 (`forwardOrder`, `reverseOrder`) | Covers all `2! = 2` permutations for every modeled 2-target `replaceBranches` composition. |
| Filter policies (`FILTER_POLICIES`) | 2 (`PolicyStandard`, `PolicyTiaSafe`) | Tracked independently for query (`filterPolicy`) and cache entry (`cachePolicy`) to exercise both matching and mismatched lookups. |
| Kotlin SMAP cross-class targets (`SMAP_TARGET_UNIVERSE`) | 3 targets on `example/KotlinInlineCallee` (lines `100`, `101`, `200`) plus self-identity mapping on `cfg.className` line `10` | Exercises multi-line repeat mappings, multiple cross-class mappings, self-identity skip, and `KotlinInlineFilter` exclusion of lines `>= 20`. |

Key assumptions:

- All 37 JaCoCo filters are static (`IFilter.filter` never inspects `probes`).
- Stock `ClassAnalyzer` invokes `calculateFragments(instructions)` before `filter.filter()` and `MethodCoverageCalculator.calculate()`, ignores `visitTotalProbeCount`, and reads `probes[pid]` only for standard probes in `[0..N_std-1]`.
- Execution data with `execPresent = false` corresponds to `probes == null` in `ClassAnalyzer` (all standard probes treated as unhit; tail entry observations unavailable).
- Tail entry probes are assigned only to executable methods (`containsCode = true`), enforcing the `MethodAnalyzer.accept()` guard on abstract and native methods.
- `PolicyTiaSafe` suppresses generated-code exclusions (`RecordsFilter`, `EnumFilter`, `AnnotationGeneratedFilter` per `ADR-0012`) while keeping structural bytecode filters active.

## Modules and Named Definitions

- `probe_algebra_model`: Pure domain types, stock single-predecessor forest analysis, tail layout builders, separate Method-entry observation helpers, Probe ID meaning compatibility predicates, operational `MethodCoverageCalculator` (`applyMergesOperational`, `applyReplacementsOperational`, filtered counters), pre-filter Kotlin SMAP extraction, static boolean-OR cache (`propagateProbeSets`, `staticApplyMerges`, `staticApplyReplacements`, `cached*Probes`, `cacheEntryCompatible`), `isNonChainingFilter`, 5 `ClassCfg` topologies, 6 non-chaining filter scenarios, and 3 chaining filter specs.
- `probe_algebra` (default main module for CI `formal-specs`):
  - Inductive domain invariant: `typeOK`.
  - Named safety invariants (13, plus `allInvariants`):
    - `#28` invariants (7): `cfgForestWellFormed`, `layoutPartitionWellFormed`, `standardMeaningsPreserved`, `standardCoverageNonInterference` (extended to cover both unfiltered and filtered standard coverage), `methodEntryResolvesSeparately`, `missingTailIsUnavailableNotZeroHits`, `compatibilityDependsOnMeaningNotCount`.
    - `#29` invariants (6): `filterSpecWellFormed`, `mergePrecedesReplacementAndOrderIndependent`, `cachedBinaryHitsMatchOperational`, `kotlinInlineFragmentsPreFilterAndDistinct`, `filterPoliciesCannotBeConfused`, `tailEntryObservationsSeparateFromFilterCache`.
  - Named reachability witnesses (19): 10 `#28` layout/inference/compatibility witnesses plus 9 `#29` filter/merge/replacement/SMAP/policy witnesses (`witnessFilterIgnoreActive`, `witnessFilterMergePropagatesHit`, `witnessMergeFeedsReplacement`, `witnessNonChainingMultiReplacement`, `witnessKotlinSmapHitWhileFilteredLineExcluded`, `witnessPolicyTiaSafeRetainsStandardFilteredMethod`, `witnessPolicyMismatchRejected`, `witnessStandardCoverageFilteredNonInterference`, `witnessCachedLineAndMethodHitMatch`).
  - Scenario and randomized CI tests (20 `run ...Test` definitions): 11 `#28` deterministic tests, 8 `#29` deterministic tests (covering merge-before-replace and both orders, shared-line cross-method ignore and policy switch, safe-call shared target, pre-filter Kotlin SMAP distinct from filtered lines, `STANDARD` vs `TIA_SAFE` policy separation, upstream chaining order sensitivity, mutual cycle vs idempotent overlap, and filtered tail non-interference), plus `randomizedAllInvariantsTest` (checking `typeOK and allInvariants` across 10,000 randomized 20-step traces in `quint test` for CI parity).
- Rejected design modules (9 modules, 10 failing invariants):
  - `#28` modules (4 modules, 5 invariants): `probe_algebra_rejected_prefix_entry`, `probe_algebra_rejected_entry_folded_into_std`, `probe_algebra_rejected_missing_tail_as_false`, `probe_algebra_rejected_count_only_compat` (2 invariants).
  - `#29` modules (5 modules, 5 invariants):
    - `probe_algebra_rejected_chaining_order` (`rejectedChainingOrderIndependence`)
    - `probe_algebra_rejected_chaining_static_or` (`rejectedChainingStaticOrMatchesAllOrders`)
    - `probe_algebra_rejected_replace_before_merge` (`rejectedReplaceBeforeMergeMatchesStock`)
    - `probe_algebra_rejected_postfilter_smap` (`rejectedPostFilterSmapMatchesPreFilter`)
    - `probe_algebra_rejected_policy_confusion` (`rejectedPolicyIgnoredCacheEquivalence`)

## Verification Commands and Results

All commands run from the repository root with Quint `0.32.0`.

### 1. Typecheck, Scenario, and Randomized CI Tests

```bash
quint typecheck specs/probe_algebra.qnt
quint test specs/probe_algebra.qnt
```

- `quint typecheck`: passed with 0 errors across all 11 modules (`probe_algebra_model`, `probe_algebra`, and 9 rejected-design modules). All 9 `specs/*.qnt` files in the repository also typecheck with 0 errors.
- `quint test`: 20 passing tests (`296,678ms`, 19 deterministic scenario tests plus `randomizedAllInvariantsTest` over 10,000 randomized 20-step traces checking `typeOK and allInvariants`).

### 2. Simulation (10,000 Samples, Invariants, and Witnesses)

CI `formal-specs` command:

```bash
quint run specs/probe_algebra.qnt --max-samples=10000
```

- Result: `[ok] No violation found` across 10,000 samples (`265ms`, 37,736 traces/second, `max-steps=20`, trace length 21, seed `0x9d8495fe993e37ef`, Rust backend `v0.6.0`).

Full invariant and witness simulation command:

```bash
quint run specs/probe_algebra.qnt --max-samples=10000 --max-steps=20 \
  --invariants typeOK cfgForestWellFormed layoutPartitionWellFormed standardMeaningsPreserved standardCoverageNonInterference methodEntryResolvesSeparately missingTailIsUnavailableNotZeroHits compatibilityDependsOnMeaningNotCount filterSpecWellFormed mergePrecedesReplacementAndOrderIndependent cachedBinaryHitsMatchOperational kotlinInlineFragmentsPreFilterAndDistinct filterPoliciesCannotBeConfused tailEntryObservationsSeparateFromFilterCache \
  --witnesses witnessEmptyStdEmptyTail witnessEmptyStdNonemptyTail witnessNonemptyStdEmptyTail witnessNonemptyStdNonemptyTail witnessBackwardInferenceThroughChain witnessImplicitExceptionEntryOnly witnessMissingTailUnavailable witnessZeroHitTailAvailable witnessSameCountDifferentMeaningRejected witnessDifferentCountPrefixCompatible witnessFilterIgnoreActive witnessFilterMergePropagatesHit witnessMergeFeedsReplacement witnessNonChainingMultiReplacement witnessKotlinSmapHitWhileFilteredLineExcluded witnessPolicyTiaSafeRetainsStandardFilteredMethod witnessPolicyMismatchRejected witnessStandardCoverageFilteredNonInterference witnessCachedLineAndMethodHitMatch
```

- Result: `[ok] No violation found` across 10,000 samples (`74,245ms`, 135 traces/second, `max-steps=20`, seed `0x5a796c738e2c6906`, Rust backend `v0.6.0`).
- Simulation is sampled and not exhaustive; Apalache model checking results follow below.
- Witness reachability across 10,000 explored traces (all 19 witnesses reached):
  - `witnessEmptyStdEmptyTail`: 7,876 / 10,000 (78.76%)
  - `witnessEmptyStdNonemptyTail`: 3,060 / 10,000 (30.60%)
  - `witnessNonemptyStdEmptyTail`: 6,065 / 10,000 (60.65%)
  - `witnessNonemptyStdNonemptyTail`: 8,487 / 10,000 (84.87%)
  - `witnessBackwardInferenceThroughChain`: 7,042 / 10,000 (70.42%)
  - `witnessImplicitExceptionEntryOnly`: 4,107 / 10,000 (41.07%)
  - `witnessMissingTailUnavailable`: 9,138 / 10,000 (91.38%)
  - `witnessZeroHitTailAvailable`: 7,722 / 10,000 (77.22%)
  - `witnessSameCountDifferentMeaningRejected`: 7,954 / 10,000 (79.54%)
  - `witnessDifferentCountPrefixCompatible`: 7,681 / 10,000 (76.81%)
  - `witnessFilterIgnoreActive`: 7,648 / 10,000 (76.48%)
  - `witnessFilterMergePropagatesHit`: 958 / 10,000 (9.58%)
  - `witnessMergeFeedsReplacement`: 513 / 10,000 (5.13%)
  - `witnessNonChainingMultiReplacement`: 3,562 / 10,000 (35.62%)
  - `witnessKotlinSmapHitWhileFilteredLineExcluded`: 4,359 / 10,000 (43.59%)
  - `witnessPolicyTiaSafeRetainsStandardFilteredMethod`: 2,902 / 10,000 (29.02%)
  - `witnessPolicyMismatchRejected`: 9,923 / 10,000 (99.23%)
  - `witnessStandardCoverageFilteredNonInterference`: 6,195 / 10,000 (61.95%)
  - `witnessCachedLineAndMethodHitMatch`: 8,492 / 10,000 (84.92%)

### 3. Model Checking with Apalache (`0.56.1`)

Inductive verification (unbounded trace depth over the documented finite model bounds):

```bash
quint verify specs/probe_algebra.qnt --backend=apalache \
  --inductive-invariant=typeOK --invariant=allInvariants
```

- Obligation `[1/3]` (`init => typeOK`): `NoError`.
- Obligation `[2/3]` (`typeOK /\ step => typeOK'`): `NoError`.
- Obligation `[3/3]` (`typeOK => allInvariants`, checking all 13 named invariants `0..12`): `NoError` (all 13 state invariants hold).
- Total result: `[ok] No violation found (653,504ms)`.
- Claim scope: verified inductively for all trace depths within the finite model bounds tabulated above (not beyond those bounds).

Bounded model checking (`--max-steps=2`, covering `init` through 2 transitions):

```bash
quint verify specs/probe_algebra.qnt --backend=apalache --max-steps=2 \
  --invariants filterSpecWellFormed layoutPartitionWellFormed standardMeaningsPreserved missingTailIsUnavailableNotZeroHits
```

- Result: `[ok] No violation found (57,682ms)` (`The outcome is: NoError`; all 4 invariants held at States 0, 1, and 2 across all transitions).

### 4. Rejected Designs (Reproducible Counterexamples)

All 9 rejected-design modules (10 invariants total: 5 from `#28` and 5 from `#29`) were checked with Apalache `0.56.1` using:

```bash
quint verify specs/probe_algebra.qnt --main=<module> --backend=apalache --max-steps=2 --invariant=<invariant>
```

Every check exited with code `1` (`error: found a counterexample`) and produced the expected failing trace:

| Rejected Module | Invariant | Violation State (Time) | Counterexample Summary |
|---|---|---|---|
| `probe_algebra_rejected_prefix_entry` | `rejectedPrefixStandardNonInterference` | State 0 (`7,707ms`) | `rejStdHits = {0..3 -> false}`, `rejEntryHits = {0..5 -> false}`. Placing entry probes at `[0..1]` shifts standard probe IDs to `[2..3]`, breaking standard `Probe ID` meaning preservation. |
| `probe_algebra_rejected_entry_folded_into_std` | `rejectedFoldedStandardNonInterference` | State 1 (`5,953ms`) | `rejStdHits = {0..3 -> false}`, `rejTailHits[2] = true`. Folding tail entry probe `2` into standard `methodCounter` marks method `0` covered when stock analysis reports `0` covered (`1` missed). |
| `probe_algebra_rejected_missing_tail_as_false` | `rejectedMissingTailDistinction` | State 1 (`4,787ms`) | `rejTailPresent = false`, `rejTailHits[3] = true`. Returning `EntryNotHit` instead of `EntryUnavailable` conflates a missing tail with observed zero hits (`ADR-0010`, `ADR-0014`). |
| `probe_algebra_rejected_count_only_compat` | `rejectedCountOnlyRejectsMismatchedMeanings` | State 1 (`5,907ms`) | `rejPeerKind = PeerSwappedTailSameCount`. Count-only compatibility falsely accepts swapped tail `Probe ID` meanings with equal total probe count. |
| `probe_algebra_rejected_count_only_compat` | `rejectedCountOnlyAllowsCompatiblePrefix` | State 1 (`6,192ms`) | `rejPeerKind = PeerAlternateTail`. Count-only compatibility falsely rejects a layout with matching standard prefix meanings when total probe counts differ. |
| `probe_algebra_rejected_chaining_order` | `rejectedChainingOrderIndependence` | State 1 (`7,931ms`) | `rejStdHits = {0 -> true, 1..3 -> false}` (`p0 = true`, `p1 = p2 = false`). Under `chainUpstreamStringSwitchExhaustive` (`ASTORE i0 -> switch i1`), `HashMap` order `[0, 1]` reports method `0` and line `10` unhit while order `[1, 0]` reports both hit. |
| `probe_algebra_rejected_chaining_static_or` | `rejectedChainingStaticOrMatchesAllOrders` | State 1 (`62,781ms`) | `rejOrderRev = true` (order `[1, 0]`), `rejStdHits = {0 -> true, 1..3 -> false}`. Simultaneous static boolean-OR cache reports method `0` and line `10` unhit while operational analysis under order `[1, 0]` reports both hit. |
| `probe_algebra_rejected_replace_before_merge` | `rejectedReplaceBeforeMergeMatchesStock` | State 1 (`11,264ms`) | `rejStdHits = {0 -> false, 1 -> true, 2 -> false, 3 -> false}` (`p1 = true`). Applying `replaceBranches` before `merge` misses merged coverage on `i3` feeding `i0` (line `10`), disagreeing with stock `MethodCoverageCalculator`. |
| `probe_algebra_rejected_postfilter_smap` | `rejectedPostFilterSmapMatchesPreFilter` | State 1 (`8,006ms`) | `rejStdHits = {0 -> false, 1 -> false, 2 -> true, 3 -> false}` (`p2 = true`, inlined line `30`). Computing Kotlin SMAP fragments after `KotlinInlineFilter` drops the hit on `example/KotlinInlineCallee` line `200` because line `30` is ignored. |
| `probe_algebra_rejected_policy_confusion` | `rejectedPolicyIgnoredCacheEquivalence` | State 1 (`61,117ms`) | `rejStdHits = {0 -> false, 1 -> true, 2 -> true, 3 -> true}` (`p3 = true`, generated method `m1` executed). Reusing a `PolicyStandard` cache entry for a `PolicyTiaSafe` query falsely reports `m1` unhit while `PolicyTiaSafe` operational analysis reports `m1` hit (`ADR-0012`). |

## Maintenance Rule

Update [`specs/probe_algebra.qnt`](probe_algebra.qnt) and re-run the commands above before changing filter-composition handling, static probe-mapping cache fallback rules, Kotlin SMAP fragment extraction, `STANDARD` vs `TIA_SAFE` policy separation, tail probe layout rules, or method-entry observation handling in Java (`#6`, `#10`, `#30`–`#34`, `#47`).
