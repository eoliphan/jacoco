# ProbeMappingCache Verification and Mutation Gate

This document records the property-based verification suites, independent reference oracles, and PIT mutation gate for `ProbeMappingCache` and its supporting codec, disk store, filter, and line-map classes (`#35`, `#36`, parent `#7`).

See [runtime-collection-verification.md](runtime-collection-verification.md) for the jcstress concurrency suite and the runtime collection and reconciliation PIT counts.

## Property-Based and Differential Verification Suites

All suites live under `org.jacoco.tia.test/src/org/jacoco/tia/corpus/` and run in the `Build & Test` CI job on JDK 21 and JDK 25 (`.github/workflows/tia-ci.yml`). Compile the validation corpus modules before running the full `org.jacoco.tia.test` module:

```bash
./mvnw -B -e test-compile -Ptia-fork -Dbytecode.version=21 \
  -pl 'org.jacoco.core.test,org.jacoco.core.test.validation,!org.jacoco.doc,!jacoco,!org.jacoco.benchmarks,!org.jacoco.agent.rt.test,!org.jacoco.ant.test' \
  -am -amd -Djacoco.skip=true

./mvnw -B -e verify -Ptia-fork \
  -pl org.jacoco.tia,org.jacoco.tia.test -am \
  -Djacoco.skip=true
```

### Independent References and Verified Properties

1. **Dynamic corpus discovery and standard parity (`CorpusParityProperties`, `StockStandardOracle`)**:
   - Discovers Java, Kotlin, Scala, and Groovy validation targets dynamically at run time and adds 20 representative JDK classes.
   - Publishes `corpus-manifest.txt` and `corpus-manifest.json` and fails closed on missing required language groups or uncompiled expected Java validation modules.
   - Compares `STANDARD` binary method and line hits against stock `Analyzer` with `CoverageBuilder` for the empty vector, every singleton vector, sparse, balanced, dense, and full vectors.
   - Verifies monotonicity within a fixed policy and records reproducible failing jqwik seeds in `target/jqwik-database`.
2. **Pre-filter Kotlin SMAP inline fragments (`CacheContractProperties`, `StockKotlinFragmentOracle`)**:
   - Uses `StockKotlinFragmentOracle`, which extracts pre-filter SMAP fragments from stock `Analyzer` independently of `StockStandardOracle` filtered line results.
   - Verifies that the discovered Kotlin validation corpus contains SMAP inline fragment classes where pre-filter fragments diverge from filtered caller lines.
   - Exhaustively checks empty, every singleton, and full vectors for every fragment-bearing Kotlin corpus class, plus jqwik-generated sparse, balanced, dense, and full vectors under both `EntryProbePolicy.NONE` and `EntryProbePolicy.SELECTIVE` and across `FilterPolicy.STANDARD` and `FilterPolicy.TIA_SAFE`.
   - Verifies fragment monotonicity within a fixed policy and confirms that tail method-entry hits never leak into `hitFragments`.
3. **Per-invocation evidence and swap detection (`CacheContractProperties`, `PerInvocationReferenceOracle`)**:
   - Uses `PerInvocationReferenceOracle`, which computes expected per-invocation method, line, and Kotlin inline fragment dependencies from stock analysis without invoking `ProbeMappingCache`.
   - Verifies at least two test invocations with different dependencies resolved through a single shared `ProbeMappingCache`.
   - Verifies explicitly that swapping two tests' dependencies preserves aggregate totals and union coverage (Coverage equivalence) while causing `PerInvocationReferenceOracle.assertPerInvocationEquivalence` to fail (enforcing TIA equivalence).
4. **Persistence round trips (`CacheContractProperties`, `ProbeMappingDiskPersistenceProperties`)**:
   - Persists generated mappings across the full discovered corpus (Java, Kotlin, Scala, Groovy, and JDK) and Kotlin fragment classes under both `FilterPolicy` values and both `EntryProbePolicy` values.
   - Reloads from a fresh disk-backed `ProbeMappingCache` instance and verifies exact equality across empty, singleton, sparse, dense, and full vectors with zero rebuilds and zero invalidations.
5. **Generated mismatch rejection (`CacheContractProperties`)**:
   - Generates mismatched VM class names, mismatched probe vector lengths, out-of-bounds probe IDs, and incompatible layouts (mutated fingerprint hex digits, wrong schema versions, other corpus fingerprints, opposite entry policies, missing fingerprints, and CRC64-forged equal-ID equal-name equal-count swapped layouts).
   - Verifies that `ProbeMappingCache.resolve` rejects every mismatch with the expected `ProbeMappingResult.Unavailable` reason without poisoning existing valid cache entries, and that `ProbeEvidence.isLayoutCompatibleWith` and `ProbeEvidence.merge` reject the incompatible layouts.

