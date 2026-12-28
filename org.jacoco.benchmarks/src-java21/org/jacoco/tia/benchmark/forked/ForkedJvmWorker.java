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

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.launcher.EngineFilter.includeEngines;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

import org.jacoco.agent.rt.IAgent;
import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.RT;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaRT;
import org.jacoco.tia.CacheStats;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.ClassIdentity;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.InvocationEvidence;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ScopeTarget;
import org.jacoco.tia.ScopedEvidence;
import org.jacoco.tia.TiaEvidenceCollector;
import org.jacoco.tia.benchmark.forked.app.SharedContextBootstrap;
import org.jacoco.tia.benchmark.forked.app.WorkloadModule;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Worker entry point executed inside each forked child JVM by
 * {@link ForkedJvmThroughputRunner}.
 *
 * <p>
 * Measures and writes isolated phase timings (JVM boot, SUT classloading and
 * agent instrumentation, shared heavy startup CPU and external wait, shared
 * startup evidence drain, JUnit 5 pure test execution, per-test coverage
 * collection and analysis, and JUnit platform overhead), thread allocations, GC
 * activity, and per-test evidence integrity/parity digests.
 * </p>
 */
public final class ForkedJvmWorker {

	static final String APP_VM_PREFIX = "org/jacoco/tia/benchmark/forked/app/";

	static final String APP_AGENT_INCLUDES = "org.jacoco.tia.benchmark.forked.app.*";

	private ForkedJvmWorker() {
	}

