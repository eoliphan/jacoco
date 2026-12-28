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
package org.jacoco.tia.benchmark.forked;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.jacoco.tia.benchmark.forked.app.SharedContextBootstrap;
import org.jacoco.tia.benchmark.forked.app.WorkloadModule;
import org.junit.Test;

/**
 * Verification tests for {@link ForkedJvmThroughputRunner},
 * {@link ForkedJvmWorker}, {@link StockJacocoTestExecutionListener},
 * {@link SyntheticServiceJarBuilder}, and {@link ForkedBenchmarkSuites}.
 */
public class ForkedJvmThroughputBenchmarkTest {

	@Test
	public void synthetic_sut_jar_builds_deterministic_valid_classes()
			throws Exception {
		final File jarA = Files.createTempFile("sut-a-", ".jar").toFile();
		final File jarB = Files.createTempFile("sut-b-", ".jar").toFile();
		try {
			final SyntheticServiceJarBuilder.BuildSummary sumA = SyntheticServiceJarBuilder
					.buildJar(jarA, 16);
			final SyntheticServiceJarBuilder.BuildSummary sumB = SyntheticServiceJarBuilder
					.buildJar(jarB, 16);
			assertEquals(16, sumA.classCount);
			assertEquals(sumA.totalBytes, sumB.totalBytes);
			assertTrue(
					"Expected realistic class size > 1500 B/class, got "
							+ sumA.meanBytesPerClass(),
					sumA.meanBytesPerClass() > 1500.0);
			final byte[] bytesA = Files.readAllBytes(jarA.toPath());
			final byte[] bytesB = Files.readAllBytes(jarB.toPath());
			assertEquals(bytesA.length, bytesB.length);
			for (int i = 0; i < bytesA.length; i++) {
				assertEquals("Byte mismatch at offset " + i, bytesA[i],
						bytesB[i]);
			}
			try {
				SyntheticServiceJarBuilder.generateClassBytes(-1);
				fail("Expected IllegalArgumentException for negative moduleIndex");
			} catch (final IllegalArgumentException expected) {
				// expected
			}
		} finally {
			jarA.delete();
			jarB.delete();
		}
	}

	@Test
	public void end_to_end_tia_spi_matches_stock_jacoco_parity_and_baseline_across_forks()
			throws Exception {
		verifyEndToEndParityAcrossForks(false);
	}

	@Test
	public void end_to_end_tia_spi_matches_stock_jacoco_parity_and_baseline_across_forks_with_entry_probes()
			throws Exception {
		verifyEndToEndParityAcrossForks(true);
	}