## PIT Mutation Gate (`ProbeMappingCache` Scope)

PIT runs via `org.jacoco.tia.test/pom.xml` (`-Ptia-fork,pitest`) and is validated in the `Heavy Verification (x86_64)` workflow job (`.github/workflows/tia-ci.yml`). The CI validator enforces a mutation score of at least `90%` across three gates:

1. Overall PIT target scope (`>= 90%`).
2. All new TIA production logic (`>= 90%`).
3. Dedicated `ProbeMappingCache`, codec, disk-store, filter, and line-map production logic (`>= 90%`).

Run locally on JDK 21:

```bash
./mvnw -V -B verify -Ptia-fork,pitest \
  -pl org.jacoco.tia.test -am \
  -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

### Mutation Scope and Counts (`ProbeMappingCache` Subsystem)

| Class | Category | Mutations | Killed | Score | Survived | No Coverage |
|---|---|---:|---:|---:|---:|---:|
| `org.jacoco.tia.CacheRuntimeInfo` | Cache runtime metadata | 7 | 7 | 100.0% | 0 | 0 |
| `org.jacoco.tia.CacheStats` | Pure data-carrier record | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.ClassProbeMap` | Line and method map | 63 | 61 | 96.8% | 1 | 1 |
| `org.jacoco.tia.ClassProbeMap$StockStandardResult` | Pure data-carrier record | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder` | Bytecode probe-map builder | 122 | 113 | 92.6% | 7 | 2 |
| `org.jacoco.tia.ClassProbeMapBuilder$BuildOutcome` | Builder outcome record | 4 | 4 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder$IntList` | Builder CSR line accumulator | 13 | 10 | 76.9% | 2 | 1 |
| `org.jacoco.tia.ClassProbeMapBuilder$LongList` | Builder CSR fragment accumulator | 15 | 11 | 73.3% | 3 | 1 |
| `org.jacoco.tia.ClassProbeMapBuilder$MetadataOutcome` | Prefix metadata outcome record | 4 | 4 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder$StandardProbeDescriptor` | Probe descriptor record | 1 | 1 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder$StaticClassVisitor` | Static class visitor and SMAP mapper | 66 | 60 | 90.9% | 6 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder$StaticClassVisitor$StaticMethodVisitor` | Static method CFG and probe visitor | 85 | 77 | 90.6% | 7 | 1 |
| `org.jacoco.tia.ClassProbeMapBuilder$StaticInstruction` | Static instruction probe propagation | 36 | 32 | 88.9% | 4 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder$StaticInstructionsBuilder` | Static CFG builder | 23 | 22 | 95.7% | 1 | 0 |
| `org.jacoco.tia.ClassProbeMapBuilder$StaticMethodCoverageCalculator` | Static filter application calculator | 34 | 28 | 82.4% | 2 | 4 |
| `org.jacoco.tia.EntryProbePolicy` | Entry probe policy enum | 1 | 1 | 100.0% | 0 | 0 |
| `org.jacoco.tia.FilterPolicy` | Pure policy enum | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.MethodId` | Pure method identity record | 0 | 0 | N/A | 0 | 0 |
| `org.jacoco.tia.ProbeEvidence` | Class probe evidence and merge logic | 29 | 29 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeLayoutFingerprint` | Versioned layout fingerprint | 6 | 6 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingCache` | Concurrent cache and validation | 71 | 68 | 95.8% | 0 | 3 |
| `org.jacoco.tia.ProbeMappingCache$BuildOrFailure` | Cache build outcome record | 2 | 2 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingCodec` | Binary persistence codec | 269 | 249 | 92.6% | 20 | 0 |
| `org.jacoco.tia.ProbeMappingCodec$CodecException` | Codec exception type | 1 | 1 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingCodec$IntAccumulator` | Codec CSR accumulator | 10 | 8 | 80.0% | 2 | 0 |
| `org.jacoco.tia.ProbeMappingCodec$Reader` | Codec binary reader | 73 | 67 | 91.8% | 6 | 0 |
| `org.jacoco.tia.ProbeMappingCodec$Writer` | Codec binary writer | 30 | 30 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingDiskStore` | Atomic sharded disk store | 86 | 71 | 82.6% | 7 | 8 |
| `org.jacoco.tia.ProbeMappingDiskStore$LoadResult` | Disk load result record | 3 | 3 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingKey` | 10-component cache key record | 5 | 5 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingResult$Resolved` | Resolved result record | 10 | 10 | 100.0% | 0 | 0 |
| `org.jacoco.tia.ProbeMappingResult$Unavailable` | Unavailable result record | 1 | 1 | 100.0% | 0 | 0 |
| `org.jacoco.tia.StandardProbeMapping` | Immutable standard prefix and CSR maps | 102 | 99 | 97.1% | 3 | 0 |
| `org.jacoco.tia.TiaSafeFilter` | ADR-0012 TIA_SAFE filter adapter | 44 | 41 | 93.2% | 3 | 0 |
| `org.jacoco.tia.TiaSafeFilter$AdaptedFilterContext` | Filter context adapter | 9 | 9 | 100.0% | 0 | 0 |
| `org.jacoco.tia.UnavailableReason` | Pure enum | 0 | 0 | N/A | 0 | 0 |
| **Subtotal (`ProbeMappingCache` / codec / disk-store / filter / line-map)** | | **1225** | **1130** | **92.2%** | **74** | **21** |
| **Total (all PIT targets: runtime/data + reconciliation + selector + cache)** | | **1987** | **1873** | **94.3%** | **92** | **22** |
| **Subtotal (all new TIA production logic)** | | **1943** | **1829** | **94.1%** | **92** | **22** |