	public static void main(final String[] args) throws Exception {
		final long mainEntryUptimeMs = ManagementFactory.getRuntimeMXBean()
				.getUptime();
		final long mainEntryNs = System.nanoTime();

		final WorkerConfig config = WorkerConfig.parse(args);
		final ClassLoader classLoader = ForkedJvmWorker.class.getClassLoader();
		final ClassBytesProvider classBytesProvider = ClassBytesProvider
				.fromClassLoader(classLoader);
		final Predicate<String> appFilter = new Predicate<String>() {
			public boolean test(final String vmClassName) {
				return vmClassName != null
						&& vmClassName.startsWith(APP_VM_PREFIX);
			}
		};

		String verifiedAgentSource = "none";
		if (config.mode == BenchmarkMode.TIA_SPI) {
			verifiedAgentSource = verifyAgentCodeSource(TiaRT.class,
					config.expectedAgentJar);
			if (!TiaRT.isAvailable()) {
				throw new AssertionError(
						"TiaRT.isAvailable() returned false in TIA_SPI mode");
			}
			final String expectedPolicy = config.entryProbes ? "SELECTIVE"
					: "NONE";
			final String actualPolicy = TiaRT.getAgent().getEntryProbePolicy()
					.name();
			if (!expectedPolicy.equals(actualPolicy)) {
				throw new AssertionError(
						"Entry probe policy mismatch: expected="
								+ expectedPolicy + ", actual=" + actualPolicy);
			}
		} else if (config.mode == BenchmarkMode.STOCK_JACOCO) {
			verifiedAgentSource = verifyAgentCodeSource(RT.class,
					config.expectedAgentJar);
			if (RT.getAgent() == null) {
				throw new AssertionError(
						"RT.getAgent() returned null in STOCK_JACOCO mode");
			}
		}

		// Phase 1: Load & instantiate all SUT workload modules (triggers real
		// jacocoagent.jar bytecode instrumentation in STOCK_JACOCO and
		// TIA_SPI).
		final long classLoadStartNs = System.nanoTime();
		final WorkloadModule[] modules = loadWorkloadModules(classLoader,
				config.moduleCount);
		final long classLoadNanos = System.nanoTime() - classLoadStartNs;

		// Phase 2: Shared heavy startup (simulated Spring/DI/schema init +
		// external DB/container readiness wait).
		final SharedContextBootstrap.ContextState contextState = SharedContextBootstrap
				.initialize(modules, config.startupCpuUnits,
						config.startupWaitMs);

		final ProbeMappingCache cache = config.mode == BenchmarkMode.TIA_SPI
				? (config.cacheDir != null
						? new ProbeMappingCache(config.cacheDir.toPath())
						: new ProbeMappingCache())
				: null;
		final JUnit5TiaAdapterWrapper tiaWrapper;
		final StockJacocoTestExecutionListener stockListener;

		// Phase 2b: Shared startup evidence collection / drain before tests.
		final long sharedDrainStartNs = System.nanoTime();
		int sharedStartupResolvedClasses = 0;
		ScopedEvidence sharedStartupEvidence = null;
		if (config.mode == BenchmarkMode.TIA_SPI) {
			final ITiaAgent tiaAgent = TiaRT.getAgent();
			final TiaEvidenceCollector collector = new TiaEvidenceCollector(
					cache, classBytesProvider, FilterPolicy.TIA_SAFE,
					appFilter);
			if (config.startupCpuUnits > 0) {
				sharedStartupEvidence = collector.collectSharedEvidence(
						tiaAgent, config.runId,
						"shared-startup-fork-" + config.forkIndex,
						ScopeTarget.jvm("fork-" + config.forkIndex), true);
				if (!sharedStartupEvidence.isComplete()
						|| !sharedStartupEvidence.unresolvedClasses()
								.isEmpty()) {
					throw new AssertionError(
							"Shared startup evidence was not COMPLETE: "
									+ sharedStartupEvidence.completeness()
									+ ", unresolved=" + sharedStartupEvidence
											.unresolvedClasses().size());
				}
				sharedStartupResolvedClasses = sharedStartupEvidence
						.classEvidence().size();
			} else {
				collector.drainBeforeAttempt(tiaAgent, config.runId, true);
			}
			tiaWrapper = new JUnit5TiaAdapterWrapper(config.runId, cache,
					classBytesProvider, appFilter);
			stockListener = null;
		} else if (config.mode == BenchmarkMode.STOCK_JACOCO) {
			final IAgent stockAgent = RT.getAgent();
			stockListener = new StockJacocoTestExecutionListener(stockAgent,
					classBytesProvider, appFilter);
			if (config.startupCpuUnits > 0) {
				sharedStartupResolvedClasses = stockListener
						.collectAndAnalyzeSharedStartup();
			} else {
				stockListener.drainWithoutAnalysis();
			}
			tiaWrapper = null;
		} else {
			tiaWrapper = null;
			stockListener = null;
		}
		final long sharedDrainNanos = System.nanoTime() - sharedDrainStartNs;
		if (sharedStartupEvidence != null) {
			for (final ClassEvidence ce : sharedStartupEvidence.classEvidence()
					.values()) {
				if (ce.entryEvidenceAvailable() != config.entryProbes) {
					throw new AssertionError(
							"Shared ClassEvidence.entryEvidenceAvailable mismatch for "
									+ ce.className() + ": expected="
									+ config.entryProbes + ", actual="
									+ ce.entryEvidenceAvailable());
				}
				if (!config.entryProbes && !ce.enteredMethods().isEmpty()) {
					throw new AssertionError(
							"Unexpected shared enteredMethods when entryProbes=false for "
									+ ce.className());
				}
			}
		}

		// Phase 3: Execute assigned JUnit 5 suite classes.
		ForkedBenchmarkSuites.configure(config.workUnits,
				config.modulesPerTest);
		final TimingListener timingListener;
		if (config.mode == BenchmarkMode.TIA_SPI) {
			timingListener = new TimingListener(tiaWrapper.adapter);
		} else if (config.mode == BenchmarkMode.STOCK_JACOCO) {
			timingListener = new TimingListener(stockListener);
		} else {
			timingListener = new TimingListener(null);
		}

		final long suiteStartNs = System.nanoTime();
		if (!config.suiteIndices.isEmpty()) {
			final DiscoverySelector[] selectors = new DiscoverySelector[config.suiteIndices
					.size()];
			for (int i = 0; i < config.suiteIndices.size(); i++) {
				selectors[i] = selectClass(ForkedBenchmarkSuites
						.suiteClass(config.suiteIndices.get(i).intValue()));
			}
			final LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder
					.request().filters(includeEngines("junit-jupiter"))
					.selectors(selectors).build();
			final Launcher launcher = LauncherFactory.create();
			launcher.registerTestExecutionListeners(timingListener);
			launcher.execute(request);
		}
		final long suiteTotalNanos = System.nanoTime() - suiteStartNs;

		if (timingListener.testsFailed > 0) {
			throw new AssertionError("Fork " + config.forkIndex + " had "
					+ timingListener.testsFailed + " failed JUnit 5 tests");
		}
		final int expectedTests = config.suiteIndices.size()
				* ForkedBenchmarkSuites.TESTS_PER_SUITE_CLASS;
		if (timingListener.testsExecuted != expectedTests) {
			throw new AssertionError("Fork " + config.forkIndex + " expected "
					+ expectedTests + " tests, executed "
					+ timingListener.testsExecuted);
		}

		// Collect verification metrics, evidence digest, allocations, and GC.
		int completeInvocations = 0;
		int resolvedClassEvidence = 0;
		int unresolvedClasses = 0;
		long totalHitMethods = 0L;
		long totalHitLines = 0L;
		long totalEnteredMethods = 0L;
		long cacheBuilds = 0L;
		long cacheHits = 0L;
		long cacheStockFallbacks = 0L;
		long cacheDiskHits = 0L;
		long cacheDiskWrites = 0L;
		long cacheDiskInvalidations = 0L;
		long totalExecBytes = 0L;
		final Map<String, String> evidenceDigestByTest = new TreeMap<String, String>();

		if (config.mode == BenchmarkMode.TIA_SPI) {
			final Map<String, InvocationEvidence> invMap = tiaWrapper.adapter
					.getInvocationEvidence();
			for (final InvocationEvidence inv : invMap.values()) {
				if (inv.isComplete() && inv
						.completeness() == TiaEvidenceCompleteness.COMPLETE) {
					completeInvocations++;
				}
				unresolvedClasses += inv.unresolvedClasses().size();
				final Map<ClassIdentity, ClassEvidence> byClass = inv
						.unionClassEvidence();
				resolvedClassEvidence += byClass.size();
				final Map<String, StockJacocoTestExecutionListener.ClassHitSummary> normalized = config.emitEvidenceDigest
						? new TreeMap<String, StockJacocoTestExecutionListener.ClassHitSummary>()
						: null;
				for (final ClassEvidence ce : byClass.values()) {
					if (ce.entryEvidenceAvailable() != config.entryProbes) {
						throw new AssertionError(
								"ClassEvidence.entryEvidenceAvailable mismatch for "
										+ ce.className() + ": expected="
										+ config.entryProbes + ", actual="
										+ ce.entryEvidenceAvailable());
					}
					if (!config.entryProbes && !ce.enteredMethods().isEmpty()) {
						throw new AssertionError(
								"Unexpected enteredMethods when entryProbes=false for "
										+ ce.className());
					}
					totalHitMethods += ce.hitMethods().size();
					totalHitLines += ce.hitLines().size();
					totalEnteredMethods += ce.enteredMethods().size();
					if (normalized != null) {
						final Set<MethodId> sortedMethods = new TreeSet<MethodId>(
								new StockJacocoTestExecutionListener.MethodIdComparator());
						sortedMethods.addAll(ce.hitMethods());
						final Set<Integer> sortedLines = new TreeSet<Integer>(
								ce.hitLines());
						normalized.put(ce.classIdentity().className(),
								new StockJacocoTestExecutionListener.ClassHitSummary(
										ce.classIdentity().className(),
										sortedMethods, sortedLines));
					}
				}
				if (normalized != null) {
					evidenceDigestByTest.put(inv.invocationId(),
							digestPerTestEvidence(normalized));
				}
			}
			final CacheStats stats = cache.stats();
			cacheBuilds = stats.builds();
			cacheHits = stats.hits();
			cacheStockFallbacks = stats.stockFallbacks();
			cacheDiskHits = stats.diskHits();
			cacheDiskWrites = stats.diskWrites();
			cacheDiskInvalidations = stats.diskInvalidations();
			if (unresolvedClasses > 0 || cacheStockFallbacks > 0L
					|| cacheDiskInvalidations > 0L) {
				throw new AssertionError("TIA_SPI had unresolvedClasses="
						+ unresolvedClasses + ", stockFallbacks="
						+ cacheStockFallbacks + ", diskInvalidations="
						+ cacheDiskInvalidations);
			}
			if (completeInvocations != expectedTests) {
				throw new AssertionError("TIA_SPI expected " + expectedTests
						+ " COMPLETE invocations, got " + completeInvocations);
			}
		} else if (config.mode == BenchmarkMode.STOCK_JACOCO) {
			final Map<String, Map<String, StockJacocoTestExecutionListener.ClassHitSummary>> invMap = stockListener
					.getEvidenceByInvocation();
			completeInvocations = invMap.size();
			resolvedClassEvidence = stockListener
					.getResolvedClassEvidenceCount();
			unresolvedClasses = stockListener.getUnresolvedClassCount();
			totalHitMethods = stockListener.getTotalHitMethods();
			totalHitLines = stockListener.getTotalHitLines();
			totalExecBytes = stockListener.getTotalExecBytes();
			if (unresolvedClasses > 0) {
				throw new AssertionError("STOCK_JACOCO had unresolvedClasses="
						+ unresolvedClasses);
			}
			if (config.emitEvidenceDigest) {
				for (final Map.Entry<String, Map<String, StockJacocoTestExecutionListener.ClassHitSummary>> entry : invMap
						.entrySet()) {
					evidenceDigestByTest.put(entry.getKey(),
							digestPerTestEvidence(entry.getValue()));
				}
			}
		}

		final long totalAllocatedBytes = collectTotalAllocatedBytes();
		final long[] gcStats = collectGcStats();
		final long childTotalNanos = System.nanoTime() - mainEntryNs;
		final long junitOverheadNanos = Math.max(0L, suiteTotalNanos
				- timingListener.testExecNanos - timingListener.coverageNanos);

		final Properties report = new Properties();
		report.setProperty("forkIndex", Integer.toString(config.forkIndex));
		report.setProperty("mode", config.mode.name());
		report.setProperty("verifiedAgentSource", verifiedAgentSource);
		report.setProperty("mainEntryUptimeMs",
				Long.toString(mainEntryUptimeMs));
		report.setProperty("classLoadNanos", Long.toString(classLoadNanos));
		report.setProperty("sharedStartupCpuNanos",
				Long.toString(contextState.cpuInitNanos));
		report.setProperty("sharedStartupWaitNanos",
				Long.toString(contextState.externalWaitNanos));
		report.setProperty("sharedStartupDrainNanos",
				Long.toString(sharedDrainNanos));
		report.setProperty("sharedStartupBeans",
				Integer.toString(contextState.beansInitialized));
		report.setProperty("sharedStartupResolvedClasses",
				Integer.toString(sharedStartupResolvedClasses));
		report.setProperty("suiteTotalNanos", Long.toString(suiteTotalNanos));
		report.setProperty("testExecNanos",
				Long.toString(timingListener.testExecNanos));
		report.setProperty("coverageNanos",
				Long.toString(timingListener.coverageNanos));
		report.setProperty("junitOverheadNanos",
				Long.toString(junitOverheadNanos));
		report.setProperty("childMainNanos", Long.toString(childTotalNanos));
		report.setProperty("testsExecuted",
				Integer.toString(timingListener.testsExecuted));
		report.setProperty("testsFailed",
				Integer.toString(timingListener.testsFailed));
		report.setProperty("completeInvocations",
				Integer.toString(completeInvocations));
		report.setProperty("resolvedClassEvidence",
				Integer.toString(resolvedClassEvidence));
		report.setProperty("unresolvedClasses",
				Integer.toString(unresolvedClasses));
		report.setProperty("totalHitMethods", Long.toString(totalHitMethods));
		report.setProperty("totalHitLines", Long.toString(totalHitLines));
		report.setProperty("totalEnteredMethods",
				Long.toString(totalEnteredMethods));
		report.setProperty("cacheBuilds", Long.toString(cacheBuilds));
		report.setProperty("cacheHits", Long.toString(cacheHits));
		report.setProperty("cacheStockFallbacks",
				Long.toString(cacheStockFallbacks));
		report.setProperty("cacheDiskHits", Long.toString(cacheDiskHits));
		report.setProperty("cacheDiskWrites", Long.toString(cacheDiskWrites));
		report.setProperty("cacheDiskInvalidations",
				Long.toString(cacheDiskInvalidations));
		report.setProperty("totalExecBytes", Long.toString(totalExecBytes));
		report.setProperty("totalAllocatedBytes",
				Long.toString(totalAllocatedBytes));
		report.setProperty("gcCount", Long.toString(gcStats[0]));
		report.setProperty("gcTimeMs", Long.toString(gcStats[1]));
		if (config.emitEvidenceDigest) {
			report.setProperty("evidenceDigestCount",
					Integer.toString(evidenceDigestByTest.size()));
			int idx = 0;
			for (final Map.Entry<String, String> e : evidenceDigestByTest
					.entrySet()) {
				report.setProperty("evidence." + idx + ".id", e.getKey());
				report.setProperty("evidence." + idx + ".digest", e.getValue());
				idx++;
			}
		}

		final File parentDir = config.reportFile.getParentFile();
		if (parentDir != null && !parentDir.exists()) {
			parentDir.mkdirs();
		}
		try (OutputStream out = new BufferedOutputStream(
				new FileOutputStream(config.reportFile))) {
			report.store(out, "ForkedJvmWorker report");
		}
		System.out.printf(Locale.ROOT,
				"WORKER_OK fork=%d mode=%s tests=%d mainMs=%.1f%n",
				Integer.valueOf(config.forkIndex), config.mode.name(),
				Integer.valueOf(timingListener.testsExecuted),
				Double.valueOf(childTotalNanos / 1000000.0));
	}

