# JaCoCo TIA Fork: Architecture, Verification Strategy & Roadmap

**Repository:** `eoliphan/jacoco` (fork of `jacoco/jacoco`, based on `master` / `0.8.17-SNAPSHOT`, synced with upstream `540d3fc3`, ASM `9.11.1`)  
**Toolchains:** JDK 21 and JDK 25 (dual-mode CI: upstream default and `-Ptia-fork`), Maven `3.10.2` (`./mvnw`), Quint `0.32.0`  
**Status:** Phases 0, 1, 2, 3, and external validation (including Moderne Prethink + LST) implemented on `tia/main`; Phase 4 (Candidate 1, issue `#12`) remains deferred and `gated`. See [CHANGELOG-TIA.md](../CHANGELOG-TIA.md) and [tia-user-guide.md](tia-user-guide.md).

The [glossary](../GLOSSARY.md) distinguishes attribution soundness from
[downstream test selection](adr/0005-test-selection-boundary.md). Under the
[conservative attribution decision](adr/0006-conservative-attribution.md),
the spillover proposal below must account for work that outlives its originating
test. JVM reuse can expose this problem even when tests run sequentially.

---

## 1. Strategic Architecture: Fork Layout & Java Version Policy

### 1.1 Recommendation: Hybrid "Thin-Diff Core + Java 21 Companion Modules"

We explicitly **do not** recommend a wholesale rewrite of `org.jacoco.core` into Java 21 idioms, nor staying constrained by JaCoCo's upstream Java 1.5 API baseline (`animal-sniffer:java15`).

**Why hybrid wins over a full-rewrite fork:**
- Upstream `jacoco/jacoco` delivers continuous high-value maintenance every 6 months: ASM upgrades, new JVM classfile versions (JDK 25–29+), and updates across its **37 compiler bytecode filters** (17 common, 1 non-Kotlin, 19 Kotlin).
- Broad refactoring of untouched files in `org.jacoco.core` creates permanent merge-conflict tax on every `upstream/master` rebase with little TIA benefit.
- Conversely, Java 1.5 API limits block direct use of `Arrays.mismatch`, `VarHandle`, `MethodHandles.privateLookupIn`/`defineHiddenClass`, `record`s, `java.nio.file`, JUnit 5, `jqwik`, and `jcstress`.

**Concrete Fork Policy:**
1. Use an explicit Java 21 LTS fork profile for the companion modules and touched core and agent code. Disable the Java 1.5 API check only for fork builds. Keep Java 21 implementations in companion modules or fork-only source roots. Activate their dependencies with the profile. Verify both the fork and the upstream defaults in CI. Shared sources must compile in both modes.
2. **Keep `org.jacoco.core` and `org.jacoco.agent.rt` diffs surgical and strictly opt-in:**
   - Do **not** touch existing bytecode filters (`org.jacoco.core.internal.analysis.filter.*`) or unrelated core classes.
   - Do **not** delete Java 8–10 probe strategies (`ClassFieldProbeArrayStrategy`, `InterfaceFieldProbeArrayStrategy`): even on a JDK 21/25 JVM, third-party JARs on the classpath are frequently compiled to `V1_8` bytecode, where `CONSTANT_Dynamic` (`CondyProbeArrayStrategy`) is illegal (`version < V11`).
   - Preserve 100% default behavior when TIA flags are off so upstream unit & validation tests stay green.
   - Preserve `IAgent` method parity (`org.jacoco.examples.test/.../MBeanClientTest.java:31-35`) by exposing any zero-serialization TIA SPI on a **new unshaded public class** in `org.jacoco.agent.rt` (outside `IAgent`).
3. **Put all new TIA code, modern test harnesses, and formal specs in dedicated, zero-conflict directories:**
   - `org.jacoco.tia/` *(Java 21)* — `ProbeMappingCache` (Candidate 3), `TIA_SAFE` filter policy & Kotlin SMAP index, persistent cache codec, JUnit 5 / Teamscale-style lifecycle hooks, Moderne Prethink boundary adapters.
   - `org.jacoco.tia.test/` *(Java 21 + JUnit 5)* — `jqwik` property-based differential oracles & ASM bytecode fuzzers, OpenJDK `jcstress` JMM concurrency suite, `pitest` mutation targets, Quint ITF trace-replay conformance tests, and end-to-end TIA soundness mutation harness.
   - `specs/` *(Quint `0.32.0`)* — Executable formal models (`tia_runtime.qnt`, `probe_algebra.qnt`) verified via `quint run`, `quint test`, and `quint verify --backend=apalache|tlc`.

### 1.2 End-to-End TIA Soundness Layers (JaCoCo + External Hooks + Moderne Prethink)

Each layer covers a distinct TIA soundness gap without overlapping complexity:

