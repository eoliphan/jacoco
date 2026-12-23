/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Eric Oliphant - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.core.analysis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jacoco.core.JaCoCo;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.runtime.IRuntime;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.SystemPropertiesRuntime;
import org.jacoco.core.test.TargetLoader;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Records exact stock {@link Analyzer} coverage counters for known probe
 * vectors, repeated-analysis independence, and class-name / probe-count
 * mismatch behavior using the public instrument, execute, and analyze path.
 */
public class AnalyzerPopulatedProbesTest {

	private static final String TARGET_INTERNAL_NAME = "org/jacoco/core/analysis/PopulatedProbeTarget";

	private static final String TARGET_CLASS_NAME = "org.jacoco.core.analysis.PopulatedProbeTarget";

	private static final String TARGET_LOCATION = "PopulatedProbeTarget.class";

	private static final int PROBE_COUNT = 6;

	private static final byte[] TARGET_BYTES = createTargetClassBytes();

	private static final long TARGET_CLASS_ID = CRC64.classId(TARGET_BYTES);

	private static final class ExpectedCounts {
		final int insnMissed;
		final int insnCovered;
		final int branchMissed;
		final int branchCovered;
		final int lineMissed;
		final int lineCovered;
		final int methodMissed;
		final int methodCovered;

		ExpectedCounts(final int insnMissed, final int insnCovered,
				final int branchMissed, final int branchCovered,
				final int lineMissed, final int lineCovered,
				final int methodMissed, final int methodCovered) {
			this.insnMissed = insnMissed;
			this.insnCovered = insnCovered;
			this.branchMissed = branchMissed;
			this.branchCovered = branchCovered;
			this.lineMissed = lineMissed;
			this.lineCovered = lineCovered;
			this.methodMissed = methodMissed;
			this.methodCovered = methodCovered;
		}
	}

	private static final ExpectedCounts INIT_MISSED = new ExpectedCounts(3, 0,
			0, 0, 1, 0, 1, 0);
	private static final ExpectedCounts INIT_COVERED = new ExpectedCounts(0, 3,
			0, 0, 0, 1, 0, 1);

	private static final ExpectedCounts BRANCH_MISSED = new ExpectedCounts(8, 0,
			2, 0, 3, 0, 1, 0);
	private static final ExpectedCounts BRANCH_PROBE1 = new ExpectedCounts(4, 4,
			1, 1, 1, 2, 0, 1);
	private static final ExpectedCounts BRANCH_PROBE2 = new ExpectedCounts(2, 6,
			1, 1, 1, 2, 0, 1);
	private static final ExpectedCounts BRANCH_FULL = new ExpectedCounts(0, 8,
			0, 2, 0, 3, 0, 1);

	private static final ExpectedCounts STEP_MISSED = new ExpectedCounts(8, 0,
			2, 0, 4, 0, 1, 0);
	private static final ExpectedCounts STEP_PROBE3 = new ExpectedCounts(4, 4,
			1, 1, 2, 2, 0, 1);
	private static final ExpectedCounts STEP_PROBE4 = new ExpectedCounts(2, 6,
			1, 1, 1, 3, 0, 1);
	private static final ExpectedCounts STEP_PROBE5 = new ExpectedCounts(6, 2,
			2, 0, 3, 1, 0, 1);
	private static final ExpectedCounts STEP_PROBES_3_5 = new ExpectedCounts(2,
			6, 1, 1, 1, 3, 0, 1);
	private static final ExpectedCounts STEP_PROBES_4_5 = new ExpectedCounts(0,
			8, 1, 1, 0, 4, 0, 1);
	private static final ExpectedCounts STEP_PROBES_3_4 = new ExpectedCounts(2,
			6, 0, 2, 1, 3, 0, 1);
	private static final ExpectedCounts STEP_FULL = new ExpectedCounts(0, 8, 0,
			2, 0, 4, 0, 1);