	private static String verifyAgentCodeSource(final Class<?> agentClass,
			final File expectedAgentJar)
			throws IOException, URISyntaxException {
		final CodeSource cs = agentClass.getProtectionDomain().getCodeSource();
		if (cs == null || cs.getLocation() == null) {
			throw new AssertionError(
					agentClass.getName() + " has null CodeSource");
		}
		final File actual = new File(cs.getLocation().toURI())
				.getCanonicalFile();
		if (expectedAgentJar != null) {
			final File expected = expectedAgentJar.getCanonicalFile();
			if (!expected.equals(actual)) {
				throw new AssertionError(agentClass.getName()
						+ " loaded from unexpected location: expected="
						+ expected + ", actual=" + actual);
			}
		}
		return actual.getName();
	}

	private static WorkloadModule[] loadWorkloadModules(
			final ClassLoader classLoader, final int moduleCount)
			throws Exception {
		final WorkloadModule[] modules = new WorkloadModule[moduleCount];
		for (int i = 0; i < moduleCount; i++) {
			final String className = SyntheticServiceJarBuilder
					.moduleClassName(i);
			final Class<?> clazz = Class.forName(className, true, classLoader);
			modules[i] = (WorkloadModule) clazz.getDeclaredConstructor()
					.newInstance();
		}
		return modules;
	}