| Layer | Responsibility | Soundness Gap Closed |
|---|---|---|
| **Moderne Prethink (Static LST)** | Static dependency graph over source AST/LST | Compile-time inlined constants (`static final`), annotations, type hierarchy / interface / signature changes, direct `<clinit>` class references, and optionally boilerplate (`record`/Lombok/`@Generated`). |
| **Candidate 4 (Method-Entry Probes)** | Opt-in selective tail-appended probes in bytecode prologue | Runtime polymorphic dispatch into methods that abort via implicit exceptions (`NPE`, `AIOOBE`, `ArithmeticException`, `CHECKCAST`, first-line callee throw, `-g:none`) before reaching JaCoCo's first standard probe. |
| **Candidate 3 (`ProbeMappingCache`)** | Static analysis-time `probeId -> method/line/SMAP` index | Eliminates repeated ASM re-parsing across thousands of tests while preserving all 37 filters, Kotlin SMAP cross-class inline attribution (`CallerKt -> CalleeKt`), and optional `TIA_SAFE` retention of `record`/enum/`@Generated` hits. |
| **Candidate 2 Stage 1 (Fast Collect/Reset + TIA SPI)** | Single-pass `collectHitsAndReset` + unshaded zero-serialization in-JVM SPI | Eliminates `O(N_loaded)` cold `Arrays.fill`, `ArrayList` allocation, global lock held across I/O, and `.exec` encode/decode churn on every test boundary. |
| **Candidate 1 (In-JVM Parallel Isolation)** *(situational)* | Opt-in `java.lang.$JaCoCo` paged per-context probe table + spillover + `<clinit>` baseline | Enables safe in-JVM parallel test execution when forked JVMs (`forkCount=N`) are bottlenecked by shared Spring/DB context startup; captures unattributed worker-thread hits (`ForkJoinPool`, `ExecutorService`) in a conservative spillover bucket. |

---

## 2. Deep-Dive Findings & Design Decisions Across Candidates 1–4

### 2.1 Candidate 3 — Cached `probeId -> method/line` Mapping *(Step 1 — Highest ROI / Lowest Risk)*

**Why stock `Analyzer` is slow for per-test TIA:**
- Every `Analyzer.analyzeClass(byte[], String)` (`org.jacoco.core/src/org/jacoco/core/analysis/Analyzer.java:106-118`) re-runs `CRC64`, ASM `ClassReader`, `MethodSanitizer` (full Tree API `MethodNode`), `LabelFlowAnalyzer`, `InstructionsBuilder` (per-instruction `Instruction` + `BitSet`), Kotlin SMAP parsing, and **18 (Java) or 36 (Kotlin) bytecode filters** — even though only `boolean[] probes` changes between tests.

**Mathematical foundation:**
- All **37 filters** in `Filters.all()` (`org.jacoco.core/src/org/jacoco/core/internal/analysis/filter/Filters.java:46-110`) are **100% static** (`IFilter.filter(MethodNode, IFilterContext, IFilterOutput)` never inspects `probes`).
- `InstructionsBuilder`'s pre-filter CFG is a forest of directed trees (single `predecessor` per `Instruction`), and all three filter ops (`ignore`, `merge` in `FinallyFilter`, `replaceBranches` in 5 filters) preserve monotonic boolean disjunction (`OR`).
- Therefore every post-filter instruction, branch, line, and method hit bit is a **pure static boolean OR over probe IDs** (plus pre-filter Kotlin SMAP cross-class inline fragments computed at `ClassAnalyzer.java:136`).

**Design (`org.jacoco.tia`):**
- **Analysis-time cache** (not inside `jacocoagent.jar`, where `org.jacoco.agent.rt/pom.xml:55-71` uses `<minimizeJar>true</minimizeJar>` to strip all 37 filters).
- **Cache key:** `(formatVersion, jacocoVersion, commitId, asmVersion, filterPolicy, entryProbesPolicy, classId, className, probeCount, layoutFingerprint)`. Carry the [versioned fingerprint](adr/0014-probe-layout-fingerprint.md) with TIA evidence as well.
- **Schema (designed up front for Candidate 4 compatibility):**
  - **Method-level (Option A, ~0.8–1.5 KB/class):** `int standardProbeCount`, contiguous `int[] methodProbeOffsets` (length `M + 1`) for standard probes `0..N_std-1`, **`int[] tailProbeToMethod`** (length `M_entry`) for Candidate 4 tail entry probes, method descriptors, filtered bitmask, and Kotlin SMAP `(probeId -> targetClass, line)` entries.
  - **Line-level (Option B, ~2.5–6 KB/class):** Compressed Sparse Row (CSR) `probeId -> int[] lines` (exact for binary line/method hit TIA across all 37 filters).
- **Key edge cases to guard:**
  - `CRC64.classId()` (`CRC64.java:89-99`) aliases `V9` bytecode header byte `53` to `V1_8` (`52`); always validate `className` and `probes.length` (stock `Analyzer` does neither; `ClassAnalyzer.visitTotalProbeCount` is a no-op).
  - Invalidate stale entries. Rebuild only from matching original classes with [compatible probe meanings](adr/0010-probe-layout-compatibility.md). For unsupported filter compositions, use stock analysis where the standard layout permits it. Report unavailable TIA evidence explicitly if it cannot be reconstructed.
  - Follow [the TIA filter policy](adr/0012-generated-code-evidence.md). Include the policy in the cache key so a standard result cannot silently replace dependency evidence.
  - `MethodCoverageCalculator.applyReplacements()` (`MethodCoverageCalculator.java:112-117`) mutates `instructions` in-place while iterating a `HashMap`; verified non-chaining for today's 5 filters, guarded via Formal Spec 2 + jqwik differential oracle.