	private static void verifyEndToEndParityAcrossForks(
			final boolean entryProbes) throws Exception {
		// Use 4 suite classes (60 JUnit 5 tests) and 32 synthetic modules with
		// -Xverify:all so verification stays fast while testing full bytecode
		// verification, packaged shaded jacocoagent.jar loading, and
		// bit-for-bit
		// per-test method/line parity across 2 forked JVMs.
		final String suiteName = entryProbes ? "verify-e2e-entry"
				: "verify-e2e";
		final ForkedJvmThroughputRunner.RunSpec baselineSpec = new ForkedJvmThroughputRunner.RunSpec(
				suiteName, ForkedJvmWorker.BenchmarkMode.BASELINE, 2, 4, 32, 1,
				8, 0, 0L, 0, 1, entryProbes, false, true, "256m", null);
		final ForkedJvmThroughputRunner.ConfigSummary baseline = ForkedJvmThroughputRunner
				.runConfiguration(baselineSpec);
		assertEquals(1, baseline.trials.size());
		assertEquals(60, baseline.trials.get(0).totalTestsExecuted());
		assertTrue(baseline.trials.get(0).throughputTestsPerSecond() > 0.0);
		assertEquals(ForkedBenchmarkSuites.SUITE_CLASS_COUNT,
				ForkedBenchmarkSuites.allSuiteClasses().length);
		assertEquals(240, ForkedBenchmarkSuites.TOTAL_TEST_COUNT);
		for (final ForkedJvmThroughputRunner.ForkResult f : baseline.trials
				.get(0).forks) {
			assertEquals("none", f.verifiedAgentSource);
			assertEquals(30, f.testsExecuted);
			assertEquals(0, f.testsFailed);
		}

		final ForkedJvmThroughputRunner.RunSpec stockSpec = new ForkedJvmThroughputRunner.RunSpec(
				suiteName, ForkedJvmWorker.BenchmarkMode.STOCK_JACOCO, 2, 4, 32,
				1, 8, 0, 0L, 0, 1, entryProbes, true, true, "256m", null);
		final ForkedJvmThroughputRunner.ConfigSummary stock = ForkedJvmThroughputRunner
				.runConfiguration(stockSpec);
		assertEquals(60, stock.trials.get(0).totalTestsExecuted());

		final ForkedJvmThroughputRunner.RunSpec tiaSpec = new ForkedJvmThroughputRunner.RunSpec(
				suiteName, ForkedJvmWorker.BenchmarkMode.TIA_SPI, 2, 4, 32, 1,
				8, 0, 0L, 0, 1, entryProbes, true, true, "256m", null);
		final ForkedJvmThroughputRunner.ConfigSummary tia = ForkedJvmThroughputRunner
				.runConfiguration(tiaSpec);
		assertEquals(60, tia.trials.get(0).totalTestsExecuted());

		long stockMethods = 0L;
		long stockLines = 0L;
		for (final ForkedJvmThroughputRunner.ForkResult f : stock.trials
				.get(0).forks) {
			assertEquals("jacocoagent.jar", f.verifiedAgentSource);
			assertEquals(0, f.unresolvedClasses);
			assertTrue(f.totalExecBytes > 0L);
			stockMethods += f.totalHitMethods;
			stockLines += f.totalHitLines;
		}

		long tiaMethods = 0L;
		long tiaLines = 0L;
		long tiaEnteredMethods = 0L;
		long tiaCacheBuilds = 0L;
		long tiaCacheHits = 0L;
		for (final ForkedJvmThroughputRunner.ForkResult f : tia.trials
				.get(0).forks) {
			assertEquals("jacocoagent.jar", f.verifiedAgentSource);
			assertEquals(0, f.unresolvedClasses);
			assertEquals(0L, f.cacheStockFallbacks);
			assertEquals(30, f.completeInvocations);
			assertEquals(0L, f.totalExecBytes);
			assertTrue("Expected ProbeMappingCache builds > 0",
					f.cacheBuilds > 0L);
			assertTrue("Expected ProbeMappingCache hits > 0", f.cacheHits > 0L);
			tiaMethods += f.totalHitMethods;
			tiaLines += f.totalHitLines;
			tiaEnteredMethods += f.totalEnteredMethods;
			tiaCacheBuilds += f.cacheBuilds;
			tiaCacheHits += f.cacheHits;
		}

		assertTrue(tiaMethods > 0L);
		assertTrue(tiaLines > 0L);
		if (entryProbes) {
			assertTrue("Expected entered methods > 0 when entryProbes=true",
					tiaEnteredMethods > 0L);
		} else {
			assertEquals(0L, tiaEnteredMethods);
		}
		assertEquals("Total hit methods must match stock JaCoCo exactly",
				stockMethods, tiaMethods);
		assertEquals("Total hit lines must match stock JaCoCo exactly",
				stockLines, tiaLines);
		assertTrue(tiaCacheHits > tiaCacheBuilds);

		// Bit-for-bit per-test SHA-256 parity across all 60 JUnit 5 tests.
		final Map<String, String> stockDigests = stock.trials.get(0)
				.mergedEvidenceDigests();
		final Map<String, String> tiaDigests = tia.trials.get(0)
				.mergedEvidenceDigests();
		assertEquals(60, stockDigests.size());
		assertEquals("Per-test method/line evidence must match bit-for-bit",
				stockDigests, tiaDigests);
	}