	private static long collectTotalAllocatedBytes() {
		final ThreadMXBean mxBean = ManagementFactory.getThreadMXBean();
		if (!(mxBean instanceof com.sun.management.ThreadMXBean)) {
			return -1L;
		}
		final com.sun.management.ThreadMXBean sunBean = (com.sun.management.ThreadMXBean) mxBean;
		if (!sunBean.isThreadAllocatedMemorySupported()) {
			return -1L;
		}
		final long[] ids = sunBean.getAllThreadIds();
		final long[] bytes = sunBean.getThreadAllocatedBytes(ids);
		long total = 0L;
		for (int i = 0; i < bytes.length; i++) {
			if (bytes[i] > 0L) {
				total += bytes[i];
			}
		}
		return total;
	}

	private static long[] collectGcStats() {
		long count = 0L;
		long timeMs = 0L;
		for (final GarbageCollectorMXBean bean : ManagementFactory
				.getGarbageCollectorMXBeans()) {
			final long c = bean.getCollectionCount();
			final long t = bean.getCollectionTime();
			if (c > 0L) {
				count += c;
			}
			if (t > 0L) {
				timeMs += t;
			}
		}
		return new long[] { count, timeMs };
	}

	private static String digestPerTestEvidence(
			final Map<String, StockJacocoTestExecutionListener.ClassHitSummary> byClass) {
		try {
			final MessageDigest md = MessageDigest.getInstance("SHA-256");
			final Map<String, StockJacocoTestExecutionListener.ClassHitSummary> sorted = new TreeMap<String, StockJacocoTestExecutionListener.ClassHitSummary>(
					byClass);
			for (final Map.Entry<String, StockJacocoTestExecutionListener.ClassHitSummary> e : sorted
					.entrySet()) {
				final StockJacocoTestExecutionListener.ClassHitSummary s = e
						.getValue();
				if (s.hitMethods.isEmpty() && s.hitLines.isEmpty()) {
					continue;
				}
				md.update(s.className.getBytes(StandardCharsets.UTF_8));
				md.update((byte) '|');
				for (final MethodId m : s.hitMethods) {
					md.update(m.name().getBytes(StandardCharsets.UTF_8));
					md.update(m.descriptor().getBytes(StandardCharsets.UTF_8));
					md.update((byte) ',');
				}
				md.update((byte) ';');
				for (final Integer line : s.hitLines) {
					md.update(line.toString().getBytes(StandardCharsets.UTF_8));
					md.update((byte) ',');
				}
				md.update((byte) '\n');
			}
			final byte[] hash = md.digest();
			final StringBuilder sb = new StringBuilder(hash.length * 2);
			for (int i = 0; i < hash.length; i++) {
				sb.append(
						String.format("%02x", Integer.valueOf(hash[i] & 0xFF)));
			}
			return sb.toString();
		} catch (final Exception e) {
			throw new IllegalStateException("Failed to digest test evidence",
					e);
		}
	}