### 2.2 Candidate 2 — Faster Per-Test Reset & Dump *(Step 2 — Low Risk / High ROI)*

**Current bottlenecks (`RuntimeData.java:82-123`, `ExecutionDataStore.java:148-173`, `ExecutionData.java:99-115`):**
1. `RuntimeData.collect(..., reset=true)` holds `synchronized (store)` across disk/socket/stream I/O, blocking `$jacocoInit()` on other threads.
2. Allocates a fresh `ArrayList<ExecutionData>` snapshot of all `N_loaded` classes (`ExecutionDataStore.java:160, 170`).
3. Scans every byte of every unhit `boolean[]` via `ExecutionData.hasHits()`.
4. Walks all `N_loaded` classes a **second time** and unconditionally runs `Arrays.fill(probes, false)` — dirtying cache lines for ~99% cold classes.
5. `Agent.getExecutionData(true)` (`Agent.java:207-217`) writes `.exec` into a default 32-byte `synchronized ByteArrayOutputStream`, only for in-JVM TIA listeners to deserialize it immediately.
6. **Bug found:** `RuntimeData.sessionId` (`RuntimeData.java:35, 56-68`) is neither `volatile` nor synchronized, violating class Javadoc thread-safety claims.
7. **Live-reference trap:** Passing an `ExecutionDataStore` directly to `RuntimeData.collect(consumer, ..., true)` silently wipes the collected data because `ExecutionDataStore.put()` stores the live `boolean[]` reference (`ExecutionDataStore.java:52`) before `reset()` zeros it in-place.

**Why `$jacocoInit()` dirty marking is rejected:**
- Broken on Java 11+ `CondyProbeArrayStrategy` (permanent constant-pool cache) and Java 8–10 `InterfaceFieldProbeArrayStrategy` (`final` static field).
- Unsound whenever a long-running method holds its cached `boolean[]` in a local variable (`ProbeInserter.java:105-109`) across a `reset()` boundary (causes silent TIA false negatives + delayed cross-test contamination).

**Staged Design:**
- **Stage 1 (zero bytecode changes, 5–20× target):**
  - Keep existing `RuntimeData.collect()` untouched (preserves `RuntimeDataTest.testGetProbes` & `RuntimeTestBase.testDataAccessor` unhit-class + `assertSame` contracts).
  - Add fused single-pass `collectHitsAndReset(IHitConsumer)` with a scan chosen by correctness tests and benchmarks. Use supported Java APIs, avoid `Unsafe` and JVM internals, skip zero-fill on unhit classes and release the store lock before callbacks or I/O.
  - Follow the [snapshot delivery contract](adr/0013-snapshot-delivery.md) even if a consumer fails after reset.
  - Fix `RuntimeData.sessionId` visibility (`volatile` / `VarHandle`).
  - Expose an **unshaded, JMX-safe, zero-serialization in-JVM TIA SPI** in `org.jacoco.agent.rt` (outside `IAgent`) feeding `(long classId, String name, boolean[] hitSnapshot)` directly into `ProbeMappingCache`.
- **Stage 2 (true `O(N_dirty)`):** Do **not** build standalone per-probe dirty-flag bytecode (high bytecode overhead, JMM `StoreLoad` races on `aarch64`, and tail-index collision with Candidate 4). If `O(N_dirty)` is needed beyond Stage 1, it comes **for free** from Candidate 1's sparse per-context store.

### 2.3 Candidate 4 — Method-Entry Probes *(Step 3 — Medium Risk / High Soundness ROI)*

**Root cause of implicit-exception false negatives:**
- `LabelFlowAnalyzer` starts with `successor=false, first=true` (`LabelFlowAnalyzer.java:49, 55`), so `LabelInfo.needsProbe(L0)` is always `false`.
- Uncaught `NPE`, `AIOOBE`, `ArithmeticException`, `CHECKCAST`, first-line callee exceptions, same-line throws, and `-g:none` methods unwind before reaching any probe → 0 probes hit (`ExecutionData.hasHits() == false`, class omitted from `.exec`). Verified in `ExceptionsTarget.java:59-63`.

**Design (opt-in `entryprobes=true`):**
- **Placement:** Immediately after `arrayStrategy.storeInstance(...)` in `ProbeInserter.visitCode()` (before `L0`), via a dedicated `MethodProbesVisitor.visitEntryProbe(int)`.
  - Safe in `<init>` before `super()`/`this()` (never touches `uninitializedThis`).
  - Adds zero jumps and zero new `StackMapTable` frames; fits within existing `maxStack + 3` / `maxLocals + 2`; backward loops to `L0` and `try-catch` ranges stay untouched.