	@Test
	public void should_match_probe_vectors_and_counters_through_instrument_execute_and_analyze_path()
			throws Exception {
		assertExecutedScenario("init",
				new boolean[] { true, false, false, false, false, false },
				INIT_COVERED, BRANCH_MISSED, STEP_MISSED);
		assertExecutedScenario("branchTrue",
				new boolean[] { false, true, false, false, false, false },
				INIT_MISSED, BRANCH_PROBE1, STEP_MISSED);
		assertExecutedScenario("branchFalse",
				new boolean[] { false, false, true, false, false, false },
				INIT_MISSED, BRANCH_PROBE2, STEP_MISSED);
		assertExecutedScenario("stepFalse",
				new boolean[] { false, false, false, true, false, true },
				INIT_MISSED, BRANCH_MISSED, STEP_PROBES_3_5);
		assertExecutedScenario("stepTrue",
				new boolean[] { false, false, false, false, true, true },
				INIT_MISSED, BRANCH_MISSED, STEP_PROBES_4_5);
		assertExecutedScenario("all",
				new boolean[] { true, true, true, true, true, true },
				INIT_COVERED, BRANCH_FULL, STEP_FULL);
	}

	@Test
	public void should_report_all_missed_counters_for_all_false_probe_vector()
			throws IOException {
		final IClassCoverage allFalse = analyzeWithProbes(
				new boolean[PROBE_COUNT]);
		assertTargetIdentity(allFalse);
		assertClassAndMethods("all-false", allFalse, INIT_MISSED, BRANCH_MISSED,
				STEP_MISSED);
		assertLine(allFalse, 10, 3, 0, 0, 0);
		assertLine(allFalse, 20, 2, 0, 2, 0);
		assertLine(allFalse, 21, 2, 0, 0, 0);
		assertLine(allFalse, 22, 4, 0, 0, 0);
		assertLine(allFalse, 30, 2, 0, 0, 0);
		assertLine(allFalse, 31, 2, 0, 2, 0);
		assertLine(allFalse, 32, 2, 0, 0, 0);
		assertLine(allFalse, 33, 2, 0, 0, 0);

		final IClassCoverage emptyStore = analyzeWithStore(
				new ExecutionDataStore(), TARGET_BYTES);
		assertTargetIdentity(emptyStore);
		assertClassAndMethods("empty-store", emptyStore, INIT_MISSED,
				BRANCH_MISSED, STEP_MISSED);
	}

	@Test
	public void should_report_exact_counters_for_every_singleton_probe_vector()
			throws IOException {
		final IClassCoverage[] singletons = new IClassCoverage[PROBE_COUNT];
		for (int i = 0; i < PROBE_COUNT; i++) {
			singletons[i] = analyzeWithProbes(probes(i));
			assertTargetIdentity(singletons[i]);
		}

		// Probe 0: <init>()V
		assertClassAndMethods("singleton-0", singletons[0], INIT_COVERED,
				BRANCH_MISSED, STEP_MISSED);
		assertLine(singletons[0], 10, 0, 3, 0, 0);
		assertLine(singletons[0], 20, 2, 0, 2, 0);
		assertLine(singletons[0], 30, 2, 0, 0, 0);

		// Probe 1: branch(true) return path
		assertClassAndMethods("singleton-1", singletons[1], INIT_MISSED,
				BRANCH_PROBE1, STEP_MISSED);
		assertLine(singletons[1], 20, 0, 2, 1, 1);
		assertLine(singletons[1], 21, 0, 2, 0, 0);
		assertLine(singletons[1], 22, 4, 0, 0, 0);

		// Probe 2: branch(false) return path
		assertClassAndMethods("singleton-2", singletons[2], INIT_MISSED,
				BRANCH_PROBE2, STEP_MISSED);
		assertLine(singletons[2], 20, 0, 2, 1, 1);
		assertLine(singletons[2], 21, 2, 0, 0, 0);
		assertLine(singletons[2], 22, 0, 4, 0, 0);

		// Probe 3: step(false) jump edge over if-body (before join label)
		assertClassAndMethods("singleton-3", singletons[3], INIT_MISSED,
				BRANCH_MISSED, STEP_PROBE3);
		assertLine(singletons[3], 30, 0, 2, 0, 0);
		assertLine(singletons[3], 31, 0, 2, 1, 1);
		assertLine(singletons[3], 32, 2, 0, 0, 0);
		assertLine(singletons[3], 33, 2, 0, 0, 0);

		// Probe 4: step(true) fallthrough edge after if-body (before join)
		assertClassAndMethods("singleton-4", singletons[4], INIT_MISSED,
				BRANCH_MISSED, STEP_PROBE4);
		assertLine(singletons[4], 30, 0, 2, 0, 0);
		assertLine(singletons[4], 31, 0, 2, 1, 1);
		assertLine(singletons[4], 32, 0, 2, 0, 0);
		assertLine(singletons[4], 33, 2, 0, 0, 0);

		// Probe 5: step return after probe-bearing join label
		assertClassAndMethods("singleton-5", singletons[5], INIT_MISSED,
				BRANCH_MISSED, STEP_PROBE5);
		assertLine(singletons[5], 30, 2, 0, 0, 0);
		assertLine(singletons[5], 31, 2, 0, 2, 0);
		assertLine(singletons[5], 32, 2, 0, 0, 0);
		assertLine(singletons[5], 33, 0, 2, 0, 0);
	}