	/**
	 * Execution mode for the forked-JVM throughput comparison.
	 */
	public enum BenchmarkMode {
		BASELINE, STOCK_JACOCO, TIA_SPI
	}

	private static final class JUnit5TiaAdapterWrapper {
		final org.jacoco.tia.junit5.JUnit5TiaAdapter adapter;

		JUnit5TiaAdapterWrapper(final String runId,
				final ProbeMappingCache cache,
				final ClassBytesProvider classBytesProvider,
				final Predicate<String> classNameFilter) {
			this.adapter = org.jacoco.tia.junit5.JUnit5TiaAdapter.builder()
					.testRunId(runId).cache(cache)
					.filterPolicy(FilterPolicy.TIA_SAFE)
					.classBytesProvider(classBytesProvider)
					.classNameFilter(classNameFilter).build();
		}
	}

	private static final class TimingListener implements TestExecutionListener {

		private final TestExecutionListener delegate;

		long testExecNanos;

		long coverageNanos;

		int testsExecuted;

		int testsFailed;

		private long currentTestStartNs;

		TimingListener(final TestExecutionListener delegate) {
			this.delegate = delegate;
		}

		@Override
		public void testPlanExecutionStarted(final TestPlan testPlan) {
			if (delegate != null) {
				delegate.testPlanExecutionStarted(testPlan);
			}
		}