- **Tail-appended probe layout (`[0..N_std-1 | N_std..N_std+M_entry-1]`):**
  - Preserves 100% probe-ID alignment for `0..N_std-1` so unmodified stock `Analyzer` produces identical reports from the same `.exec` file (`ClassAnalyzer.visitTotalProbeCount` is a no-op).
  - Requires knowing `N_std` before emitting method 0 (adds a lightweight `ProbeCounter` pre-pass on regular classes at transform time; benchmark via JMH).
- Apply an explicit eligibility predicate. Skip an executable method only when it is proven safe to omit the entry probe. Initially omit methods without code and proven-safe straight-line constant or empty returns. Include getters, setters and uncertain cases. Require evidence and benchmarks to expand exclusions. Check [probe meaning](adr/0010-probe-layout-compatibility.md) independently of array length.
- **Decoupled from `InstructionsBuilder`:** Avoids `InstructionsBuilder.addProbe()` NPE on `currentInsn == null`, preserves exact C0/C1 coverage semantics, keeps all 37 filters intact, and leaves `ExceptionsTarget` / `KotlinExceptionsTarget` green.
- **Two confirmed traps that must be guarded:**
  1. `MethodAnalyzer.accept()` (`MethodAnalyzer.java:44-55`) calls `visitCode()` unconditionally even for `abstract`/`native` methods (`instructions.size() == 0`), unlike `MethodNode.accept()`. Must guard on non-empty code or probe IDs desync!
  2. `ProbeArrayStrategyFactory.getProbeCounter()` (`ProbeArrayStrategyFactory.java:50-64, 80-84`) for Java 8/11 interfaces must receive the exact same entry-probe configuration.

### 2.4 Candidate 1 — In-JVM Parallel Test Isolation *(Step 4 — High Complexity / Situational ROI)*

**Evaluate forked JVMs first.** Measure steps 1–3 with forked JVMs (`forkCount=N`) before investing in parallel isolation within a JVM. Forks separate runtime stores, but shared setup and late work can still span tests in a reused JVM. [Reconcile expected executions with observed evidence](adr/0009-tia-evidence-boundary.md) even when each JVM runs tests sequentially.

**Recommended in-JVM design (Option A2) if pursued:**
- Keep 1-time per-class resolution (`Condy` on `>= V11`, static `int` field on `<= V10`) to assign a dense `int classSlot` (keyed by `classId` in a thread-safe registry).
- Extend bootstrap-injected `java.lang.$JaCoCo` (pure `java.base` types only) with a lock-free `getProbes(int slot)` reading `ThreadLocal<boolean[][][]>` (256-slot paged table per `CoverageContext`; optional `ScopedValue` fast path for lexically nested JUnit 5 `InvocationInterceptor`), leaving method-body `BASTORE` probes unchanged.
- **Mandatory soundness mechanisms:**
  - **Spillover.** Preserve hits recorded without an active `CoverageContext` as unresolved evidence. Include earlier invocations that could have scheduled late work when determining the [uncertainty scope](adr/0008-evidence-completeness.md). Use the whole run if no narrower bound is justified.
  - **`<clinit>` baseline:** Leverage `ProbeInserter`'s existing `boolean clinit` flag (`ProbeInserter.java:71, 107`) to record per-class `<clinit>` dynamic probes (complementing Moderne Prethink's static LST coverage for reflective/`ServiceLoader` calls inside static initializers).
  - **`inclbootstrapclasses=true` recursion guard** around `ThreadLocal` access.

---

## 3. JaCoCo Self-Coverage & Multi-Layer Verification Strategy

### 3.1 Ironic Gaps in JaCoCo's Own Test Suite (Audited)

1. **No `jacoco:check` gate in JaCoCo's build:** `org.jacoco.tests/pom.xml:61-83` dogfoods the snapshot `jacoco-maven-plugin:prepare-agent` and `org.jacoco.doc/pom.xml:122-146` generates `org.jacoco.doc/target/site/jacoco-aggregate/jacoco.xml`, but **zero coverage thresholds are enforced locally**.
2. **Validation tests contribute 0% to self-coverage:** `org.jacoco.core.test.validation/pom.xml:34` sets `<jacoco.skip>true</jacoco.skip>`. Every new branch in `org.jacoco.core` needs direct unit tests in `org.jacoco.core.test`.
3. **Specific blind spots in touched packages:**
   - **Zero** multi-threaded `RuntimeData` / probe-write / concurrent `collect+reset` tests.
   - **Zero** multi-cycle `reset -> re-execute` or mid-method `reset()` tests in `RuntimeDataTest` / `RuntimeTestBase`.
   - **Zero** `AnalyzerTest` / `ClassAnalyzerTest` assertions on populated `boolean[]` coverage counters, repeated multi-session analysis, or probe-length mismatch handling.
   - **Zero** unit tests for `PreMain`, `RT`, `Offline`, `NoneOutput`, `JMX MBeanServer.invoke`, `TcpConnection(true, true)`, or `Condy` + `InjectedClassRuntime` execution.

### 3.2 Five-Layer Verification Stack