	@Test
	public void should_report_exact_counters_for_mixed_probe_vectors()
			throws IOException {
		final IClassCoverage initAndBranchTrue = analyzeWithProbes(
				probes(0, 1));
		assertTargetIdentity(initAndBranchTrue);
		assertClassAndMethods("mixed-{0,1}", initAndBranchTrue, INIT_COVERED,
				BRANCH_PROBE1, STEP_MISSED);

		final IClassCoverage fullBranchOnly = analyzeWithProbes(probes(1, 2));
		assertTargetIdentity(fullBranchOnly);
		assertClassAndMethods("mixed-{1,2}", fullBranchOnly, INIT_MISSED,
				BRANCH_FULL, STEP_MISSED);
		assertLine(fullBranchOnly, 20, 0, 2, 0, 2);
		assertLine(fullBranchOnly, 21, 0, 2, 0, 0);
		assertLine(fullBranchOnly, 22, 0, 4, 0, 0);

		final IClassCoverage stepFalsePath = analyzeWithProbes(probes(3, 5));
		assertTargetIdentity(stepFalsePath);
		assertClassAndMethods("mixed-{3,5}", stepFalsePath, INIT_MISSED,
				BRANCH_MISSED, STEP_PROBES_3_5);
		assertLine(stepFalsePath, 30, 0, 2, 0, 0);
		assertLine(stepFalsePath, 31, 0, 2, 1, 1);
		assertLine(stepFalsePath, 32, 2, 0, 0, 0);
		assertLine(stepFalsePath, 33, 0, 2, 0, 0);

		final IClassCoverage stepTruePath = analyzeWithProbes(probes(4, 5));
		assertTargetIdentity(stepTruePath);
		assertClassAndMethods("mixed-{4,5}", stepTruePath, INIT_MISSED,
				BRANCH_MISSED, STEP_PROBES_4_5);
		assertLine(stepTruePath, 30, 0, 2, 0, 0);
		assertLine(stepTruePath, 31, 0, 2, 1, 1);
		assertLine(stepTruePath, 32, 0, 2, 0, 0);
		assertLine(stepTruePath, 33, 0, 2, 0, 0);

		final IClassCoverage stepBranchesWithoutTail = analyzeWithProbes(
				probes(3, 4));
		assertTargetIdentity(stepBranchesWithoutTail);
		assertClassAndMethods("mixed-{3,4}", stepBranchesWithoutTail,
				INIT_MISSED, BRANCH_MISSED, STEP_PROBES_3_4);
		assertLine(stepBranchesWithoutTail, 31, 0, 2, 0, 2);
		assertLine(stepBranchesWithoutTail, 32, 0, 2, 0, 0);
		assertLine(stepBranchesWithoutTail, 33, 2, 0, 0, 0);

		final IClassCoverage crossMethodMix = analyzeWithProbes(
				probes(0, 2, 4, 5));
		assertTargetIdentity(crossMethodMix);
		assertClassAndMethods("mixed-{0,2,4,5}", crossMethodMix, INIT_COVERED,
				BRANCH_PROBE2, STEP_PROBES_4_5);
	}

	@Test
	public void should_report_full_counters_for_all_true_probe_vector()
			throws IOException {
		final IClassCoverage allTrue = analyzeWithProbes(
				probes(0, 1, 2, 3, 4, 5));
		assertTargetIdentity(allTrue);
		assertClassAndMethods("all-true", allTrue, INIT_COVERED, BRANCH_FULL,
				STEP_FULL);
		assertLine(allTrue, 10, 0, 3, 0, 0);
		assertLine(allTrue, 20, 0, 2, 0, 2);
		assertLine(allTrue, 21, 0, 2, 0, 0);
		assertLine(allTrue, 22, 0, 4, 0, 0);
		assertLine(allTrue, 30, 0, 2, 0, 0);
		assertLine(allTrue, 31, 0, 2, 0, 2);
		assertLine(allTrue, 32, 0, 2, 0, 0);
		assertLine(allTrue, 33, 0, 2, 0, 0);
	}