		@Override
		public void testPlanExecutionFinished(final TestPlan testPlan) {
			if (delegate != null) {
				delegate.testPlanExecutionFinished(testPlan);
			}
		}

		@Override
		public void executionStarted(final TestIdentifier testIdentifier) {
			if (testIdentifier != null && testIdentifier.isTest()) {
				final long t0 = System.nanoTime();
				if (delegate != null) {
					delegate.executionStarted(testIdentifier);
				}
				final long t1 = System.nanoTime();
				coverageNanos += (t1 - t0);
				currentTestStartNs = t1;
			} else if (delegate != null) {
				delegate.executionStarted(testIdentifier);
			}
		}

		@Override
		public void executionFinished(final TestIdentifier testIdentifier,
				final TestExecutionResult testExecutionResult) {
			if (testIdentifier != null && testIdentifier.isTest()) {
				final long t2 = System.nanoTime();
				testExecNanos += (t2 - currentTestStartNs);
				testsExecuted++;
				if (testExecutionResult != null && testExecutionResult
						.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
					testsFailed++;
				}
				if (delegate != null) {
					delegate.executionFinished(testIdentifier,
							testExecutionResult);
				}
				final long t3 = System.nanoTime();
				coverageNanos += (t3 - t2);
			} else if (delegate != null) {
				delegate.executionFinished(testIdentifier, testExecutionResult);
			}
		}

	}

	private static final class WorkerConfig {

		final BenchmarkMode mode;
		final String runId;
		final int forkIndex;
		final List<Integer> suiteIndices;
		final int moduleCount;
		final int workUnits;
		final int modulesPerTest;
		final int startupCpuUnits;
		final long startupWaitMs;
		final boolean entryProbes;
		final boolean emitEvidenceDigest;
		final File expectedAgentJar;
		final File cacheDir;
		final File reportFile;