| Layer | Tooling | What It Proves / Guards |
|---|---|---|
| **1. Formal Modeling** | **Quint `0.32.0`** (`quint run` Rust sim, `quint test`, `quint verify --backend=apalache\|tlc`, `--out-itf`) | Bounded model checking of concurrency, weak-memory write buffers, spillover windows, orphaned threads, and filter-composition algebra *before* coding. Export counterexample/witness traces as ITF JSON for Java trace-replay tests. |
| **2. Baseline Unit + Self-Coverage** | JUnit 4 and the aggregate JaCoCo XML report | Enforce the package floors below locally and in CI on JDK 21 and 25. |
| **3. Property-Based Testing (PBT)** | **jqwik** (JUnit 5 in `org.jacoco.tia.test`) | Differential oracle (`ProbeMappingCache` vs stock `Analyzer` across all discovered validation targets & random probe vectors), monotonicity, serialization round-trips, random ASM CFG bytecode fuzzing (probe-ID parity + `CheckClassAdapter` + `-Xverify:all` + `COMPUTE_FRAMES`), and `hasHits()` boundary matrices. |
| **4. JMM Concurrency Stress** | **OpenJDK `jcstress`** (run on Apple Silicon `aarch64`) | Exposes weak-memory `StoreLoad` reorderings, C2 hoisting, `sessionId` visibility, concurrent `BASTORE` vs `collectHitsAndReset`, and Candidate 1 slot-table/context publication races. |
| **5. Mutation Testing (Unit + E2E TIA)** | PIT and Java/Kotlin mutation fixtures | Require a 90% mutation score for new TIA logic. Verify attribution independently of Prethink. Run selection checks separately with the external selector and report unavailable integrations as skipped. |

Discover validation fixtures dynamically. Report the exercised corpus and
fail on unexpected omissions. Use independent references for standard
coverage, pre-filter Kotlin SMAP evidence and per-invocation attribution.

Verify both JDK baselines before enforcing the following floors. Fail if the
aggregate report or expected package data is missing. A package with no
branches has no branch ratio. Raise both agent line floors in the same PR
as the baseline tests for #2. Any shortfall requires explicit review.