	@Test
	public void should_produce_independent_results_across_repeated_analyses_of_same_bytes()
			throws IOException {
		final byte[] snapshot = new byte[TARGET_BYTES.length];
		System.arraycopy(TARGET_BYTES, 0, snapshot, 0, TARGET_BYTES.length);

		// Fresh Analyzer and fresh ExecutionDataStore per run in non-monotonic
		// order:
		final IClassCoverage firstAllTrue = analyzeWithProbes(
				probes(0, 1, 2, 3, 4, 5));
		final IClassCoverage thenAllFalse = analyzeWithProbes(
				new boolean[PROBE_COUNT]);
		final IClassCoverage thenSingleton1 = analyzeWithProbes(probes(1));
		final IClassCoverage thenMixed35 = analyzeWithProbes(probes(3, 5));
		final IClassCoverage thenAllFalseAgain = analyzeWithProbes(
				new boolean[PROBE_COUNT]);
		final IClassCoverage thenAllTrueAgain = analyzeWithProbes(
				probes(0, 1, 2, 3, 4, 5));

		assertClassAndMethods("repeat-1-all-true", firstAllTrue, INIT_COVERED,
				BRANCH_FULL, STEP_FULL);
		assertClassAndMethods("repeat-2-all-false", thenAllFalse, INIT_MISSED,
				BRANCH_MISSED, STEP_MISSED);
		assertClassAndMethods("repeat-3-singleton-1", thenSingleton1,
				INIT_MISSED, BRANCH_PROBE1, STEP_MISSED);
		assertClassAndMethods("repeat-4-mixed-{3,5}", thenMixed35, INIT_MISSED,
				BRANCH_MISSED, STEP_PROBES_3_5);
		assertClassAndMethods("repeat-5-all-false", thenAllFalseAgain,
				INIT_MISSED, BRANCH_MISSED, STEP_MISSED);
		assertClassAndMethods("repeat-6-all-true", thenAllTrueAgain,
				INIT_COVERED, BRANCH_FULL, STEP_FULL);
		assertArrayEquals(snapshot, TARGET_BYTES);

		// Reusing one Analyzer instance across store resets and probe changes:
		final ExecutionDataStore sharedStore = new ExecutionDataStore();
		final ExecutionData data = sharedStore.get(
				Long.valueOf(TARGET_CLASS_ID), TARGET_INTERNAL_NAME,
				PROBE_COUNT);
		final List<IClassCoverage> captured = new ArrayList<IClassCoverage>();
		final Analyzer reusableAnalyzer = new Analyzer(sharedStore,
				new ICoverageVisitor() {
					public void visitCoverage(final IClassCoverage coverage) {
						captured.add(coverage);
					}
				});

		Arrays.fill(data.getProbes(), true);
		reusableAnalyzer.analyzeClass(TARGET_BYTES, TARGET_LOCATION);

		sharedStore.reset();
		reusableAnalyzer.analyzeClass(TARGET_BYTES, TARGET_LOCATION);

		data.getProbes()[2] = true;
		reusableAnalyzer.analyzeClass(TARGET_BYTES, TARGET_LOCATION);

		assertEquals(3, captured.size());
		assertClassAndMethods("reused-analyzer-1-all-true", captured.get(0),
				INIT_COVERED, BRANCH_FULL, STEP_FULL);
		assertClassAndMethods("reused-analyzer-2-after-reset", captured.get(1),
				INIT_MISSED, BRANCH_MISSED, STEP_MISSED);
		assertClassAndMethods("reused-analyzer-3-singleton-2", captured.get(2),
				INIT_MISSED, BRANCH_PROBE2, STEP_MISSED);
		assertArrayEquals(snapshot, TARGET_BYTES);
	}

	@Test
	public void should_apply_probes_when_execution_data_has_mismatched_class_name()
			throws IOException {
		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(TARGET_CLASS_ID,
				"org/jacoco/core/analysis/DifferentClassName",
				probes(0, 1, 3, 5)));

		final IClassCoverage coverage = analyzeWithStore(store, TARGET_BYTES);