		private WorkerConfig(final BenchmarkMode mode, final String runId,
				final int forkIndex, final List<Integer> suiteIndices,
				final int moduleCount, final int workUnits,
				final int modulesPerTest, final int startupCpuUnits,
				final long startupWaitMs, final boolean entryProbes,
				final boolean emitEvidenceDigest, final File expectedAgentJar,
				final File cacheDir, final File reportFile) {
			this.mode = mode;
			this.runId = runId;
			this.forkIndex = forkIndex;
			this.suiteIndices = suiteIndices;
			this.moduleCount = moduleCount;
			this.workUnits = workUnits;
			this.modulesPerTest = modulesPerTest;
			this.startupCpuUnits = startupCpuUnits;
			this.startupWaitMs = startupWaitMs;
			this.entryProbes = entryProbes;
			this.emitEvidenceDigest = emitEvidenceDigest;
			this.expectedAgentJar = expectedAgentJar;
			this.cacheDir = cacheDir;
			this.reportFile = reportFile;
		}

		static WorkerConfig parse(final String[] args) {
			BenchmarkMode mode = BenchmarkMode.TIA_SPI;
			String runId = "forked-run";
			int forkIndex = 0;
			final List<Integer> suiteIndices = new ArrayList<Integer>();
			int moduleCount = 512;
			int workUnits = 10;
			int modulesPerTest = 12;
			int startupCpuUnits = 0;
			long startupWaitMs = 0L;
			boolean entryProbes = false;
			boolean emitEvidenceDigest = false;
			File expectedAgentJar = null;
			File cacheDir = null;
			File reportFile = null;

			for (int i = 0; i < args.length; i++) {
				final String arg = args[i];
				if (arg.startsWith("--mode=")) {
					mode = BenchmarkMode
							.valueOf(arg.substring("--mode=".length()));
				} else if (arg.startsWith("--run-id=")) {
					runId = arg.substring("--run-id=".length());
				} else if (arg.startsWith("--fork-index=")) {
					forkIndex = Integer
							.parseInt(arg.substring("--fork-index=".length()));
				} else if (arg.startsWith("--suite-indices=")) {
					final String raw = arg
							.substring("--suite-indices=".length());
					if (!raw.isEmpty()) {
						final String[] parts = raw.split(",");
						for (int p = 0; p < parts.length; p++) {
							final int idx = Integer.parseInt(parts[p].trim());
							if (idx < 0
									|| idx >= ForkedBenchmarkSuites.SUITE_CLASS_COUNT) {
								throw new IllegalArgumentException(
										"Suite index out of bounds: " + idx);
							}
							suiteIndices.add(Integer.valueOf(idx));
						}
					}
				} else if (arg.startsWith("--module-count=")) {
					moduleCount = Integer.parseInt(
							arg.substring("--module-count=".length()));
				} else if (arg.startsWith("--work-units=")) {
					workUnits = Integer
							.parseInt(arg.substring("--work-units=".length()));
				} else if (arg.startsWith("--modules-per-test=")) {
					modulesPerTest = Integer.parseInt(
							arg.substring("--modules-per-test=".length()));
				} else if (arg.startsWith("--startup-cpu-units=")) {
					startupCpuUnits = Integer.parseInt(
							arg.substring("--startup-cpu-units=".length()));
				} else if (arg.startsWith("--startup-wait-ms=")) {
					startupWaitMs = Long.parseLong(
							arg.substring("--startup-wait-ms=".length()));
				} else if (arg.startsWith("--entry-probes=")) {
					entryProbes = Boolean.parseBoolean(
							arg.substring("--entry-probes=".length()));
				} else if (arg.startsWith("--emit-evidence-digest=")) {
					emitEvidenceDigest = Boolean.parseBoolean(
							arg.substring("--emit-evidence-digest=".length()));
				} else if (arg.startsWith("--expected-agent-jar=")) {
					expectedAgentJar = new File(
							arg.substring("--expected-agent-jar=".length()));
				} else if (arg.startsWith("--cache-dir=")) {
					final String raw = arg.substring("--cache-dir=".length());
					cacheDir = raw.isEmpty() ? null : new File(raw);
				} else if (arg.startsWith("--report-file=")) {
					reportFile = new File(
							arg.substring("--report-file=".length()));
				} else {
					throw new IllegalArgumentException(
							"Unknown worker argument: " + arg);
				}
			}
			if (reportFile == null) {
				throw new IllegalArgumentException("--report-file is required");
			}
			return new WorkerConfig(mode, runId, forkIndex, suiteIndices,
					moduleCount, workUnits, modulesPerTest, startupCpuUnits,
					startupWaitMs, entryProbes, emitEvidenceDigest,
					expectedAgentJar, cacheDir, reportFile);
		}

	}

}