	@Test
	public void disk_cache_warm_reuses_persisted_mappings_across_forks_without_entry_probes()
			throws Exception {
		verifyWarmDiskCacheAcrossForks(false);
	}

	@Test
	public void disk_cache_warm_reuses_persisted_mappings_across_forks_with_entry_probes()
			throws Exception {
		verifyWarmDiskCacheAcrossForks(true);
	}

	private static void verifyWarmDiskCacheAcrossForks(
			final boolean entryProbes) throws Exception {
		final String suiteName = entryProbes ? "verify-disk-warm-entry"
				: "verify-disk-warm";
		final Path explicitCacheDir = Files
				.createTempDirectory("jacoco-test-warm-cache-");
		try {
			final ForkedJvmThroughputRunner.RunSpec stockSpec = new ForkedJvmThroughputRunner.RunSpec(
					suiteName, ForkedJvmWorker.BenchmarkMode.STOCK_JACOCO, 2, 4,
					32, 1, 8, 250, 0L, 0, 1, entryProbes, true, true, "256m",
					null);
			final ForkedJvmThroughputRunner.ConfigSummary stock = ForkedJvmThroughputRunner
					.runConfiguration(stockSpec);

			// warmupTrials=0 exercises the explicit 1-fork pre-warm pass before
			// the measured 2-fork trial.
			final ForkedJvmThroughputRunner.RunSpec warmSpec = new ForkedJvmThroughputRunner.RunSpec(
					suiteName, ForkedJvmWorker.BenchmarkMode.TIA_SPI, 2, 4, 32,
					1, 8, 250, 0L, 0, 1, entryProbes, true, true, "256m", null,
					ForkedJvmThroughputRunner.DiskCacheMode.WARM,
					explicitCacheDir);
			final ForkedJvmThroughputRunner.ConfigSummary warm = ForkedJvmThroughputRunner
					.runConfiguration(warmSpec);

			assertEquals(1, warm.trials.size());
			assertEquals(60, warm.trials.get(0).totalTestsExecuted());
			long enteredMethods = 0L;
			for (final ForkedJvmThroughputRunner.ForkResult f : warm.trials
					.get(0).forks) {
				assertEquals("jacocoagent.jar", f.verifiedAgentSource);
				assertEquals(0, f.unresolvedClasses);
				assertEquals(0L, f.cacheStockFallbacks);
				assertEquals(0L, f.cacheDiskInvalidations);
				assertEquals("Expected zero cache builds on warm measured fork",
						0L, f.cacheBuilds);
				assertEquals("Expected zero disk writes on warm measured fork",
						0L, f.cacheDiskWrites);
				assertTrue("Expected cacheDiskHits > 0 on every warm fork",
						f.cacheDiskHits > 0L);
				assertTrue("Expected cacheHits >= cacheDiskHits on warm fork",
						f.cacheHits >= f.cacheDiskHits);
				enteredMethods += f.totalEnteredMethods;
			}
			assertEquals(0.0, warm.meanSumCacheBuilds(), 0.0);
			assertEquals(0.0, warm.meanSumCacheDiskWrites(), 0.0);
			assertEquals(0.0, warm.meanSumCacheDiskInvalidations(), 0.0);
			assertTrue(warm.meanSumCacheDiskHits() > 0.0);
			assertTrue(warm.toCsvLine().startsWith("TIA_SPI | warm | 2 |"));

			if (entryProbes) {
				assertTrue("Expected entered methods > 0 when entryProbes=true",
						enteredMethods > 0L);
			} else {
				assertEquals(0L, enteredMethods);
			}

			// Explicit --cache-dir must remain populated with .jpm files.
			final long jpmCount;
			try (Stream<Path> walk = Files.walk(explicitCacheDir)) {
				jpmCount = walk.filter(p -> Files.isRegularFile(p)
						&& p.toString().endsWith(".jpm")).count();
			}
			assertTrue("Expected persisted .jpm files in explicit cache dir",
					jpmCount > 0L);

			// Bit-for-bit per-test SHA-256 parity with STOCK_JACOCO.
			final Map<String, String> stockDigests = stock.trials.get(0)
					.mergedEvidenceDigests();
			final Map<String, String> warmDigests = warm.trials.get(0)
					.mergedEvidenceDigests();
			assertEquals(60, stockDigests.size());
			assertEquals(
					"Warm disk-cache TIA_SPI evidence must match STOCK_JACOCO bit-for-bit",
					stockDigests, warmDigests);
		} finally {
			deleteRecursively(explicitCacheDir.toFile());
		}
	}

