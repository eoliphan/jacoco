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

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

import org.jacoco.agent.AgentJar;

/**
 * Reproducible end-to-end forked-JVM throughput benchmark harness comparing
 * {@link ForkedJvmWorker.BenchmarkMode#BASELINE} (no JaCoCo/TIA),
 * {@link ForkedJvmWorker.BenchmarkMode#STOCK_JACOCO} (packaged
 * {@code jacocoagent.jar} + {@code .exec} + stock {@code Analyzer}), and
 * {@link ForkedJvmWorker.BenchmarkMode#TIA_SPI} (packaged
 * {@code jacocoagent.jar} + fused TIA SPI + {@code ProbeMappingCache}) across
 * fork counts (default {@code 1, 2, 4, 8}) and representative JUnit 5 suites
 * with separately measured shared heavy startup costs.
 *
 * <p>
 * Designed for direct reproducibility so downstream issue #54 can repeat the
 * exact measurement matrix with {@code --entry-probes=true}.
 * </p>
 */
public final class ForkedJvmThroughputRunner {

	/**
	 * Two-tailed Student-t critical values at 95% confidence for df = 1..30
	 * (fallback 1.960 for df > 30).
	 */
	private static final double[] T_CRIT_95 = new double[] { Double.NaN, 12.706,
			4.303, 3.182, 2.776, 2.571, 2.447, 2.365, 2.306, 2.262, 2.228,
			2.201, 2.179, 2.160, 2.145, 2.131, 2.120, 2.110, 2.101, 2.093,
			2.086, 2.080, 2.074, 2.069, 2.064, 2.060, 2.056, 2.052, 2.048,
			2.045, 2.042 };

	/**
	 * Two-tailed Student-t critical values at 99.9% confidence for df = 1..30
	 * (fallback 3.291 for df > 30).
	 */
	private static final double[] T_CRIT_999 = new double[] { Double.NaN,
			636.619, 31.599, 12.924, 8.610, 6.869, 5.959, 5.408, 5.041, 4.781,
			4.587, 4.437, 4.318, 4.221, 4.140, 4.073, 4.015, 3.965, 3.922,
			3.883, 3.850, 3.819, 3.792, 3.768, 3.745, 3.725, 3.707, 3.690,
			3.674, 3.659, 3.646 };

	private ForkedJvmThroughputRunner() {
	}

	/**
	 * Named workload presets covering isolated startup measurement and three
	 * representative JUnit 5 suites with varying shared startup cost.
	 */
	public enum SuitePreset {

		STARTUP_NONE("startup-none", 0, 512, 1, 24, 0, 0L,
				"Isolated JVM + agent + 512-class instrumentation boot (0 tests, no shared startup)"),

		STARTUP_MEDIUM("startup-medium", 0, 512, 1, 24, 250000, 400L,
				"Isolated moderate Spring/DB shared startup per fork (0 tests, ~500-700 ms/fork)"),

		STARTUP_HEAVY("startup-heavy", 0, 512, 1, 24, 500000, 1300L,
				"Isolated heavy Spring/Testcontainers shared startup per fork (0 tests, ~1,500-1,800 ms/fork)"),

		UNIT_FAST("unit-fast", ForkedBenchmarkSuites.SUITE_CLASS_COUNT, 512,
				150, 24, 0, 0L,
				"Fast unit/slice JUnit 5 suite (240 tests, 0 ms shared startup)"),

		SERVICE_MEDIUM("service-medium",
				ForkedBenchmarkSuites.SUITE_CLASS_COUNT, 512, 150, 24, 250000,
				400L,
				"Moderate service JUnit 5 suite (240 tests, ~500-700 ms shared startup/fork)"),

		INTEGRATION_HEAVY("integration-heavy",
				ForkedBenchmarkSuites.SUITE_CLASS_COUNT, 512, 150, 24, 500000,
				1300L,
				"Heavy integration JUnit 5 suite (240 tests, ~1,500-1,800 ms shared startup/fork)");

		public final String cliName;
		public final int suiteClassCount;
		public final int moduleCount;
		public final int workUnits;
		public final int modulesPerTest;
		public final int startupCpuUnits;
		public final long startupWaitMs;
		public final String description;

		SuitePreset(final String cliName, final int suiteClassCount,
				final int moduleCount, final int workUnits,
				final int modulesPerTest, final int startupCpuUnits,
				final long startupWaitMs, final String description) {
			this.cliName = cliName;
			this.suiteClassCount = suiteClassCount;
			this.moduleCount = moduleCount;
			this.workUnits = workUnits;
			this.modulesPerTest = modulesPerTest;
			this.startupCpuUnits = startupCpuUnits;
			this.startupWaitMs = startupWaitMs;
			this.description = description;
		}

		public static SuitePreset fromCliName(final String name) {
			for (final SuitePreset preset : values()) {
				if (preset.cliName.equalsIgnoreCase(name)
						|| preset.name().equalsIgnoreCase(name)) {
					return preset;
				}
			}
			throw new IllegalArgumentException("Unknown suite preset: " + name);
		}

	}

