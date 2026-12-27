/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Erich Oliphant - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.tia.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.tia.CacheStats;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeEvidence;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ProbeMappingResult;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.DiscoveryFilter;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.EngineExecutionListener;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.reporting.ReportEntry;

import net.jqwik.api.AfterFailureMode;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.engine.JqwikTestEngine;

/**
 * Full-corpus differential oracle and monotonicity property suite comparing
 * {@link ProbeMappingCache} against independent stock JaCoCo {@code Analyzer}
 * analysis over all dynamically discovered Java, Kotlin, Scala and Groovy
 * validation fixtures plus representative JDK classes.
 */
class CorpusParityProperties {

	enum VectorProfile {
		EMPTY, SINGLETON, SPARSE_LOW, SPARSE_MEDIUM, BALANCED, DENSE_MEDIUM, DENSE_HIGH, FULL
	}

	private static final ValidationCorpus CORPUS = initializeAndPublishCorpus();
	private static final ProbeMappingCache SHARED_CACHE = new ProbeMappingCache();

	private static ValidationCorpus initializeAndPublishCorpus() {
		try {
			final ValidationCorpus corpus = ValidationCorpusDiscovery
					.discoverDefault();
			final Path reportDir = ValidationCorpusDiscovery.resolveReportDir();
			final Path textManifest = corpus.publishManifest(reportDir);
			System.out.println(corpus.formatSummary() + "  Published manifest: "
					+ textManifest);
			return corpus;
		} catch (final IOException e) {
			throw new AssertionError(
					"Failed to discover or publish differential corpus", e);
		}
	}

	@Provide
	Arbitrary<CorpusEntry> corpusEntries() {
		return Arbitraries.of(CORPUS.entries());
	}

	@Provide
	Arbitrary<VectorProfile> vectorProfiles() {
		return Arbitraries.of(VectorProfile.class);
	}

	@Provide
	Arbitrary<EntryProbePolicy> entryPolicies() {
		return Arbitraries.of(EntryProbePolicy.NONE,
				EntryProbePolicy.SELECTIVE);
	}

	@Provide
	Arbitrary<Integer> hitDensities() {
		return Arbitraries.of(0, 5, 15, 35, 50, 75, 90, 100);
	}

	/**
	 * Exhaustively checks exact {@code STANDARD} binary method and line hit
	 * parity against stock {@code Analyzer} for the empty vector, every
	 * singleton probe vector, and the full vector across every class in the
	 * discovered corpus.
	 */
	@Example
	void every_corpus_class_matches_stock_for_empty_every_singleton_and_full_vectors()
			throws IOException {
		final ProbeMappingCache freshCache = new ProbeMappingCache();

		for (final CorpusEntry entry : CORPUS.entries()) {
			final int probeCount = entry.standardProbeCount();
			final long buildsBefore = freshCache.stats().builds();

			// 1. Empty vector
			final boolean[] empty = new boolean[probeCount];
			assertStandardParity(freshCache, entry, empty, "EMPTY", 0L);

			// 2. Every singleton vector
			for (int p = 0; p < probeCount; p++) {
				final boolean[] singleton = new boolean[probeCount];
				singleton[p] = true;
				assertStandardParity(freshCache, entry, singleton,
						"SINGLETON[" + p + "/" + probeCount + "]", p);
			}

			// 3. Full vector
			final boolean[] full = new boolean[probeCount];
			Arrays.fill(full, true);
			assertStandardParity(freshCache, entry, full, "FULL", 0L);

			final CacheStats after = freshCache.stats();
			assertEquals(buildsBefore + 1L, after.builds(),
					"Expected single cache build and subsequent reuse for "
							+ entry);
		}

		final long expectedLookups = CORPUS.entries().stream()
				.mapToLong(e -> 2L + e.standardProbeCount()).sum();
		final CacheStats stats = freshCache.stats();
		assertEquals(CORPUS.entries().size(), stats.builds());
		assertEquals(expectedLookups - CORPUS.entries().size(), stats.hits());
	}