	@Test
	public void disk_cache_cold_persists_mappings_and_matches_stock_parity_with_entry_probes()
			throws Exception {
		final ForkedJvmThroughputRunner.RunSpec stockSpec = new ForkedJvmThroughputRunner.RunSpec(
				"verify-disk-cold-entry",
				ForkedJvmWorker.BenchmarkMode.STOCK_JACOCO, 2, 4, 32, 1, 8, 250,
				0L, 0, 1, true, true, true, "256m", null);
		final ForkedJvmThroughputRunner.ConfigSummary stock = ForkedJvmThroughputRunner
				.runConfiguration(stockSpec);

		final ForkedJvmThroughputRunner.RunSpec coldSpec = new ForkedJvmThroughputRunner.RunSpec(
				"verify-disk-cold-entry", ForkedJvmWorker.BenchmarkMode.TIA_SPI,
				2, 4, 32, 1, 8, 250, 0L, 0, 1, true, true, true, "256m", null,
				ForkedJvmThroughputRunner.DiskCacheMode.COLD, null);
		final ForkedJvmThroughputRunner.ConfigSummary cold = ForkedJvmThroughputRunner
				.runConfiguration(coldSpec);

		assertEquals(1, cold.trials.size());
		assertEquals(60, cold.trials.get(0).totalTestsExecuted());
		long totalDiskWrites = 0L;
		long totalEnteredMethods = 0L;
		for (final ForkedJvmThroughputRunner.ForkResult f : cold.trials
				.get(0).forks) {
			assertEquals("jacocoagent.jar", f.verifiedAgentSource);
			assertEquals(0, f.unresolvedClasses);
			assertEquals(0L, f.cacheStockFallbacks);
			assertEquals(0L, f.cacheDiskInvalidations);
			totalDiskWrites += f.cacheDiskWrites;
			totalEnteredMethods += f.totalEnteredMethods;
		}
		assertTrue("Expected cacheDiskWrites > 0 across cold-cache forks",
				totalDiskWrites > 0L);
		assertTrue("Expected entered methods > 0 when entryProbes=true",
				totalEnteredMethods > 0L);
		assertTrue(cold.meanSumCacheDiskWrites() > 0.0);
		assertEquals(0.0, cold.meanSumCacheDiskInvalidations(), 0.0);
		assertTrue(cold.toCsvLine().startsWith("TIA_SPI | cold | 2 |"));

		final Map<String, String> stockDigests = stock.trials.get(0)
				.mergedEvidenceDigests();
		final Map<String, String> coldDigests = cold.trials.get(0)
				.mergedEvidenceDigests();
		assertEquals(60, stockDigests.size());
		assertEquals(
				"Cold disk-cache TIA_SPI evidence must match STOCK_JACOCO bit-for-bit",
				stockDigests, coldDigests);
	}

	@Test
	public void shared_heavy_startup_is_measured_separately_across_forks()
			throws Exception {
		verifySharedHeavyStartup(false);
	}

	@Test
	public void shared_heavy_startup_is_measured_separately_across_forks_with_entry_probes()
			throws Exception {
		verifySharedHeavyStartup(true);
	}