| Package under `org.jacoco` | Initial line floor | Line floor after [#2](https://github.com/eoliphan/jacoco/issues/2) | Branch floor |
|---|---:|---:|---:|
| Each of `core.data`, `core.runtime`, `core.internal.flow`, `core.internal.instr`, `core.analysis`, `core.internal.analysis` | 95% | 95% | 90% |
| `agent.rt.internal` | 70% | 85% | 80% |
| `agent.rt` | Record baseline | 85% | N/A while branchless |

Measured upstream baselines on Temurin JDK 21 (`21.0.11`) and Temurin JDK 25 (`25.0.4`) meet all initial floors with zero shortfalls:

| Package under `org.jacoco` | JDK 21 Line | JDK 25 Line | JDK 21 / JDK 25 Branch |
|---|---:|---:|---:|
| `core.data` | 99.04% (207/209) | 99.04% (207/209) | 100.00% (60/60) |
| `core.runtime` | 98.02% (396/404) | 98.02% (396/404) | 97.92% (94/96) |
| `core.internal.flow` | 100.00% (280/280) | 100.00% (280/280) | 100.00% (107/107) |
| `core.internal.instr` | 100.00% (393/393) | 100.00% (393/393) | 100.00% (129/129) |
| `core.analysis` | 96.22% (229/238) | 95.38% (227/238) | 93.10% (54/58) |
| `core.internal.analysis` | 98.44% (631/641) | 98.44% (631/641) | 95.73% (224/234) |
| `agent.rt.internal` | 71.60% (179/250) | 71.60% (179/250) | 87.32% (62/71) |
| `agent.rt` | 0.00% (0/1) | 0.00% (0/1) | N/A (branchless) |

Require exact correctness within each declared test scope. A skipped
integration provides no evidence of selection soundness. Record reproducible
benchmarks for repeated analysis (50–200× target), collection (5–20× target)
and class loading. Set blocking performance thresholds only after representative
baselines exist.

Use JMH warmups and multiple forks. Compare with stock JaCoCo at
representative hit densities and report confidence intervals, allocations,
workload, toolchain and run settings. Publish the PIT mutation counts for
new TIA production logic and justify exclusions.

For each Java or Kotlin mutant, run the full fixture suite independently of
selection. Every test that kills the mutant must appear in the selected set.
Report misses by test and mutant. Distinguish survivors, invalid mutants and
demonstrated equivalents. Pin the external selector version and configuration.

### 3.3 Formal Specifications Plan (`specs/`)

#### Spec 1: `specs/tia_runtime.qnt` *(Runtime Collect, Reset, Isolation & Spillover)*
Require reproducible bounded model checking in addition to typechecking,
tests and 10,000 simulation samples. Record the backend, tool versions,
bounds, commands and results. Exercise at least two concurrent invocations,
a pooled worker, retries, delayed writes, failed delivery and a missing JVM.
Export representative ITF traces for Java replay, including counterexamples
for rejected designs.

- **Models:** Concurrent test lifecycles (`startTest`, `endTest`), test threads + pooled workers + orphaned async tasks, per-context paged probe tables, global spillover bucket, one-time `<clinit>`, local-variable-cached `boolean[]` references held across `reset()`, and an explicit **weak-memory write buffer** (`BASTORE` buffered before flushing to shared memory).
- **Invariants verified via `quint run` & `quint verify`:**
  1. **Attribution soundness.** For every observed hit relevant to invocation `t`, either attribute the hit directly to `t`, include it in shared evidence applicable to `t`, or retain it as unresolved evidence whose uncertainty scope includes `t`. Check collection completeness separately.
     Require lossless [quiescent collection](adr/0011-quiescent-collection.md) and model racing writes as a separate source of uncertainty.
  2. **Deadlock Freedom:** No cyclic lock wait between classload (`getExecutionData`), `collect`, `reset`, and context switch.
  3. **Single-Threaded Isolation:** Disjoint single-threaded tests without background workers exhibit zero cross-test contamination.
  4. **Quiescent Reclamation:** After all threads quiesce and final `collect(reset=true)` completes, zero stale probe bits remain in any live array.
- **Concrete edge cases targeted:** Long-running method holding cached `boolean[]` across `reset()`; orphaned async task writing into spillover *after* its parent test already collected; `StoreLoad` reordering between probe write and reset sweep.

#### Spec 2: `specs/probe_algebra.qnt` *(Tail Probe Layout & Filter Composition)*
- **Models:** Probe array `[0..N_std-1 | N_std..N_std+M_entry-1]`, tree-forest CFG backward propagation, `ignore`, `merge` (equivalence classes), `replaceBranches`, and pre-filter SMAP fragments.
- **Invariants verified:**
  1. **Coverage equivalence.** Compare standard analysis of the original probe vector with analysis of the extended vector for arbitrary method-entry hits. Require identical coverage for each measured element under the same policy.
  2. **TIA equivalence.** For [compatible probe layouts](adr/0010-probe-layout-compatibility.md), compare cached mappings with uncached analysis for each invocation at the same scope and granularity. Check standard probe mappings against `InstructionsBuilder` and `MethodCoverageCalculator`, including the conditions under which branch replacements can chain. Check method-entry observations separately against their target methods.

---

## 4. Phased Implementation Roadmap

### Implementation Status Summary

| Phase | Scope | Status | Primary Evidence |
|---|---|---|---|
| **Phase 0** | Fork profile (`-Ptia-fork`), self-coverage verifier, baseline tests, `org.jacoco.tia` / `org.jacoco.tia.test`, `specs/tia_runtime.qnt` | Complete | PRs `#14`, `#56`–`#70` |
| **Phase 1 (Candidate 3)** | `specs/probe_algebra.qnt`, `ProbeMappingCache`, `TIA_SAFE`, Kotlin SMAP fragments, `ProbeMappingDiskStore`, PIT `>= 90%` | Complete | [probe-mapping-cache-verification.md](probe-mapping-cache-verification.md), [probe-mapping-cache.md](benchmarks/probe-mapping-cache.md) |
| **Phase 2 (Candidate 2 Stage 1)** | Fused `collectHitsAndReset`, unshaded `TiaRT` / `ITiaAgent` SPI, `JUnit5TiaAdapter`, `EvidenceReconciler`, `jcstress`, ITF replay | Complete | [runtime-collection-verification.md](runtime-collection-verification.md), [tia-spi-collection.md](benchmarks/tia-spi-collection.md), [forked-jvm-throughput.md](benchmarks/forked-jvm-throughput.md) |
| **Phase 3 (Candidate 4)** | Opt-in `entryprobes=true`, CFG fuzzer, validation corpus, `ExternalProcessSelectorAdapter` (`PROTOCOL=1`), forked disk-cache & external validation | Complete | [entry-probes-checkpoint.md](benchmarks/entry-probes-checkpoint.md), [forked-jvm-disk-cache.md](benchmarks/forked-jvm-disk-cache.md), [external-validation.md](benchmarks/external-validation.md) |
| **Phase 4 (Candidate 1)** | Opt-in in-JVM parallel test probe isolation (`#12`) | Deferred (`gated`) | Gate open on [#12](https://github.com/eoliphan/jacoco/issues/12); requires explicit maintainer approval |

### Phase 0: Fork Baseline, Safety Net & Formal Spec 1
1. Branch from `tia/main` and submit changes by pull request. Keep `master` tracking `upstream/master`.
2. Capture baseline JaCoCo self-coverage report and verify local build/test loop:
   ```bash
   ./mvnw package -pl jacoco-maven-plugin,org.jacoco.core.test,org.jacoco.agent.rt.test,org.jacoco.examples.test,org.jacoco.doc -am -Dmaven.javadoc.skip=true
   ```
3. Land the **7 missing baseline unit/regression tests** in `org.jacoco.core.test` & `org.jacoco.agent.rt.test`:
   - `Analyzer` populated-probe & multi-session test
   - Multi-cycle `reset -> re-execute` + active-method-across-`reset()` test across all `IRuntime`s (including `Condy` + `InjectedClassRuntime`)
   - Multi-threaded `RuntimeDataConcurrencyTest`
   - `ExecutionData.hasHits()` length/bit boundary matrix
   - `Agent` / JMX `MBeanServer.invoke` / `RT` / `NoneOutput` / `TcpConnection(true, true)` tests
   - `Instrumenter` / `ProbeCounter` / `Analyzer` probe-ID parity test (abstract, native, `<init>`, `<clinit>`, Java 8/11 interfaces)
   - Baseline JMH runtime probe & repeated-`Analyzer` benchmarks in `org.jacoco.benchmarks`
4. Scaffold `org.jacoco.tia` (Java 21), `org.jacoco.tia.test` (JUnit 5 + `jqwik` + `jcstress` + `-Ppitest` profile), and `specs/`.
5. Author and model-check **`specs/tia_runtime.qnt`** with Quint (`quint test`, `quint run`, `quint verify`) before writing any concurrent runtime code.

### Phase 1: Candidate 3 — `ProbeMappingCache` + Formal Spec 2
1. Author and verify **`specs/probe_algebra.qnt`** (including tail-probe slots & filter composition).
2. Implement analysis-time `ProbeMappingCache` (Option A method ranges + `tailProbeToMethod`, Option B CSR line map, `TIA_SAFE` policy, Kotlin SMAP index, disk persistence) in `org.jacoco.tia`.
3. Gate with: `jqwik` differential oracle across all discovered validation targets (100% parity), `pitest` mutation score, and JMH benchmark (target 50–200× analysis speedup).

### Phase 2: Candidate 2 Stage 1 — Fast Collect/Reset & Unshaded In-JVM TIA SPI
1. Implement fused single-pass `collectHitsAndReset` with callbacks outside the store lock and `volatile sessionId` in `RuntimeData` / `ExecutionDataStore` / `ExecutionData` (verified against `specs/tia_runtime.qnt`).
2. Add unshaded zero-serialization in-JVM TIA SPI in `org.jacoco.agent.rt` (leaving `IAgent` untouched so `MBeanClientTest` stays green).
3. Gate with: `jcstress` on `aarch64`, Quint ITF trace replay, `pitest`, `MBeanClientTest`, and JMH dump/reset benchmark (target 5–20× speedup, zero `.exec` churn).
4. Benchmark the mapping cache and fused collection end to end across fork counts. Record shared initialization costs and repeat the measurement after Phase 3.

### Phase 3: Candidate 4 — Opt-In Selective Tail-Appended Method-Entry Probes
1. Add opt-in `entryprobes=true` option (`AgentOptions`), `MethodProbesVisitor.visitEntryProbe(int)`, selective non-throwing method filter, `MethodAnalyzer.accept()` abstract/native guard, `ProbeCounter` pre-pass parity, and tail-probe emission in `ProbeInserter`.
2. Wire tail-probe resolution into `ProbeMappingCache` (`tailProbeToMethod`).
3. Gate with: `jqwik` ASM bytecode CFG fuzzer + `CheckClassAdapter` + `-Xverify:all` + `FramesTest` (`-Dbytecode.version=25`), all discovered validation suites green, JMH classload instrumentation timing check, and E2E TIA mutation harness (implicit-exception mutants caught with 0% false negatives).

### Phase 4: Candidate 1 — Opt-In In-JVM Parallel Isolation *(Conditional)*
1. Require [#4](https://github.com/eoliphan/jacoco/issues/4), [#9](https://github.com/eoliphan/jacoco/issues/9) and [#11](https://github.com/eoliphan/jacoco/issues/11) to close. Keep [#12](https://github.com/eoliphan/jacoco/issues/12) gated until a maintainer explicitly approves implementation based on documented shared initialization bottlenecks in the forked-JVM measurements after Phases 2 and 3.
2. Implement Option A2 (`java.lang.$JaCoCo` paged per-context table, spillover bucket, `<clinit>` baseline, bootstrap recursion guard, optional `ScopedValue` interceptor) matching `specs/tia_runtime.qnt`.
3. Gate with: `specs/tia_runtime.qnt` ITF trace replay, `jcstress` on `aarch64`, virtual-thread / `ForkJoinPool` / orphaned-thread stress tests, and E2E parallel TIA soundness mutation harness.

---

## 5. Build & Verification Commands Reference

```bash
# 1. Fast inner-loop unit tests (skipping self-coverage agent)
./mvnw test -pl org.jacoco.core.test -am -Djacoco.skip=true \
  -Dtest=RuntimeDataTest,ExecutionDataTest,ExecutionDataStoreTest,AnalyzerTest,ClassAnalyzerTest,MethodAnalyzerTest,ProbeInserterTest

# 2. Strict JVM bytecode verifier + Java 25 validation modules
./mvnw test -pl org.jacoco.core.test,org.jacoco.core.test.validation.java5,org.jacoco.core.test.validation.java8,org.jacoco.core.test.validation.java21,org.jacoco.core.test.validation.java25 -am \
  -Djacoco.skip=true -Dbytecode.version=25 -Djvm.args="-Xverify:all" \
  -Dtest=FramesTest,ExceptionsTest,ConstructorsTest,ControlStructureBeforeSuperConstructorTest,ExplicitInitialFrameTest,FlexibleConstructorBodiesTest,SafetySlotTest,ClassFileVersionsTest,ResizeInstructionsTest

# 3. Aggregated JaCoCo self-coverage report & verify-phase gate (org.jacoco.doc/target/site/jacoco-aggregate/)
# Upstream default mode:
./mvnw verify -Pself-coverage-check \
  -pl jacoco-maven-plugin,org.jacoco.core.test,org.jacoco.agent.rt.test,org.jacoco.examples.test,org.jacoco.doc -am \
  -Dmaven.javadoc.skip=true

# Java 21 fork mode (-Ptia-fork activates Java 21 compilation, src-java21 roots, companion modules, and disables animal-sniffer):
./mvnw clean verify -Ptia-fork,self-coverage-check \
  -pl jacoco-maven-plugin,org.jacoco.core.test,org.jacoco.agent.rt.test,org.jacoco.examples.test,org.jacoco.doc -am \
  -Dmaven.javadoc.skip=true

# Java 21 TIA companion modules (JUnit Jupiter + jqwik tests, license headers, and Spotless checks):
./mvnw verify -Ptia-fork -pl org.jacoco.tia,org.jacoco.tia.test -am -Djacoco.skip=true

# Java 1.5 API compatibility check (enforced in upstream release builds; skipped under -Ptia-fork):
./mvnw animal-sniffer:check@enforce-java-api-compatibility -Prelease -pl org.jacoco.core,org.jacoco.agent.rt

# Self-coverage verifier unit tests (synthetic pass/fail XML fixtures):
./mvnw test -pl org.jacoco.doc -Pself-coverage-check

# 4. Formatting & EPL-2.0 license header gates (run ./mvnw spotless:apply to auto-format)
./mvnw validate spotless:check -pl org.jacoco.core,org.jacoco.agent.rt,org.jacoco.core.test,org.jacoco.agent.rt.test
./mvnw validate spotless:check -Ptia-fork -pl org.jacoco.tia,org.jacoco.tia.test

# 5. JMH benchmarks
./mvnw package -pl org.jacoco.benchmarks -am -Djacoco.skip=true -DskipTests
java -jar org.jacoco.benchmarks/target/benchmarks.jar org.jacoco.core.analysis.AnalyzerBenchmark

# 6. Quint formal spec simulation, tests & model checking (Quint 0.32.0)
quint typecheck specs/tia_runtime.qnt
quint test specs/tia_runtime.qnt
quint run specs/tia_runtime.qnt --invariant=tiaSoundness --max-samples=10000
quint verify specs/tia_runtime.qnt --invariant=tiaSoundness --backend=apalache

# 7. PIT mutation testing (touched runtime/data classes + TIA production logic; >= 90% threshold; report in org.jacoco.tia.test/target/pit-reports/)
# See docs/runtime-collection-verification.md for scope, counts, and justified exclusions.
./mvnw verify -Ptia-fork,pitest -pl org.jacoco.tia.test -am -Djacoco.skip=true -Dmaven.javadoc.skip=true
# Override targetClasses (and optionally targetTests / pitest.mutationThreshold) to mutate a named core or TIA class:
./mvnw verify -Ptia-fork,pitest -pl org.jacoco.tia.test -am -Djacoco.skip=true -Dmaven.javadoc.skip=true \
  -DtargetClasses=org.jacoco.core.data.ExecutionData

# 8. OpenJDK jcstress concurrency suite (outcomes in org.jacoco.tia.test/target/jcstress-results/)
# See docs/runtime-collection-verification.md for outcome explanations aligned with ADR-0011.
./mvnw verify -Ptia-fork,jcstress -pl org.jacoco.tia.test -am -Djacoco.skip=true -Dmaven.javadoc.skip=true
# Override preset mode or test regex (e.g. default/tough mode or a single stress class):
./mvnw verify -Ptia-fork,jcstress -pl org.jacoco.tia.test -am -Djacoco.skip=true -Dmaven.javadoc.skip=true \
  -Djcstress.mode=default -Djcstress.test=ProbeWriteVsCollectNonQuiescentStress
```

---

## 6. Tracked Verification and Benchmark Reports

- **User and integration guide**: [tia-user-guide.md](tia-user-guide.md)
- **Fork changelog**: [CHANGELOG-TIA.md](../CHANGELOG-TIA.md)
- **Verification reports**: [probe-mapping-cache-verification.md](probe-mapping-cache-verification.md), [runtime-collection-verification.md](runtime-collection-verification.md)
- **Benchmarks and external validation**: [probe-mapping-cache.md](benchmarks/probe-mapping-cache.md), [tia-spi-collection.md](benchmarks/tia-spi-collection.md), [forked-jvm-throughput.md](benchmarks/forked-jvm-throughput.md), [entry-probes-checkpoint.md](benchmarks/entry-probes-checkpoint.md), [forked-jvm-disk-cache.md](benchmarks/forked-jvm-disk-cache.md), [external-validation.md](benchmarks/external-validation.md)