	/**
	 * Executes a single benchmark configuration (one suite profile, one mode,
	 * one fork count) across {@code warmupTrials + measuredTrials} trials and
	 * returns aggregated statistics.
	 *
	 * @param spec
	 *            execution specification
	 * @return aggregated benchmark result
	 * @throws Exception
	 *             if any forked JVM fails
	 */
	public static ConfigSummary runConfiguration(final RunSpec spec)
			throws Exception {
		spec.validate();
		final Path workDir = Files.createTempDirectory("jacoco-forked-bench-");
		final File agentJar = new File(workDir.toFile(), "jacocoagent.jar");
		final File sutJar = new File(workDir.toFile(), "synthetic-sut.jar");
		try {
			AgentJar.extractTo(agentJar);
			final SyntheticServiceJarBuilder.BuildSummary sutSummary = SyntheticServiceJarBuilder
					.buildJar(sutJar, spec.moduleCount);
			return runConfigurationWithArtifacts(spec, workDir, agentJar,
					sutSummary);
		} finally {
			deleteRecursively(workDir.toFile());
		}
	}

	static ConfigSummary runConfigurationWithArtifacts(final RunSpec spec,
			final Path workDir, final File agentJar,
			final SyntheticServiceJarBuilder.BuildSummary sutSummary)
			throws Exception {
		spec.validate();
		for (int w = 0; w < spec.warmupTrials; w++) {
			executeSingleTrial(spec, workDir, agentJar, sutSummary.jarFile,
					"warmup-" + w);
		}
		final List<TrialResult> measured = new ArrayList<TrialResult>(
				spec.measuredTrials);
		for (int t = 0; t < spec.measuredTrials; t++) {
			measured.add(executeSingleTrial(spec, workDir, agentJar,
					sutSummary.jarFile, "trial-" + t));
		}
		return new ConfigSummary(spec, sutSummary.classCount,
				sutSummary.totalBytes, measured);
	}

	private static TrialResult executeSingleTrial(final RunSpec spec,
			final Path workDir, final File agentJar, final File sutJar,
			final String trialTag) throws Exception {
		final List<List<Integer>> partitions = partitionSuites(
				spec.suiteClassCount, spec.forkCount);
		final String javaBin = resolveJavaBinary(spec.javaHome);
		final String parentClasspath = System.getProperty("java.class.path");
		final String childClasspath = buildChildClasspath(parentClasspath,
				agentJar, sutJar, spec.mode);

		final ExecutorService pool = Executors
				.newFixedThreadPool(spec.forkCount);
		final List<Callable<ForkResult>> tasks = new ArrayList<Callable<ForkResult>>(
				spec.forkCount);
		for (int f = 0; f < spec.forkCount; f++) {
			final int forkIndex = f;
			final List<Integer> forkSuites = partitions.get(f);
			final File reportFile = new File(workDir.toFile(),
					spec.suiteName + "-" + spec.mode.name() + "-f"
							+ spec.forkCount + "-" + trialTag + "-fork"
							+ forkIndex + ".properties");
			tasks.add(new Callable<ForkResult>() {
				public ForkResult call() throws Exception {
					return launchFork(javaBin, childClasspath, agentJar, spec,
							forkIndex, forkSuites, reportFile, trialTag);
				}
			});
		}

		final long trialStartNs = System.nanoTime();
		final List<ForkResult> forkResults = new ArrayList<ForkResult>(
				spec.forkCount);
		try {
			final List<Future<ForkResult>> futures = pool.invokeAll(tasks);
			for (int i = 0; i < futures.size(); i++) {
				forkResults.add(futures.get(i).get());
			}
		} finally {
			pool.shutdownNow();
		}
		final long trialWallNanos = System.nanoTime() - trialStartNs;
		return new TrialResult(trialWallNanos, forkResults);
	}