	private static void verifySharedHeavyStartup(final boolean entryProbes)
			throws Exception {
		final ForkedJvmThroughputRunner.RunSpec startupSpec = new ForkedJvmThroughputRunner.RunSpec(
				entryProbes ? "verify-startup-entry" : "verify-startup",
				ForkedJvmWorker.BenchmarkMode.TIA_SPI, 2, 0, 24, 1, 8, 500,
				120L, 0, 1, entryProbes, false, entryProbes, "256m", null);
		final ForkedJvmThroughputRunner.ConfigSummary summary = ForkedJvmThroughputRunner
				.runConfiguration(startupSpec);
		assertEquals(0, summary.trials.get(0).totalTestsExecuted());
		assertEquals(2, summary.trials.get(0).forks.size());
		for (final ForkedJvmThroughputRunner.ForkResult f : summary.trials
				.get(0).forks) {
			assertEquals("jacocoagent.jar", f.verifiedAgentSource);
			assertTrue("Expected positive CPU startup time",
					f.sharedStartupCpuNanos > 0L);
			assertTrue("Expected external wait >= 100 ms",
					f.sharedStartupWaitNanos >= 100000000L);
			assertTrue("Expected initialized shared beans > 0",
					f.sharedStartupBeans > 0);
			assertTrue("Expected shared startup resolved classes > 0",
					f.sharedStartupResolvedClasses > 0);
		}
		assertTrue("Cumulative startup across 2 forks must exceed max fork",
				summary.meanSumForkSharedStartupTotalMs() > summary
						.meanMaxForkSharedStartupTotalMs() * 1.5);
	}