		assertTargetIdentity(coverage);
		assertClassAndMethods("mismatched-name", coverage, INIT_COVERED,
				BRANCH_PROBE1, STEP_PROBES_3_5);
	}

	@Test
	public void should_ignore_extra_probes_when_execution_data_has_longer_probe_array()
			throws IOException {
		final boolean[] longerWithStandardHit = new boolean[PROBE_COUNT + 3];
		longerWithStandardHit[1] = true;
		longerWithStandardHit[PROBE_COUNT] = true;
		longerWithStandardHit[PROBE_COUNT + 1] = true;
		longerWithStandardHit[PROBE_COUNT + 2] = true;

		final ExecutionDataStore storeWithHit = new ExecutionDataStore();
		storeWithHit.put(new ExecutionData(TARGET_CLASS_ID,
				TARGET_INTERNAL_NAME, longerWithStandardHit));

		final IClassCoverage withHit = analyzeWithStore(storeWithHit,
				TARGET_BYTES);
		assertTargetIdentity(withHit);
		assertClassAndMethods("longer-array-hit-1", withHit, INIT_MISSED,
				BRANCH_PROBE1, STEP_MISSED);

		final boolean[] longerWithOnlyTailHits = new boolean[PROBE_COUNT + 3];
		longerWithOnlyTailHits[PROBE_COUNT] = true;
		longerWithOnlyTailHits[PROBE_COUNT + 2] = true;

		final ExecutionDataStore storeWithOnlyTail = new ExecutionDataStore();
		storeWithOnlyTail.put(new ExecutionData(TARGET_CLASS_ID,
				TARGET_INTERNAL_NAME, longerWithOnlyTailHits));

		final IClassCoverage onlyTail = analyzeWithStore(storeWithOnlyTail,
				TARGET_BYTES);
		assertTargetIdentity(onlyTail);
		assertClassAndMethods("longer-array-tail-only", onlyTail, INIT_MISSED,
				BRANCH_MISSED, STEP_MISSED);
	}

	@Test
	public void should_fail_with_io_exception_when_execution_data_has_shorter_probe_array() {
		final boolean[] shorterProbes = new boolean[PROBE_COUNT - 1];
		Arrays.fill(shorterProbes, true);

		final ExecutionDataStore store = new ExecutionDataStore();
		store.put(new ExecutionData(TARGET_CLASS_ID, TARGET_INTERNAL_NAME,
				shorterProbes));

		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		try {
			analyzer.analyzeClass(TARGET_BYTES, TARGET_LOCATION);
			fail("IOException expected for shorter probe array");
		} catch (final IOException e) {
			assertEquals("Error while analyzing " + TARGET_LOCATION
					+ " with JaCoCo " + JaCoCo.VERSION + "/"
					+ JaCoCo.COMMITID_SHORT + ".", e.getMessage());
			assertTrue(
					"Expected ArrayIndexOutOfBoundsException cause, got "
							+ e.getCause(),
					e.getCause() instanceof ArrayIndexOutOfBoundsException);
		}
		assertTrue(builder.getClasses().isEmpty());
	}

	private static void assertExecutedScenario(final String scenario,
			final boolean[] expectedProbes, final ExpectedCounts expectedInit,
			final ExpectedCounts expectedBranch,
			final ExpectedCounts expectedStep) throws Exception {
		final ExecutionDataStore store = instrumentAndExecute(scenario);
		final ExecutionData data = store.get(TARGET_CLASS_ID);
		assertNotNull("Expected execution data for " + scenario, data);
		assertEquals(TARGET_INTERNAL_NAME, data.getName());
		assertEquals(PROBE_COUNT, data.getProbes().length);
		assertArrayEquals("Probe vector for " + scenario, expectedProbes,
				data.getProbes());

		final IClassCoverage coverage = analyzeWithStore(store, TARGET_BYTES);
		assertTargetIdentity(coverage);
		assertClassAndMethods("executed-" + scenario, coverage, expectedInit,
				expectedBranch, expectedStep);
	}

	private static ExecutionDataStore instrumentAndExecute(
			final String scenario) throws Exception {
		final IRuntime runtime = new SystemPropertiesRuntime();
		final RuntimeData data = new RuntimeData();
		runtime.startup(data);
		try {
			final byte[] instrumented = new Instrumenter(runtime)
					.instrument(TARGET_BYTES, TARGET_LOCATION);
			final Class<?> target = new TargetLoader().add(TARGET_CLASS_NAME,
					instrumented);

			if ("init".equals(scenario)) {
				target.getConstructor().newInstance();
			} else if ("branchTrue".equals(scenario)) {
				final Method m = target.getMethod("branch", boolean.class);
				assertEquals(Integer.valueOf(1), m.invoke(null, Boolean.TRUE));
			} else if ("branchFalse".equals(scenario)) {
				final Method m = target.getMethod("branch", boolean.class);
				assertEquals(Integer.valueOf(3), m.invoke(null, Boolean.FALSE));
			} else if ("stepFalse".equals(scenario)) {
				final Method m = target.getMethod("step", boolean.class);
				assertEquals(Integer.valueOf(0), m.invoke(null, Boolean.FALSE));
			} else if ("stepTrue".equals(scenario)) {
				final Method m = target.getMethod("step", boolean.class);
				assertEquals(Integer.valueOf(1), m.invoke(null, Boolean.TRUE));
			} else if ("all".equals(scenario)) {
				target.getConstructor().newInstance();
				final Method branch = target.getMethod("branch", boolean.class);
				assertEquals(Integer.valueOf(1),
						branch.invoke(null, Boolean.TRUE));
				assertEquals(Integer.valueOf(3),
						branch.invoke(null, Boolean.FALSE));
				final Method step = target.getMethod("step", boolean.class);
				assertEquals(Integer.valueOf(0),
						step.invoke(null, Boolean.FALSE));
				assertEquals(Integer.valueOf(1),
						step.invoke(null, Boolean.TRUE));
			} else {
				throw new IllegalArgumentException(
						"Unknown scenario: " + scenario);
			}

			final ExecutionDataStore store = new ExecutionDataStore();
			data.collect(store, new SessionInfoStore(), false);
			return store;
		} finally {
			runtime.shutdown();
		}
	}

	private static IClassCoverage analyzeWithProbes(final boolean[] vector)
			throws IOException {
		final ExecutionDataStore store = new ExecutionDataStore();
		final boolean[] copy = new boolean[vector.length];
		System.arraycopy(vector, 0, copy, 0, vector.length);
		store.put(
				new ExecutionData(TARGET_CLASS_ID, TARGET_INTERNAL_NAME, copy));
		return analyzeWithStore(store, TARGET_BYTES);
	}

	private static IClassCoverage analyzeWithStore(
			final ExecutionDataStore store, final byte[] classBytes)
			throws IOException {
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		analyzer.analyzeClass(classBytes, TARGET_LOCATION);
		final Collection<IClassCoverage> classes = builder.getClasses();
		assertEquals(1, classes.size());
		return classes.iterator().next();
	}

	private static boolean[] probes(final int... activeIndices) {
		final boolean[] vector = new boolean[PROBE_COUNT];
		for (final int index : activeIndices) {
			vector[index] = true;
		}
		return vector;
	}

	private static void assertTargetIdentity(final IClassCoverage coverage) {
		assertEquals(TARGET_INTERNAL_NAME, coverage.getName());
		assertEquals(TARGET_CLASS_ID, coverage.getId());
		assertFalse(coverage.isNoMatch());
	}

	private static void assertClassAndMethods(final String label,
			final IClassCoverage coverage, final ExpectedCounts init,
			final ExpectedCounts branch, final ExpectedCounts step) {
		final ExpectedCounts expectedClass = new ExpectedCounts(
				init.insnMissed + branch.insnMissed + step.insnMissed,
				init.insnCovered + branch.insnCovered + step.insnCovered,
				init.branchMissed + branch.branchMissed + step.branchMissed,
				init.branchCovered + branch.branchCovered + step.branchCovered,
				init.lineMissed + branch.lineMissed + step.lineMissed,
				init.lineCovered + branch.lineCovered + step.lineCovered,
				init.methodMissed + branch.methodMissed + step.methodMissed,
				init.methodCovered + branch.methodCovered + step.methodCovered);

		assertNodeCounters(label + " [class]", coverage, expectedClass);

		final Map<String, IMethodCoverage> methods = new HashMap<String, IMethodCoverage>();
		for (final IMethodCoverage method : coverage.getMethods()) {
			methods.put(method.getName() + method.getDesc(), method);
		}
		assertEquals(label + " method count", 3, methods.size());
		assertNodeCounters(label + " [<init>()V]", methods.get("<init>()V"),
				init);
		assertNodeCounters(label + " [branch(Z)I]", methods.get("branch(Z)I"),
				branch);
		assertNodeCounters(label + " [step(Z)I]", methods.get("step(Z)I"),
				step);
	}

	private static void assertNodeCounters(final String label,
			final ICoverageNode node, final ExpectedCounts expected) {
		assertNotNull("Missing node for " + label, node);
		assertCounter(label + " instructions", expected.insnMissed,
				expected.insnCovered, node.getInstructionCounter());
		assertCounter(label + " branches", expected.branchMissed,
				expected.branchCovered, node.getBranchCounter());
		assertCounter(label + " lines", expected.lineMissed,
				expected.lineCovered, node.getLineCounter());
		assertCounter(label + " methods", expected.methodMissed,
				expected.methodCovered, node.getMethodCounter());
	}

	private static void assertLine(final IClassCoverage coverage,
			final int lineNumber, final int insnMissed, final int insnCovered,
			final int branchMissed, final int branchCovered) {
		final ILine line = coverage.getLine(lineNumber);
		assertCounter("line " + lineNumber + " instructions", insnMissed,
				insnCovered, line.getInstructionCounter());
		assertCounter("line " + lineNumber + " branches", branchMissed,
				branchCovered, line.getBranchCounter());
	}

	private static void assertCounter(final String label,
			final int expectedMissed, final int expectedCovered,
			final ICounter actual) {
		assertEquals(label + " missed", expectedMissed,
				actual.getMissedCount());
		assertEquals(label + " covered", expectedCovered,
				actual.getCoveredCount());
	}

	/**
	 * Builds a deterministic Java 8 class with 3 methods, 8 source lines, 4
	 * branches, 19 instructions, and 6 probes:
	 * <ul>
	 * <li>{@code <init>()V} (line 10, 3 insns, 0 branches, probe 0)</li>
	 * <li>{@code branch(Z)I} (lines 20-22, 8 insns, 2 branches, probes 1,
	 * 2)</li>
	 * <li>{@code step(Z)I} (lines 30-33, 8 insns, 2 branches, probes 3, 4,
	 * 5)</li>
	 * </ul>
	 */
	private static byte[] createTargetClassBytes() {
		final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
		cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, TARGET_INTERNAL_NAME, null,
				"java/lang/Object", null);
		cw.visitSource("PopulatedProbeTarget.java", null);

		// <init>()V -> probe 0
		MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V",
				null, null);
		mv.visitCode();
		final Label l10 = new Label();
		mv.visitLabel(l10);
		mv.visitLineNumber(10, l10);
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
				"()V", false);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		// public static int branch(boolean flag) -> probes 1, 2
		mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "branch",
				"(Z)I", null, null);
		mv.visitCode();
		final Label l20 = new Label();
		final Label l21 = new Label();
		final Label l22 = new Label();
		mv.visitLabel(l20);
		mv.visitLineNumber(20, l20);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, l22);
		mv.visitLabel(l21);
		mv.visitLineNumber(21, l21);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitLabel(l22);
		mv.visitLineNumber(22, l22);
		mv.visitInsn(Opcodes.ICONST_2);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitInsn(Opcodes.IADD);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		// public static int step(boolean flag) -> probes 3 (jump), 4 (body), 5
		// (tail)
		mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "step",
				"(Z)I", null, null);
		mv.visitCode();
		final Label l30 = new Label();
		final Label l31 = new Label();
		final Label l32 = new Label();
		final Label l33 = new Label();
		mv.visitLabel(l30);
		mv.visitLineNumber(30, l30);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitVarInsn(Opcodes.ISTORE, 1);
		mv.visitLabel(l31);
		mv.visitLineNumber(31, l31);
		mv.visitVarInsn(Opcodes.ILOAD, 0);
		mv.visitJumpInsn(Opcodes.IFEQ, l33);
		mv.visitLabel(l32);
		mv.visitLineNumber(32, l32);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitVarInsn(Opcodes.ISTORE, 1);
		mv.visitLabel(l33);
		mv.visitLineNumber(33, l33);
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitInsn(Opcodes.IRETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		cw.visitEnd();
		return cw.toByteArray();
	}

}