	private static ForkResult launchFork(final String javaBin,
			final String childClasspath, final File agentJar,
			final RunSpec spec, final int forkIndex,
			final List<Integer> forkSuites, final File reportFile,
			final String trialTag) throws Exception {
		final List<String> cmd = new ArrayList<String>();
		cmd.add(javaBin);
		if (spec.xmx != null && !spec.xmx.isEmpty()) {
			cmd.add("-Xmx" + spec.xmx);
		}
		if (spec.verifyAll) {
			cmd.add("-Xverify:all");
		}
		if (spec.mode == ForkedJvmWorker.BenchmarkMode.TIA_SPI
				|| spec.mode == ForkedJvmWorker.BenchmarkMode.STOCK_JACOCO) {
			final String sessionId = spec.mode.name().toLowerCase(Locale.ROOT)
					+ "-f" + spec.forkCount + "-" + forkIndex + "-" + trialTag;
			cmd.add("-javaagent:" + agentJar.getAbsolutePath()
					+ "=output=none,dumponexit=false,sessionid=" + sessionId
					+ ",includes=" + ForkedJvmWorker.APP_AGENT_INCLUDES
					+ ",entryprobes=" + spec.entryProbes);
		}
		cmd.add("-cp");
		cmd.add(childClasspath);
		cmd.add(ForkedJvmWorker.class.getName());
		cmd.add("--mode=" + spec.mode.name());
		cmd.add("--run-id=" + spec.suiteName + "-" + trialTag);
		cmd.add("--fork-index=" + forkIndex);
		cmd.add("--suite-indices=" + joinInts(forkSuites));
		cmd.add("--module-count=" + spec.moduleCount);
		cmd.add("--work-units=" + spec.workUnits);
		cmd.add("--modules-per-test=" + spec.modulesPerTest);
		cmd.add("--startup-cpu-units=" + spec.startupCpuUnits);
		cmd.add("--startup-wait-ms=" + spec.startupWaitMs);
		cmd.add("--entry-probes=" + spec.entryProbes);
		cmd.add("--emit-evidence-digest=" + spec.emitEvidenceDigest);
		if (spec.mode != ForkedJvmWorker.BenchmarkMode.BASELINE) {
			cmd.add("--expected-agent-jar=" + agentJar.getAbsolutePath());
		}
		cmd.add("--report-file=" + reportFile.getAbsolutePath());

		final ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.redirectErrorStream(true);
		final long forkStartNs = System.nanoTime();
		final Process process = pb.start();
		final StringBuilder output = new StringBuilder();
		final int exit;
		try {
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(process.getInputStream(),
							StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					output.append(line).append('\n');
				}
			}
			exit = process.waitFor();
		} finally {
			if (process.isAlive()) {
				process.destroyForcibly();
			}
		}
		final long forkWallNanos = System.nanoTime() - forkStartNs;
		if (exit != 0) {
			throw new IllegalStateException("Forked worker exited with code "
					+ exit + " (mode=" + spec.mode + ", fork=" + forkIndex
					+ "):\n" + output);
		}
		if (!reportFile.isFile()) {
			throw new IllegalStateException("Forked worker produced no report "
					+ reportFile + ":\n" + output);
		}
		final Properties props = new Properties();
		try (InputStream in = new BufferedInputStream(
				new FileInputStream(reportFile))) {
			props.load(in);
		}
		return ForkResult.fromProperties(forkWallNanos, props);
	}

	static List<List<Integer>> partitionSuites(final int suiteClassCount,
			final int forkCount) {
		final List<List<Integer>> partitions = new ArrayList<List<Integer>>(
				forkCount);
		for (int f = 0; f < forkCount; f++) {
			partitions.add(new ArrayList<Integer>());
		}
		for (int s = 0; s < suiteClassCount; s++) {
			partitions.get(s % forkCount).add(Integer.valueOf(s));
		}
		return partitions;
	}

	static String buildChildClasspath(final String parentClasspath,
			final File agentJar, final File sutJar,
			final ForkedJvmWorker.BenchmarkMode mode) {
		final String sep = File.pathSeparator;
		final StringBuilder cp = new StringBuilder();
		// When running with jacocoagent.jar, place the extracted shaded agent
		// JAR FIRST and exclude any unshaded org.jacoco.agent.rt classpath
		// entries so RT/TiaRT and all SPI types resolve strictly from the
		// packaged shaded agent JAR (both under Maven Surefire and when invoked
		// from benchmarks.jar).
		if (mode != ForkedJvmWorker.BenchmarkMode.BASELINE) {
			cp.append(agentJar.getAbsolutePath()).append(sep);
		}
		cp.append(sutJar.getAbsolutePath());
		for (final String entry : parentClasspath.split(Pattern.quote(sep))) {
			if (entry.isEmpty()) {
				continue;
			}
			if (mode != ForkedJvmWorker.BenchmarkMode.BASELINE
					&& entry.contains("org.jacoco.agent.rt")) {
				continue;
			}
			cp.append(sep).append(entry);
		}
		return cp.toString();
	}

	private static String resolveJavaBinary(final String javaHomeOverride) {
		final String home = (javaHomeOverride != null
				&& !javaHomeOverride.isEmpty()) ? javaHomeOverride
						: System.getProperty("java.home");
		return new File(home, "bin/java").getAbsolutePath();
	}

	private static String joinInts(final List<Integer> values) {
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < values.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(values.get(i).intValue());
		}
		return sb.toString();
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

	static double tCritical95(final int sampleCount) {
		if (sampleCount <= 1) {
			return Double.NaN;
		}
		final int df = sampleCount - 1;
		return df < T_CRIT_95.length ? T_CRIT_95[df] : 1.960;
	}

	static double tCritical999(final int sampleCount) {
		if (sampleCount <= 1) {
			return Double.NaN;
		}
		final int df = sampleCount - 1;
		return df < T_CRIT_999.length ? T_CRIT_999[df] : 3.291;
	}

	/**
	 * Command-line entry point for reproducible forked-JVM throughput
	 * measurements.
	 *
	 * @param args
	 *            CLI flags: {@code --suites=unit-fast,service-medium,...},
	 *            {@code --modes=BASELINE,STOCK_JACOCO,TIA_SPI},
	 *            {@code --forks=1,2,4,8}, {@code --warmup-trials=1},
	 *            {@code --trials=5}, {@code --entry-probes=false|true},
	 *            {@code --xmx=512m}, {@code --java-home=...}, {@code --matrix}
	 * @throws Exception
	 *             if any benchmark run fails
	 */
	public static void main(final String[] args) throws Exception {
		List<SuitePreset> suites = new ArrayList<SuitePreset>(
				Arrays.asList(SuitePreset.UNIT_FAST, SuitePreset.SERVICE_MEDIUM,
						SuitePreset.INTEGRATION_HEAVY));
		List<ForkedJvmWorker.BenchmarkMode> modes = new ArrayList<ForkedJvmWorker.BenchmarkMode>(
				Arrays.asList(ForkedJvmWorker.BenchmarkMode.BASELINE,
						ForkedJvmWorker.BenchmarkMode.STOCK_JACOCO,
						ForkedJvmWorker.BenchmarkMode.TIA_SPI));
		List<Integer> forkCounts = new ArrayList<Integer>(
				Arrays.asList(Integer.valueOf(1), Integer.valueOf(2),
						Integer.valueOf(4), Integer.valueOf(8)));
		int warmupTrials = 1;
		int measuredTrials = 5;
		boolean entryProbes = false;
		String xmx = "512m";
		String javaHome = null;

		for (int i = 0; i < args.length; i++) {
			final String arg = args[i];
			if ("--matrix".equals(arg)) {
				suites = new ArrayList<SuitePreset>(Arrays.asList(
						SuitePreset.STARTUP_NONE, SuitePreset.STARTUP_MEDIUM,
						SuitePreset.STARTUP_HEAVY, SuitePreset.UNIT_FAST,
						SuitePreset.SERVICE_MEDIUM,
						SuitePreset.INTEGRATION_HEAVY));
			} else if (arg.startsWith("--suites=")) {
				suites = new ArrayList<SuitePreset>();
				for (final String part : arg.substring("--suites=".length())
						.split(",")) {
					suites.add(SuitePreset.fromCliName(part.trim()));
				}
			} else if (arg.startsWith("--modes=")) {
				modes = new ArrayList<ForkedJvmWorker.BenchmarkMode>();
				for (final String part : arg.substring("--modes=".length())
						.split(",")) {
					modes.add(ForkedJvmWorker.BenchmarkMode
							.valueOf(part.trim().toUpperCase(Locale.ROOT)));
				}
			} else if (arg.startsWith("--forks=")) {
				forkCounts = new ArrayList<Integer>();
				for (final String part : arg.substring("--forks=".length())
						.split(",")) {
					forkCounts.add(Integer.valueOf(part.trim()));
				}
			} else if (arg.startsWith("--warmup-trials=")) {
				warmupTrials = Integer
						.parseInt(arg.substring("--warmup-trials=".length()));
			} else if (arg.startsWith("--trials=")) {
				measuredTrials = Integer
						.parseInt(arg.substring("--trials=".length()));
			} else if (arg.startsWith("--entry-probes=")) {
				entryProbes = Boolean.parseBoolean(
						arg.substring("--entry-probes=".length()));
			} else if (arg.startsWith("--xmx=")) {
				xmx = arg.substring("--xmx=".length());
			} else if (arg.startsWith("--java-home=")) {
				javaHome = arg.substring("--java-home=".length());
			} else {
				throw new IllegalArgumentException(
						"Unknown CLI argument: " + arg);
			}
		}

		final Path workDir = Files.createTempDirectory("jacoco-forked-matrix-");
		final File agentJar = new File(workDir.toFile(), "jacocoagent.jar");
		final File sutJar = new File(workDir.toFile(), "synthetic-sut.jar");
		try {
			AgentJar.extractTo(agentJar);
			int moduleCount = 512;
			for (int s = 0; s < suites.size(); s++) {
				if (suites.get(s).moduleCount > moduleCount) {
					moduleCount = suites.get(s).moduleCount;
				}
			}
			final SyntheticServiceJarBuilder.BuildSummary sutSummary = SyntheticServiceJarBuilder
					.buildJar(sutJar, moduleCount);

			System.out.printf(Locale.ROOT,
					"=== Forked-JVM End-to-End Throughput Benchmark ===%n"
							+ "JVM: %s (%s) | CPUs: %d | entryProbes=%s | warmup=%d | trials=%d | Xmx=%s%n"
							+ "Synthetic SUT: %d classes, %,d B (%.1f B/class)%n%n",
					System.getProperty("java.runtime.version"),
					System.getProperty("java.vm.name"),
					Integer.valueOf(Runtime.getRuntime().availableProcessors()),
					Boolean.valueOf(entryProbes), Integer.valueOf(warmupTrials),
					Integer.valueOf(measuredTrials), xmx,
					Integer.valueOf(sutSummary.classCount),
					Long.valueOf(sutSummary.totalBytes),
					Double.valueOf(sutSummary.meanBytesPerClass()));

			for (int s = 0; s < suites.size(); s++) {
				final SuitePreset preset = suites.get(s);
				System.out.printf(Locale.ROOT, ">>> Suite: %s (%s)%n",
						preset.cliName, preset.description);
				System.out.println(
						"mode | forks | wallMs_mean | wallMs_ci95 | wallMs_ci999 | wallMs_sd | tests_per_s | boot_maxMs | load_maxMs | startup_maxMs | startup_sumMs | startup_cpuMs | startup_waitMs | startup_drainMs | exec_maxMs | cov_maxMs | cov_sumMs | alloc_sumMiB | gc_sumMs | cache_builds | cache_hits");

				final Map<String, ConfigSummary> suiteResults = new LinkedHashMap<String, ConfigSummary>();
				for (int f = 0; f < forkCounts.size(); f++) {
					final int forks = forkCounts.get(f).intValue();
					for (int m = 0; m < modes.size(); m++) {
						final ForkedJvmWorker.BenchmarkMode mode = modes.get(m);
						final RunSpec spec = new RunSpec(preset.cliName, mode,
								forks, preset.suiteClassCount,
								preset.moduleCount, preset.workUnits,
								preset.modulesPerTest, preset.startupCpuUnits,
								preset.startupWaitMs, warmupTrials,
								measuredTrials, entryProbes, false, false, xmx,
								javaHome);
						final ConfigSummary summary = runConfigurationWithArtifacts(
								spec, workDir, agentJar, sutSummary);
						suiteResults.put(mode.name() + ":" + forks, summary);
						System.out.println(summary.toCsvLine());
						System.out.flush();
					}
				}
				printSuiteComparison(preset, forkCounts, suiteResults);
				System.out.println();
			}
		} finally {
			deleteRecursively(workDir.toFile());
		}
	}

	private static void printSuiteComparison(final SuitePreset preset,
			final List<Integer> forkCounts,
			final Map<String, ConfigSummary> suiteResults) {
		System.out.printf(Locale.ROOT,
				"--- Summary comparison (%s, %d tests) ---%n", preset.cliName,
				Integer.valueOf(preset.suiteClassCount
						* ForkedBenchmarkSuites.TESTS_PER_SUITE_CLASS));
		for (int f = 0; f < forkCounts.size(); f++) {
			final int forks = forkCounts.get(f).intValue();
			final ConfigSummary base = suiteResults.get("BASELINE:" + forks);
			final ConfigSummary stock = suiteResults
					.get("STOCK_JACOCO:" + forks);
			final ConfigSummary tia = suiteResults.get("TIA_SPI:" + forks);
			final ConfigSummary tia1 = suiteResults.get("TIA_SPI:1");
			if (base != null && stock != null && tia != null) {
				final double tiaVsBasePct = 100.0
						* (tia.meanWallMs() - base.meanWallMs())
						/ base.meanWallMs();
				final double stockVsBasePct = 100.0
						* (stock.meanWallMs() - base.meanWallMs())
						/ base.meanWallMs();
				final double tiaVsStockSpeedup = stock.meanWallMs()
						/ tia.meanWallMs();
				final double forkScaling = tia1 != null
						? tia1.meanWallMs() / tia.meanWallMs()
						: Double.NaN;
				final double startupSharePct = 100.0
						* tia.meanMaxForkSharedStartupTotalMs()
						/ tia.meanWallMs();
				System.out.printf(Locale.ROOT,
						"  forks=%d: BASE=%.1fms | STOCK=%.1fms (%+.1f%% vs base) | TIA=%.1fms (%+.1f%% vs base, %.2fx vs stock, %.2fx vs 1-fork, startup=%.1f%% wall / %.1fms sum)%n",
						Integer.valueOf(forks),
						Double.valueOf(base.meanWallMs()),
						Double.valueOf(stock.meanWallMs()),
						Double.valueOf(stockVsBasePct),
						Double.valueOf(tia.meanWallMs()),
						Double.valueOf(tiaVsBasePct),
						Double.valueOf(tiaVsStockSpeedup),
						Double.valueOf(forkScaling),
						Double.valueOf(startupSharePct),
						Double.valueOf(tia.meanSumForkSharedStartupTotalMs()));
			}
		}
	}

	/**
	 * Immutable specification for one benchmark configuration.
	 */
	public static final class RunSpec {

		public final String suiteName;
		public final ForkedJvmWorker.BenchmarkMode mode;
		public final int forkCount;
		public final int suiteClassCount;
		public final int moduleCount;
		public final int workUnits;
		public final int modulesPerTest;
		public final int startupCpuUnits;
		public final long startupWaitMs;
		public final int warmupTrials;
		public final int measuredTrials;
		public final boolean entryProbes;
		public final boolean emitEvidenceDigest;
		public final boolean verifyAll;
		public final String xmx;
		public final String javaHome;

		public RunSpec(final String suiteName,
				final ForkedJvmWorker.BenchmarkMode mode, final int forkCount,
				final int suiteClassCount, final int moduleCount,
				final int workUnits, final int modulesPerTest,
				final int startupCpuUnits, final long startupWaitMs,
				final int warmupTrials, final int measuredTrials,
				final boolean entryProbes, final boolean emitEvidenceDigest,
				final boolean verifyAll, final String xmx,
				final String javaHome) {
			this.suiteName = suiteName;
			this.mode = mode;
			this.forkCount = forkCount;
			this.suiteClassCount = suiteClassCount;
			this.moduleCount = moduleCount;
			this.workUnits = workUnits;
			this.modulesPerTest = modulesPerTest;
			this.startupCpuUnits = startupCpuUnits;
			this.startupWaitMs = startupWaitMs;
			this.warmupTrials = warmupTrials;
			this.measuredTrials = measuredTrials;
			this.entryProbes = entryProbes;
			this.emitEvidenceDigest = emitEvidenceDigest;
			this.verifyAll = verifyAll;
			this.xmx = xmx;
			this.javaHome = javaHome;
		}

		void validate() {
			if (suiteName == null || suiteName.isEmpty()) {
				throw new IllegalArgumentException(
						"suiteName must not be empty");
			}
			if (mode == null) {
				throw new IllegalArgumentException("mode must not be null");
			}
			if (forkCount <= 0) {
				throw new IllegalArgumentException(
						"forkCount must be positive: " + forkCount);
			}
			if (suiteClassCount < 0
					|| suiteClassCount > ForkedBenchmarkSuites.SUITE_CLASS_COUNT) {
				throw new IllegalArgumentException(
						"suiteClassCount must be in [0, "
								+ ForkedBenchmarkSuites.SUITE_CLASS_COUNT
								+ "]: " + suiteClassCount);
			}
			if (moduleCount <= 0) {
				throw new IllegalArgumentException(
						"moduleCount must be positive: " + moduleCount);
			}
			if (workUnits <= 0) {
				throw new IllegalArgumentException(
						"workUnits must be positive: " + workUnits);
			}
			if (modulesPerTest <= 0) {
				throw new IllegalArgumentException(
						"modulesPerTest must be positive: " + modulesPerTest);
			}
			if (startupCpuUnits < 0) {
				throw new IllegalArgumentException(
						"startupCpuUnits must be non-negative: "
								+ startupCpuUnits);
			}
			if (startupWaitMs < 0L) {
				throw new IllegalArgumentException(
						"startupWaitMs must be non-negative: " + startupWaitMs);
			}
			if (warmupTrials < 0) {
				throw new IllegalArgumentException(
						"warmupTrials must be non-negative: " + warmupTrials);
			}
			if (measuredTrials <= 0) {
				throw new IllegalArgumentException(
						"measuredTrials must be positive: " + measuredTrials);
			}
		}

	}

	/**
	 * Metrics reported by one forked child JVM.
	 */
	public static final class ForkResult {

		public final int forkIndex;
		public final String verifiedAgentSource;
		public final long forkWallNanos;
		public final long mainEntryUptimeMs;
		public final long classLoadNanos;
		public final long sharedStartupCpuNanos;
		public final long sharedStartupWaitNanos;
		public final long sharedStartupDrainNanos;
		public final int sharedStartupBeans;
		public final int sharedStartupResolvedClasses;
		public final long suiteTotalNanos;
		public final long testExecNanos;
		public final long coverageNanos;
		public final long junitOverheadNanos;
		public final long childMainNanos;
		public final int testsExecuted;
		public final int testsFailed;
		public final int completeInvocations;
		public final int resolvedClassEvidence;
		public final int unresolvedClasses;
		public final long totalHitMethods;
		public final long totalHitLines;
		public final long totalEnteredMethods;
		public final long cacheBuilds;
		public final long cacheHits;
		public final long cacheStockFallbacks;
		public final long totalExecBytes;
		public final long totalAllocatedBytes;
		public final long gcCount;
		public final long gcTimeMs;
		public final Map<String, String> evidenceDigestByTest;

		private ForkResult(final int forkIndex,
				final String verifiedAgentSource, final long forkWallNanos,
				final long mainEntryUptimeMs, final long classLoadNanos,
				final long sharedStartupCpuNanos,
				final long sharedStartupWaitNanos,
				final long sharedStartupDrainNanos,
				final int sharedStartupBeans,
				final int sharedStartupResolvedClasses,
				final long suiteTotalNanos, final long testExecNanos,
				final long coverageNanos, final long junitOverheadNanos,
				final long childMainNanos, final int testsExecuted,
				final int testsFailed, final int completeInvocations,
				final int resolvedClassEvidence, final int unresolvedClasses,
				final long totalHitMethods, final long totalHitLines,
				final long totalEnteredMethods, final long cacheBuilds,
				final long cacheHits, final long cacheStockFallbacks,
				final long totalExecBytes, final long totalAllocatedBytes,
				final long gcCount, final long gcTimeMs,
				final Map<String, String> evidenceDigestByTest) {
			this.forkIndex = forkIndex;
			this.verifiedAgentSource = verifiedAgentSource;
			this.forkWallNanos = forkWallNanos;
			this.mainEntryUptimeMs = mainEntryUptimeMs;
			this.classLoadNanos = classLoadNanos;
			this.sharedStartupCpuNanos = sharedStartupCpuNanos;
			this.sharedStartupWaitNanos = sharedStartupWaitNanos;
			this.sharedStartupDrainNanos = sharedStartupDrainNanos;
			this.sharedStartupBeans = sharedStartupBeans;
			this.sharedStartupResolvedClasses = sharedStartupResolvedClasses;
			this.suiteTotalNanos = suiteTotalNanos;
			this.testExecNanos = testExecNanos;
			this.coverageNanos = coverageNanos;
			this.junitOverheadNanos = junitOverheadNanos;
			this.childMainNanos = childMainNanos;
			this.testsExecuted = testsExecuted;
			this.testsFailed = testsFailed;
			this.completeInvocations = completeInvocations;
			this.resolvedClassEvidence = resolvedClassEvidence;
			this.unresolvedClasses = unresolvedClasses;
			this.totalHitMethods = totalHitMethods;
			this.totalHitLines = totalHitLines;
			this.totalEnteredMethods = totalEnteredMethods;
			this.cacheBuilds = cacheBuilds;
			this.cacheHits = cacheHits;
			this.cacheStockFallbacks = cacheStockFallbacks;
			this.totalExecBytes = totalExecBytes;
			this.totalAllocatedBytes = totalAllocatedBytes;
			this.gcCount = gcCount;
			this.gcTimeMs = gcTimeMs;
			this.evidenceDigestByTest = Collections
					.unmodifiableMap(evidenceDigestByTest);
		}

		public long sharedStartupTotalNanos() {
			return sharedStartupCpuNanos + sharedStartupWaitNanos
					+ sharedStartupDrainNanos;
		}

		static ForkResult fromProperties(final long forkWallNanos,
				final Properties p) {
			final int digestCount = Integer
					.parseInt(p.getProperty("evidenceDigestCount", "0"));
			final Map<String, String> digests = new TreeMap<String, String>();
			for (int i = 0; i < digestCount; i++) {
				final String id = p.getProperty("evidence." + i + ".id");
				final String digest = p
						.getProperty("evidence." + i + ".digest");
				if (id == null || digest == null) {
					throw new IllegalStateException(
							"Missing evidence digest entry at index " + i);
				}
				digests.put(id, digest);
			}
			return new ForkResult(Integer.parseInt(p.getProperty("forkIndex")),
					p.getProperty("verifiedAgentSource"), forkWallNanos,
					Long.parseLong(p.getProperty("mainEntryUptimeMs")),
					Long.parseLong(p.getProperty("classLoadNanos")),
					Long.parseLong(p.getProperty("sharedStartupCpuNanos")),
					Long.parseLong(p.getProperty("sharedStartupWaitNanos")),
					Long.parseLong(p.getProperty("sharedStartupDrainNanos")),
					Integer.parseInt(p.getProperty("sharedStartupBeans")),
					Integer.parseInt(
							p.getProperty("sharedStartupResolvedClasses")),
					Long.parseLong(p.getProperty("suiteTotalNanos")),
					Long.parseLong(p.getProperty("testExecNanos")),
					Long.parseLong(p.getProperty("coverageNanos")),
					Long.parseLong(p.getProperty("junitOverheadNanos")),
					Long.parseLong(p.getProperty("childMainNanos")),
					Integer.parseInt(p.getProperty("testsExecuted")),
					Integer.parseInt(p.getProperty("testsFailed")),
					Integer.parseInt(p.getProperty("completeInvocations")),
					Integer.parseInt(p.getProperty("resolvedClassEvidence")),
					Integer.parseInt(p.getProperty("unresolvedClasses")),
					Long.parseLong(p.getProperty("totalHitMethods")),
					Long.parseLong(p.getProperty("totalHitLines")),
					Long.parseLong(p.getProperty("totalEnteredMethods", "0")),
					Long.parseLong(p.getProperty("cacheBuilds")),
					Long.parseLong(p.getProperty("cacheHits")),
					Long.parseLong(p.getProperty("cacheStockFallbacks")),
					Long.parseLong(p.getProperty("totalExecBytes")),
					Long.parseLong(p.getProperty("totalAllocatedBytes")),
					Long.parseLong(p.getProperty("gcCount")),
					Long.parseLong(p.getProperty("gcTimeMs")), digests);
		}

	}

	/**
	 * Result of one multi-fork trial.
	 */
	public static final class TrialResult {

		public final long wallNanos;
		public final List<ForkResult> forks;

		TrialResult(final long wallNanos, final List<ForkResult> forks) {
			this.wallNanos = wallNanos;
			this.forks = Collections.unmodifiableList(forks);
		}

		public double wallMs() {
			return wallNanos / 1000000.0;
		}

		public int totalTestsExecuted() {
			int sum = 0;
			for (int i = 0; i < forks.size(); i++) {
				sum += forks.get(i).testsExecuted;
			}
			return sum;
		}

		public double throughputTestsPerSecond() {
			final int tests = totalTestsExecuted();
			if (tests == 0 || wallNanos <= 0L) {
				return 0.0;
			}
			return tests / (wallNanos / 1000000000.0);
		}

		public Map<String, String> mergedEvidenceDigests() {
			final Map<String, String> merged = new TreeMap<String, String>();
			for (int i = 0; i < forks.size(); i++) {
				merged.putAll(forks.get(i).evidenceDigestByTest);
			}
			return merged;
		}

	}

	/**
	 * Aggregated statistics across all measured trials for one configuration.
	 */
	public static final class ConfigSummary {

		public final RunSpec spec;
		public final int syntheticClassCount;
		public final long syntheticBytecodeBytes;
		public final List<TrialResult> trials;

		ConfigSummary(final RunSpec spec, final int syntheticClassCount,
				final long syntheticBytecodeBytes,
				final List<TrialResult> trials) {
			this.spec = spec;
			this.syntheticClassCount = syntheticClassCount;
			this.syntheticBytecodeBytes = syntheticBytecodeBytes;
			this.trials = Collections.unmodifiableList(trials);
		}

		public double meanWallMs() {
			double sum = 0.0;
			for (int i = 0; i < trials.size(); i++) {
				sum += trials.get(i).wallMs();
			}
			return sum / trials.size();
		}

		public double stddevWallMs() {
			if (trials.size() <= 1) {
				return 0.0;
			}
			final double mean = meanWallMs();
			double sq = 0.0;
			for (int i = 0; i < trials.size(); i++) {
				final double d = trials.get(i).wallMs() - mean;
				sq += d * d;
			}
			return Math.sqrt(sq / (trials.size() - 1));
		}

		public double ci95WallMs() {
			if (trials.size() <= 1) {
				return 0.0;
			}
			return tCritical95(trials.size()) * stddevWallMs()
					/ Math.sqrt(trials.size());
		}

		public double ci999WallMs() {
			if (trials.size() <= 1) {
				return 0.0;
			}
			return tCritical999(trials.size()) * stddevWallMs()
					/ Math.sqrt(trials.size());
		}

		public double meanThroughputTestsPerSec() {
			final int tests = trials.get(0).totalTestsExecuted();
			final double wallMs = meanWallMs();
			if (tests == 0 || wallMs <= 0.0) {
				return 0.0;
			}
			return tests / (wallMs / 1000.0);
		}

		public double meanMaxForkBootMs() {
			double sum = 0.0;
			for (int i = 0; i < trials.size(); i++) {
				long max = 0L;
				for (final ForkResult f : trials.get(i).forks) {
					if (f.mainEntryUptimeMs > max) {
						max = f.mainEntryUptimeMs;
					}
				}
				sum += max;
			}
			return sum / trials.size();
		}

		public double meanMaxForkClassLoadMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.classLoadNanos;
				}
			}) / 1000000.0;
		}

		public double meanMaxForkSharedStartupTotalMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.sharedStartupTotalNanos();
				}
			}) / 1000000.0;
		}

		public double meanSumForkSharedStartupTotalMs() {
			return meanSumNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.sharedStartupTotalNanos();
				}
			}) / 1000000.0;
		}

		public double meanMaxForkSharedStartupCpuMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.sharedStartupCpuNanos;
				}
			}) / 1000000.0;
		}

		public double meanMaxForkSharedStartupWaitMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.sharedStartupWaitNanos;
				}
			}) / 1000000.0;
		}

		public double meanMaxForkSharedStartupDrainMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.sharedStartupDrainNanos;
				}
			}) / 1000000.0;
		}

		public double meanMaxForkTestExecMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.testExecNanos;
				}
			}) / 1000000.0;
		}

		public double meanMaxForkCoverageMs() {
			return meanMaxNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.coverageNanos;
				}
			}) / 1000000.0;
		}

		public double meanSumForkCoverageMs() {
			return meanSumNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.coverageNanos;
				}
			}) / 1000000.0;
		}

		public double meanSumAllocatedMiB() {
			return meanSumNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return Math.max(0L, f.totalAllocatedBytes);
				}
			}) / (1024.0 * 1024.0);
		}

		public double meanSumGcMs() {
			return meanSumNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.gcTimeMs;
				}
			});
		}

		public double meanSumCacheBuilds() {
			return meanSumNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.cacheBuilds;
				}
			});
		}

		public double meanSumCacheHits() {
			return meanSumNanos(new ForkMetric() {
				public long value(final ForkResult f) {
					return f.cacheHits;
				}
			});
		}

		private double meanMaxNanos(final ForkMetric metric) {
			double sum = 0.0;
			for (int i = 0; i < trials.size(); i++) {
				long max = 0L;
				for (final ForkResult f : trials.get(i).forks) {
					final long v = metric.value(f);
					if (v > max) {
						max = v;
					}
				}
				sum += max;
			}
			return sum / trials.size();
		}

		private double meanSumNanos(final ForkMetric metric) {
			double sum = 0.0;
			for (int i = 0; i < trials.size(); i++) {
				long trialSum = 0L;
				for (final ForkResult f : trials.get(i).forks) {
					trialSum += metric.value(f);
				}
				sum += trialSum;
			}
			return sum / trials.size();
		}

		String toCsvLine() {
			return String.format(Locale.ROOT,
					"%s | %d | %.2f | %.2f | %.2f | %.2f | %.2f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %.1f | %.2f | %.1f | %.0f | %.0f",
					spec.mode.name(), Integer.valueOf(spec.forkCount),
					Double.valueOf(meanWallMs()), Double.valueOf(ci95WallMs()),
					Double.valueOf(ci999WallMs()),
					Double.valueOf(stddevWallMs()),
					Double.valueOf(meanThroughputTestsPerSec()),
					Double.valueOf(meanMaxForkBootMs()),
					Double.valueOf(meanMaxForkClassLoadMs()),
					Double.valueOf(meanMaxForkSharedStartupTotalMs()),
					Double.valueOf(meanSumForkSharedStartupTotalMs()),
					Double.valueOf(meanMaxForkSharedStartupCpuMs()),
					Double.valueOf(meanMaxForkSharedStartupWaitMs()),
					Double.valueOf(meanMaxForkSharedStartupDrainMs()),
					Double.valueOf(meanMaxForkTestExecMs()),
					Double.valueOf(meanMaxForkCoverageMs()),
					Double.valueOf(meanSumForkCoverageMs()),
					Double.valueOf(meanSumAllocatedMiB()),
					Double.valueOf(meanSumGcMs()),
					Double.valueOf(meanSumCacheBuilds()),
					Double.valueOf(meanSumCacheHits()));
		}

	}

	private interface ForkMetric {
		long value(ForkResult fork);
	}

}