	@Test
	public void partitions_suites_evenly_and_validates_specs() {
		final List<List<Integer>> p4 = ForkedJvmThroughputRunner
				.partitionSuites(16, 4);
		assertEquals(4, p4.size());
		for (int i = 0; i < 4; i++) {
			assertEquals(4, p4.get(i).size());
		}

		final List<List<Integer>> p8 = ForkedJvmThroughputRunner
				.partitionSuites(16, 8);
		assertEquals(8, p8.size());
		for (int i = 0; i < 8; i++) {
			assertEquals(2, p8.get(i).size());
		}

		for (final ForkedJvmThroughputRunner.SuitePreset preset : ForkedJvmThroughputRunner.SuitePreset
				.values()) {
			assertEquals(preset, ForkedJvmThroughputRunner.SuitePreset
					.fromCliName(preset.cliName));
		}

		for (final ForkedJvmThroughputRunner.DiskCacheMode mode : ForkedJvmThroughputRunner.DiskCacheMode
				.values()) {
			assertEquals(mode, ForkedJvmThroughputRunner.DiskCacheMode
					.fromCliName(mode.cliName));
			assertEquals(mode, ForkedJvmThroughputRunner.DiskCacheMode
					.fromCliName(mode.name()));
		}
		assertEquals(
				Arrays.asList(ForkedJvmThroughputRunner.DiskCacheMode.NONE,
						ForkedJvmThroughputRunner.DiskCacheMode.COLD,
						ForkedJvmThroughputRunner.DiskCacheMode.WARM),
				ForkedJvmThroughputRunner
						.parseDiskCacheModes("none, cold, warm, cold"));
		try {
			ForkedJvmThroughputRunner.DiskCacheMode.fromCliName("unknown");
			fail("Expected IllegalArgumentException for unknown disk cache mode");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
		try {
			ForkedJvmThroughputRunner.parseDiskCacheModes("   ");
			fail("Expected IllegalArgumentException for empty disk cache modes");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
		try {
			ForkedJvmThroughputRunner.parseDiskCacheModes("none,");
			fail("Expected IllegalArgumentException for trailing comma in disk cache modes");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
		try {
			new ForkedJvmThroughputRunner.RunSpec("invalid-disk-null",
					ForkedJvmWorker.BenchmarkMode.TIA_SPI, 1, 4, 16, 1, 8, 0,
					0L, 0, 1, false, false, false, "256m", null, null, null)
					.validate();
			fail("Expected IllegalArgumentException for null diskCacheMode");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
		try {
			new ForkedJvmThroughputRunner.RunSpec("invalid-disk-dir",
					ForkedJvmWorker.BenchmarkMode.TIA_SPI, 1, 4, 16, 1, 8, 0,
					0L, 0, 1, false, false, false, "256m", null,
					ForkedJvmThroughputRunner.DiskCacheMode.COLD,
					new File("/tmp/unused").toPath()).validate();
			fail("Expected IllegalArgumentException for diskCacheDir on COLD");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
		try {
			new ForkedJvmThroughputRunner.RunSpec("invalid-disk-dir-none",
					ForkedJvmWorker.BenchmarkMode.TIA_SPI, 1, 4, 16, 1, 8, 0,
					0L, 0, 1, false, false, false, "256m", null,
					ForkedJvmThroughputRunner.DiskCacheMode.NONE,
					new File("/tmp/unused").toPath()).validate();
			fail("Expected IllegalArgumentException for diskCacheDir on NONE");
		} catch (final IllegalArgumentException expected) {
			// expected
		}

		final String filteredCp = ForkedJvmThroughputRunner.buildChildClasspath(
				"/a/org.jacoco.agent.rt/target/classes" + File.pathSeparator
						+ "/b/benchmarks.jar",
				new File("/tmp/jacocoagent.jar"),
				new File("/tmp/synthetic-sut.jar"),
				ForkedJvmWorker.BenchmarkMode.TIA_SPI);
		assertTrue(filteredCp.startsWith("/tmp/jacocoagent.jar"
				+ File.pathSeparator + "/tmp/synthetic-sut.jar"));
		assertFalse(filteredCp.contains("org.jacoco.agent.rt"));

		assertInvalidSpec(0, 4, 16, 1, 8, 0, 0L, 0, 1);
		assertInvalidSpec(1, 17, 16, 1, 8, 0, 0L, 0, 1);
		assertInvalidSpec(1, 4, 0, 1, 8, 0, 0L, 0, 1);
		assertInvalidSpec(1, 4, 16, 0, 8, 0, 0L, 0, 1);
		assertInvalidSpec(1, 4, 16, 1, 0, 0, 0L, 0, 1);
		assertInvalidSpec(1, 4, 16, 1, 8, -1, 0L, 0, 1);
		assertInvalidSpec(1, 4, 16, 1, 8, 0, -1L, 0, 1);
		assertInvalidSpec(1, 4, 16, 1, 8, 0, 0L, -1, 1);
		assertInvalidSpec(1, 4, 16, 1, 8, 0, 0L, 0, 0);

		final SharedContextBootstrap.ContextState localCtx = SharedContextBootstrap
				.initialize(new WorkloadModule[0], 10, 0L);
		assertTrue(localCtx.totalStartupNanos() >= localCtx.cpuInitNanos);
		assertTrue(localCtx.schemaRegistry.tableCount() >= 32);
		assertTrue(localCtx.ledger.reserve(Integer.MIN_VALUE, 1) >= 0);
		assertTrue(localCtx.ledger.restock(Integer.MIN_VALUE, 1) >= 0);
		final int shard = localCtx.router.selectShard(Integer.MIN_VALUE, 5, 16);
		assertTrue(shard >= 0 && shard < 16);
	}

	private static void assertInvalidSpec(final int forkCount,
			final int suiteClassCount, final int moduleCount,
			final int workUnits, final int modulesPerTest,
			final int startupCpuUnits, final long startupWaitMs,
			final int warmupTrials, final int measuredTrials) {
		final ForkedJvmThroughputRunner.RunSpec spec = new ForkedJvmThroughputRunner.RunSpec(
				"invalid", ForkedJvmWorker.BenchmarkMode.TIA_SPI, forkCount,
				suiteClassCount, moduleCount, workUnits, modulesPerTest,
				startupCpuUnits, startupWaitMs, warmupTrials, measuredTrials,
				false, false, false, "256m", null);
		try {
			spec.validate();
			fail("Expected IllegalArgumentException");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
	}

	private static void deleteRecursively(final File file) {
		if (file == null || !file.exists()) {
			return;
		}
		final File[] children = file.listFiles();
		if (children != null) {
			for (int i = 0; i < children.length; i++) {
				deleteRecursively(children[i]);
			}
		}
		file.delete();
	}

}