### Justified Exclusions

1. **Production method exclusions (`<excludedMethods>`)**:
   - No production method in the `ProbeMappingCache`, codec, disk-store, filter, or line-map classes is excluded from PIT.
   - The only `<excludedMethods>` entries in `org.jacoco.tia.test/pom.xml` remain `RuntimeData.generateArgumentArray` and `RuntimeData.generateAccessCall` (untouched upstream ASM instrumentation emitters covered by `org.jacoco.core.test`).
2. **Test class exclusions (`<excludedTestClasses>`)**:
   - `org.jacoco.tia.fuzz.*` and `org.jacoco.tia.ProbeMappingInstrumenterIntegrationTest`: Excluded from PIT minions because PIT's built-in `DisableJacocoTransformer` rewrites `org.jacoco.core.instr.Instrumenter.instrument(...)` to a no-op inside PIT minions, which breaks tests that assert on `Instrumenter` output. The `Instrumenter`-dependent cases were separated into `ProbeMappingInstrumenterIntegrationTest` so `ProbeMappingCacheTest` and `EntryProbeMappingTest` execute in PIT minions.
   - `org.jacoco.tia.ShadedAgentTiaSpiIntegrationTest`, `org.jacoco.tia.attribution.AttributionCorpusIntegrationTest`, and `org.jacoco.tia.mutation.*`: Subprocess `-javaagent` and bytecode-mutation integration suites rather than in-process unit tests for PIT minions.
3. **Zero-mutation classes in scope (not excluded from PIT)**:
   - Pure enums: `FilterPolicy`, `UnavailableReason`, `ProbeMappingCodec$FailureKind`, `ProbeMappingDiskStore$LoadStatus`.
   - Pure interfaces: `ProbeMappingResult`, `ProbeMappingCache$StockStandardAnalyzer`.
   - Pure data-carrier records and exception wrappers with no mutable branch logic: `CacheStats`, `MethodId`, `ClassProbeMap$StockStandardResult`, `ClassProbeMapBuilder$InstrumentedClassException`, `ClassProbeMapBuilder$LayoutAnalysis`, `ClassProbeMapBuilder$LayoutMetadata`, `ClassProbeMapBuilder$StaticInstructionsBuilder$Jump`, `ClassProbeMapBuilder$StaticMethodCoverageCalculator$MethodResult`, `ProbeMappingCache$StandardPrefixKey`, `ProbeMappingCache$StandardPrefixScope`.
   - Compiler-generated synthetic switch tables: `ClassProbeMapBuilder$1`, `ProbeMappingCodec$1`.
4. **Remaining surviving and uncovered mutants (not excluded from PIT)**:
   - `ProbeMappingCodec` and `ProbeMappingCodec$Reader`: Pre-allocation DoS bounds (`count > remaining() / 2` and `remaining() / 3`), exact boundary shifts where downstream varint or loop bounds still reject malformed payloads, and `IntAccumulator` backing-array growth arithmetic.
   - `ProbeMappingDiskStore`: Concurrent-truncation and unexpected `IOException` catch paths during `load` and `write` cleanup, plus `MAX_ENTRY_BYTES` (`64 MiB`) boundary checks.
   - `ClassProbeMapBuilder` and nested visitors: Empty-bucket guards in `IntList` and `LongList` (buckets are allocated only upon first element), defensive null guards in `StaticMethodCoverageCalculator.isSupported`, `V27 + 1` / `V27 + 2` preview-version copy branches in `safeClassReaderFor`, and equivalent capacity or optimization conditionals.
   - `ProbeMappingCache`: Concurrent-race double-check branches inside `ConcurrentHashMap.compute` when another thread inserts a colliding key concurrently.