	/**
	 * Checks exact {@code STANDARD} binary method and line hit parity for
	 * sparse and dense vectors over every class in the discovered corpus using
	 * a jqwik-controlled reproducible seed.
	 */
	@Property(tries = 3, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void every_corpus_class_matches_stock_for_sparse_and_dense_vectors(
			@ForAll final long seed) throws IOException {
		for (final CorpusEntry entry : CORPUS.entries()) {
			final int probeCount = entry.standardProbeCount();

			final long sparseSeed = seed ^ entry.classId();
			final boolean[] sparse = generateBoundedDensityVector(probeCount,
					10, sparseSeed);
			assertStandardParity(SHARED_CACHE, entry, sparse, "SPARSE",
					sparseSeed);

			final long denseSeed = seed ^ (entry.classId() * 31L + 17L);
			final boolean[] dense = generateBoundedDensityVector(probeCount, 85,
					denseSeed);
			assertStandardParity(SHARED_CACHE, entry, dense, "DENSE",
					denseSeed);
		}
	}

	/**
	 * Shrinkable per-entry jqwik differential property covering empty,
	 * singleton, sparse, balanced, dense and full vectors across the entire
	 * discovered corpus.
	 */
	@Property(tries = 600, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void sampled_corpus_entry_and_vector_profile_match_stock(
			@ForAll("corpusEntries") final CorpusEntry entry,
			@ForAll("vectorProfiles") final VectorProfile profile,
			@ForAll final long vectorSeed) throws IOException {
		final boolean[] probes = generateVector(entry.standardProbeCount(),
				profile, vectorSeed);
		assertStandardParity(SHARED_CACHE, entry, probes, profile.name(),
				vectorSeed);
	}

	/**
	 * Verifies monotonicity across every class in the discovered corpus under
	 * both {@link EntryProbePolicy#NONE} and
	 * {@link EntryProbePolicy#SELECTIVE}: within a fixed policy, adding probe
	 * hits never removes a covered method, line, or entered method.
	 */
	@Property(tries = 3, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void monotonicity_holds_across_full_corpus_within_fixed_policy(
			@ForAll final long seed) {
		for (final CorpusEntry entry : CORPUS.entries()) {
			for (final EntryProbePolicy policy : List.of(EntryProbePolicy.NONE,
					EntryProbePolicy.SELECTIVE)) {
				final int totalProbes = entry.probeCount(policy);
				final Random rng = new Random(
						seed ^ entry.classId() ^ policy.ordinal());
				final boolean[] current = new boolean[totalProbes];
				ProbeMappingResult.Resolved prev = resolveChecked(SHARED_CACHE,
						entry, policy, current);

				for (final int targetDensity : new int[] { 10, 40, 80, 100 }) {
					for (int i = 0; i < totalProbes; i++) {
						if (!current[i] && (targetDensity >= 100
								|| rng.nextInt(100) < targetDensity)) {
							current[i] = true;
						}
					}
					final ProbeMappingResult.Resolved next = resolveChecked(
							SHARED_CACHE, entry, policy, current);
					assertMonotonic(entry, policy, prev, next, seed,
							"density=" + targetDensity);
					prev = next;
				}
			}
		}
	}

	/**
	 * Shrinkable per-entry monotonicity property verifying that adding any
	 * subset of hits to any base vector never removes a covered method, line,
	 * or entered method within a fixed policy.
	 */
	@Property(tries = 600, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void adding_hits_never_removes_covered_elements(
			@ForAll("corpusEntries") final CorpusEntry entry,
			@ForAll("entryPolicies") final EntryProbePolicy entryPolicy,
			@ForAll("hitDensities") final int baseDensity,
			@ForAll("hitDensities") final int addedDensity,
			@ForAll final long seed) {
		final int totalProbes = entry.probeCount(entryPolicy);
		final Random rng = new Random(seed);
		final boolean[] base = new boolean[totalProbes];
		final boolean[] superset = new boolean[totalProbes];
		for (int i = 0; i < totalProbes; i++) {
			final boolean baseHit = baseDensity > 0
					&& (baseDensity >= 100 || rng.nextInt(100) < baseDensity);
			final boolean extraHit = addedDensity > 0
					&& (addedDensity >= 100 || rng.nextInt(100) < addedDensity);
			base[i] = baseHit;
			superset[i] = baseHit || extraHit;
		}
		if (totalProbes > 0 && Arrays.equals(base, superset)) {
			// Flip one additional unhit probe when possible so the pair is
			// strictly ordered.
			final int start = rng.nextInt(totalProbes);
			for (int offset = 0; offset < totalProbes; offset++) {
				final int idx = (start + offset) % totalProbes;
				if (!superset[idx]) {
					superset[idx] = true;
					break;
				}
			}
		}

		final ProbeMappingResult.Resolved baseResolved = resolveChecked(
				SHARED_CACHE, entry, entryPolicy, base);
		final ProbeMappingResult.Resolved supersetResolved = resolveChecked(
				SHARED_CACHE, entry, entryPolicy, superset);
		assertMonotonic(entry, entryPolicy, baseResolved, supersetResolved,
				seed, "baseDensity=" + baseDensity + ", addedDensity="
						+ addedDensity);
	}

	/**
	 * Verifies that a failing differential parity property reports a
	 * reproducible jqwik seed, persists it to {@code jqwik.database}, and
	 * replays the exact same failing input on the next run.
	 */
	@Example
	void failing_parity_property_reports_reproducible_seed_and_replays()
			throws Exception {
		final String configuredDb = System.getProperty("jqwik.database");
		assertNotNull(configuredDb,
				"jqwik.database system property must be configured for failing seed retention");
		assertFalse(configuredDb.isBlank());

		final Path tempDir = Files
				.createTempDirectory("jqwik-corpus-parity-seed");
		final Path tempDb = tempDir.resolve("jqwik-database");
		try {
			ParitySeedRetentionProbe.failOnNextRun = true;
			ParitySeedRetentionProbe.observedSamples.clear();
			ParitySeedRetentionProbe.lastFailingSample = null;

			final JqwikRunResult firstRun = runJqwikClass(
					ParitySeedRetentionProbe.class, tempDb);
			assertTrue(firstRun.results().stream().anyMatch(
					r -> r.getStatus() == TestExecutionResult.Status.FAILED),
					"Expected injected failure on first jqwik run");
			assertTrue(
					firstRun.reportEntries().stream()
							.anyMatch(e -> e.getKeyValuePairs().values()
									.stream()
									.anyMatch(v -> v.matches(
											"(?s).*\\bseed = -?\\d+\\b.*"))),
					"Expected jqwik failure report to include a reproducible numeric seed, got: "
							+ firstRun.reportEntries());
			assertTrue(Files.exists(tempDb) && Files.size(tempDb) > 0,
					"jqwik must persist failing seed in " + tempDb);

			final String failingSample = ParitySeedRetentionProbe.lastFailingSample;
			assertNotNull(failingSample);

			ParitySeedRetentionProbe.observedSamples.clear();
			ParitySeedRetentionProbe.lastFailingSample = null;
			final JqwikRunResult replayRun = runJqwikClass(
					ParitySeedRetentionProbe.class, tempDb);
			assertTrue(replayRun.results().stream().anyMatch(
					r -> r.getStatus() == TestExecutionResult.Status.FAILED),
					"Expected replayed failure on second jqwik run");
			assertFalse(ParitySeedRetentionProbe.observedSamples.isEmpty());
			assertEquals(failingSample,
					ParitySeedRetentionProbe.observedSamples.get(0),
					"jqwik replay must reproduce the exact failing corpus sample first");
		} finally {
			ParitySeedRetentionProbe.failOnNextRun = false;
			ParitySeedRetentionProbe.observedSamples.clear();
			ParitySeedRetentionProbe.lastFailingSample = null;
			Files.deleteIfExists(tempDb);
			Files.deleteIfExists(tempDir);
		}
	}

	private static void assertStandardParity(final ProbeMappingCache cache,
			final CorpusEntry entry, final boolean[] probes,
			final String vectorKind, final long vectorSeed) throws IOException {
		final ProbeMappingResult.Resolved resolved = resolveChecked(cache,
				entry, EntryProbePolicy.NONE, probes);
		final StockStandardOracle.StockCoverage expected = StockStandardOracle
				.analyze(entry, probes);

		assertEquals(expected.hitMethods(), resolved.hitMethods(),
				() -> "STANDARD method hit mismatch for " + entry + " [vector="
						+ vectorKind + ", seed=" + vectorSeed + ", hitProbes="
						+ hitProbeIndices(probes) + "]");
		assertEquals(expected.hitLines(), resolved.hitLines(),
				() -> "STANDARD line hit mismatch for " + entry + " [vector="
						+ vectorKind + ", seed=" + vectorSeed + ", hitProbes="
						+ hitProbeIndices(probes) + "]");
		assertFalse(resolved.entryEvidenceAvailable(),
				() -> "Entry evidence must be unavailable under NONE for "
						+ entry);
		assertTrue(resolved.enteredMethods().isEmpty(),
				() -> "Entered methods must be empty under NONE for " + entry);
	}

	private static ProbeMappingResult.Resolved resolveChecked(
			final ProbeMappingCache cache, final CorpusEntry entry,
			final EntryProbePolicy policy, final boolean[] probes) {
		final ProbeEvidence evidence = ProbeEvidence
				.from(new ExecutionData(entry.classId(), entry.className(),
						probes.clone()), policy, entry.fingerprint(policy));
		final ProbeMappingResult result = cache.resolve(entry.classBytes(),
				FilterPolicy.STANDARD, evidence);
		return assertInstanceOf(ProbeMappingResult.Resolved.class, result,
				() -> "Expected Resolved result for " + entry + " under "
						+ policy + " but got " + result);
	}

	private static void assertMonotonic(final CorpusEntry entry,
			final EntryProbePolicy policy,
			final ProbeMappingResult.Resolved base,
			final ProbeMappingResult.Resolved superset, final long seed,
			final String detail) {
		assertTrue(superset.hitMethods().containsAll(base.hitMethods()),
				() -> "Monotonicity violated for hitMethods on " + entry
						+ " [policy=" + policy + ", seed=" + seed + ", "
						+ detail + "]: removed="
						+ difference(base.hitMethods(), superset.hitMethods()));
		assertTrue(superset.hitLines().containsAll(base.hitLines()),
				() -> "Monotonicity violated for hitLines on " + entry
						+ " [policy=" + policy + ", seed=" + seed + ", "
						+ detail + "]: removed="
						+ difference(base.hitLines(), superset.hitLines()));
		assertTrue(superset.enteredMethods().containsAll(base.enteredMethods()),
				() -> "Monotonicity violated for enteredMethods on " + entry
						+ " [policy=" + policy + ", seed=" + seed + ", "
						+ detail + "]: removed="
						+ difference(base.enteredMethods(),
								superset.enteredMethods()));
	}

	private static <T> Set<T> difference(final Set<T> before,
			final Set<T> after) {
		final java.util.HashSet<T> diff = new java.util.HashSet<>(before);
		diff.removeAll(after);
		return diff;
	}

	private static boolean[] generateVector(final int count,
			final VectorProfile profile, final long seed) {
		final boolean[] probes = new boolean[count];
		if (count == 0) {
			return probes;
		}
		final Random rng = new Random(seed);
		return switch (profile) {
		case EMPTY -> probes;
		case SINGLETON -> {
			probes[rng.nextInt(count)] = true;
			yield probes;
		}
		case SPARSE_LOW -> generateBoundedDensityVector(count, 5, seed);
		case SPARSE_MEDIUM -> generateBoundedDensityVector(count, 15, seed);
		case BALANCED -> generateBoundedDensityVector(count, 50, seed);
		case DENSE_MEDIUM -> generateBoundedDensityVector(count, 80, seed);
		case DENSE_HIGH -> generateBoundedDensityVector(count, 95, seed);
		case FULL -> {
			Arrays.fill(probes, true);
			yield probes;
		}
		};
	}

	private static boolean[] generateBoundedDensityVector(final int count,
			final int densityPercent, final long seed) {
		final boolean[] probes = new boolean[count];
		if (count == 0 || densityPercent <= 0) {
			return probes;
		}
		if (densityPercent >= 100) {
			Arrays.fill(probes, true);
			return probes;
		}
		final Random rng = new Random(seed);
		int hits = 0;
		for (int i = 0; i < count; i++) {
			final boolean hit = rng.nextInt(100) < densityPercent;
			probes[i] = hit;
			if (hit) {
				hits++;
			}
		}
		if (count >= 2) {
			if (hits == 0) {
				probes[rng.nextInt(count)] = true;
			} else if (hits == count) {
				probes[rng.nextInt(count)] = false;
			}
		}
		return probes;
	}

	private static List<Integer> hitProbeIndices(final boolean[] probes) {
		final List<Integer> ids = new ArrayList<>();
		for (int i = 0; i < probes.length; i++) {
			if (probes[i]) {
				ids.add(Integer.valueOf(i));
			}
		}
		return ids;
	}

	/**
	 * Nested helper container invoked explicitly by
	 * {@link #failing_parity_property_reports_reproducible_seed_and_replays()}
	 * against a temporary {@code jqwik.database} path (not discovered by
	 * Surefire because it is non-public/nested and its name does not match
	 * Surefire patterns).
	 */
	static class ParitySeedRetentionProbe {

		static volatile boolean failOnNextRun = false;
		static final List<String> observedSamples = new CopyOnWriteArrayList<>();
		static volatile String lastFailingSample = null;

		@Provide
		Arbitrary<Integer> entryIndices() {
			return Arbitraries.integers().between(0,
					CORPUS.entries().size() - 1);
		}

		@Provide
		Arbitrary<VectorProfile> profiles() {
			return Arbitraries.of(VectorProfile.class);
		}

		@Property(tries = 10, afterFailure = AfterFailureMode.SAMPLE_FIRST)
		void probe_retained_parity_seed(
				@ForAll("entryIndices") final int entryIndex,
				@ForAll("profiles") final VectorProfile profile,
				@ForAll final long vectorSeed) {
			final CorpusEntry entry = CORPUS.entries().get(entryIndex);
			final String sample = entry.className() + "|" + profile + "|"
					+ vectorSeed;
			observedSamples.add(sample);
			if (failOnNextRun) {
				lastFailingSample = sample;
				throw new AssertionError("injected-parity-failure:" + sample);
			}
		}
	}

	private record JqwikRunResult(List<TestExecutionResult> results,
			List<ReportEntry> reportEntries) {
	}

	private static JqwikRunResult runJqwikClass(final Class<?> containerClass,
			final Path databasePath) {
		final String previousDbProp = System.getProperty("jqwik.database");
		System.setProperty("jqwik.database", databasePath.toString());
		try {
			final JqwikTestEngine engine = new JqwikTestEngine();
			final DiscoverySelector selector = DiscoverySelectors
					.selectClass(containerClass);
			final EngineDiscoveryRequest discoveryRequest = new EngineDiscoveryRequest() {
				@Override
				public <T extends DiscoverySelector> List<T> getSelectorsByType(
						final Class<T> selectorType) {
					if (selectorType.isInstance(selector)) {
						return List.of(selectorType.cast(selector));
					}
					return Collections.emptyList();
				}

				@Override
				public <T extends DiscoveryFilter<?>> List<T> getFiltersByType(
						final Class<T> filterType) {
					return Collections.emptyList();
				}

				@Override
				public ConfigurationParameters getConfigurationParameters() {
					return new ConfigurationParameters() {
						@Override
						public Optional<String> get(final String key) {
							if ("jqwik.database".equals(key)) {
								return Optional.of(databasePath.toString());
							}
							if ("jqwik.reporting.usejunitplatform"
									.equals(key)) {
								return Optional.of("true");
							}
							return Optional.empty();
						}

						@Override
						public Optional<Boolean> getBoolean(final String key) {
							if ("jqwik.reporting.usejunitplatform"
									.equals(key)) {
								return Optional.of(Boolean.TRUE);
							}
							return Optional.empty();
						}

						@Override
						@SuppressWarnings("deprecation")
						public int size() {
							return 2;
						}

						@Override
						public Set<String> keySet() {
							return Set.of("jqwik.database",
									"jqwik.reporting.usejunitplatform");
						}
					};
				}
			};
			final TestDescriptor root = engine.discover(discoveryRequest,
					UniqueId.forEngine(engine.getId()));
			final List<TestExecutionResult> results = new ArrayList<>();
			final List<ReportEntry> reports = new ArrayList<>();
			final EngineExecutionListener listener = new EngineExecutionListener() {
				@Override
				public void dynamicTestRegistered(
						final TestDescriptor testDescriptor) {
				}

				@Override
				public void executionSkipped(
						final TestDescriptor testDescriptor,
						final String reason) {
				}

				@Override
				public void executionStarted(
						final TestDescriptor testDescriptor) {
				}

				@Override
				public void executionFinished(
						final TestDescriptor testDescriptor,
						final TestExecutionResult testExecutionResult) {
					if (testDescriptor.isTest()) {
						results.add(testExecutionResult);
					}
				}

				@Override
				public void reportingEntryPublished(
						final TestDescriptor testDescriptor,
						final ReportEntry entry) {
					reports.add(entry);
				}
			};
			engine.execute(new ExecutionRequest(root, listener,
					discoveryRequest.getConfigurationParameters()));
			return new JqwikRunResult(results, reports);
		} finally {
			if (previousDbProp == null) {
				System.clearProperty("jqwik.database");
			} else {
				System.setProperty("jqwik.database", previousDbProp);
			}
		}
	}

}
