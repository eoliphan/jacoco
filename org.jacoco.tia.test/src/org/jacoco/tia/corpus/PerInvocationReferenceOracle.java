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

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.tia.MethodId;

/**
 * Independent reference oracle for per-invocation TIA dependency evidence.
 * <p>
 * Computes expected per-invocation method, line, and pre-filter Kotlin inline
 * fragment dependencies solely via stock {@link StockStandardOracle} and
 * {@link StockKotlinFragmentOracle}, without consulting
 * {@code ProbeMappingCache}. Enforces TIA equivalence per invocation rather
 * than aggregate coverage totals so swapped dependencies between tests are
 * detected even when aggregate totals and union coverage match identically.
 */
public final class PerInvocationReferenceOracle {

	private PerInvocationReferenceOracle() {
	}

	/**
	 * Raw probe observation for a single class during one test invocation.
	 *
	 * @param entry
	 *            corpus entry providing original bytecode and identity
	 * @param probes
	 *            raw probe vector recorded during the invocation
	 */
	public record ClassProbeObservation(CorpusEntry entry, boolean[] probes) {

		public ClassProbeObservation {
			Objects.requireNonNull(entry, "entry must not be null");
			Objects.requireNonNull(probes, "probes must not be null");
			probes = probes.clone();
		}

		@Override
		public boolean[] probes() {
			return probes.clone();
		}
	}

	/**
	 * Resolved dependency evidence for a single class within one test
	 * invocation.
	 *
	 * @param hitMethods
	 *            covered methods in this class for the invocation
	 * @param hitLines
	 *            covered filtered source lines in this class for the invocation
	 * @param hitFragments
	 *            pre-filter Kotlin inline fragment lines keyed by declaring VM
	 *            class name
	 */
	public record ClassDependency(Set<MethodId> hitMethods,
			Set<Integer> hitLines, Map<String, Set<Integer>> hitFragments) {

		public ClassDependency {
			Objects.requireNonNull(hitMethods, "hitMethods must not be null");
			Objects.requireNonNull(hitLines, "hitLines must not be null");
			Objects.requireNonNull(hitFragments,
					"hitFragments must not be null");
			hitMethods = Set.copyOf(hitMethods);
			hitLines = Set.copyOf(hitLines);
			final Map<String, Set<Integer>> fragCopy = new LinkedHashMap<>();
			for (final Map.Entry<String, Set<Integer>> entry : hitFragments
					.entrySet()) {
				fragCopy.put(entry.getKey(), Set.copyOf(entry.getValue()));
			}
			hitFragments = Collections.unmodifiableMap(fragCopy);
		}

		public boolean hasAnyHit() {
			return !hitMethods.isEmpty() || !hitLines.isEmpty()
					|| !hitFragments.isEmpty();
		}

		public ClassDependency union(final ClassDependency other) {
			Objects.requireNonNull(other, "other must not be null");
			final Set<MethodId> methods = new LinkedHashSet<>(this.hitMethods);
			methods.addAll(other.hitMethods);
			final Set<Integer> lines = new LinkedHashSet<>(this.hitLines);
			lines.addAll(other.hitLines);
			final Map<String, Set<Integer>> frags = new LinkedHashMap<>();
			for (final Map.Entry<String, Set<Integer>> e : this.hitFragments
					.entrySet()) {
				frags.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
			}
			for (final Map.Entry<String, Set<Integer>> e : other.hitFragments
					.entrySet()) {
				frags.computeIfAbsent(e.getKey(), k -> new LinkedHashSet<>())
						.addAll(e.getValue());
			}
			return new ClassDependency(methods, lines, frags);
		}
	}

	/**
	 * Complete dependency map for a single test invocation, keyed by VM class
	 * name.
	 *
	 * @param byClass
	 *            immutable map from VM class name to resolved dependencies
	 */
	public record InvocationDependencies(Map<String, ClassDependency> byClass) {

		public InvocationDependencies {
			Objects.requireNonNull(byClass, "byClass must not be null");
			byClass = Collections.unmodifiableMap(new LinkedHashMap<>(byClass));
		}

		public int hitClassCount() {
			int count = 0;
			for (final ClassDependency dep : byClass.values()) {
				if (dep.hasAnyHit()) {
					count++;
				}
			}
			return count;
		}

		public int hitMethodCount() {
			int count = 0;
			for (final ClassDependency dep : byClass.values()) {
				count += dep.hitMethods().size();
			}
			return count;
		}

		public int hitLineCount() {
			int count = 0;
			for (final ClassDependency dep : byClass.values()) {
				count += dep.hitLines().size();
			}
			return count;
		}

		public int hitFragmentLineCount() {
			int count = 0;
			for (final ClassDependency dep : byClass.values()) {
				for (final Set<Integer> lines : dep.hitFragments().values()) {
					count += lines.size();
				}
			}
			return count;
		}
	}

	/**
	 * Aggregate totals and union coverage across all invocations in a test
	 * plan. Two test plans that swap dependencies between invocations can
	 * produce identical {@link AggregateCoverageSummary} values while violating
	 * per-invocation TIA equivalence.
	 *
	 * @param totalHitClassesAcrossInvocations
	 *            sum of hit class counts across invocations
	 * @param totalHitMethodsAcrossInvocations
	 *            sum of hit method counts across invocations
	 * @param totalHitLinesAcrossInvocations
	 *            sum of hit line counts across invocations
	 * @param totalHitFragmentLinesAcrossInvocations
	 *            sum of hit fragment line counts across invocations
	 * @param unionCoverage
	 *            union of per-class dependencies across all invocations
	 */
	public record AggregateCoverageSummary(int totalHitClassesAcrossInvocations,
			int totalHitMethodsAcrossInvocations,
			int totalHitLinesAcrossInvocations,
			int totalHitFragmentLinesAcrossInvocations,
			Map<String, ClassDependency> unionCoverage) {

		public AggregateCoverageSummary {
			Objects.requireNonNull(unionCoverage,
					"unionCoverage must not be null");
			unionCoverage = Collections
					.unmodifiableMap(new LinkedHashMap<>(unionCoverage));
		}
	}

	/**
	 * Computes independent reference per-invocation dependencies for each
	 * invocation using stock JaCoCo analysis only.
	 *
	 * @param plan
	 *            map from invocation ID to observed class probe vectors
	 * @return immutable map from invocation ID to expected dependencies
	 * @throws IOException
	 *             if stock analysis fails
	 */
	public static Map<String, InvocationDependencies> analyzePlan(
			final Map<String, List<ClassProbeObservation>> plan)
			throws IOException {
		Objects.requireNonNull(plan, "plan must not be null");
		final Map<String, InvocationDependencies> result = new LinkedHashMap<>();
		for (final Map.Entry<String, List<ClassProbeObservation>> invEntry : plan
				.entrySet()) {
			final String invocationId = Objects.requireNonNull(
					invEntry.getKey(), "invocationId must not be null");
			final Map<String, ClassDependency> byClass = new LinkedHashMap<>();
			for (final ClassProbeObservation obs : invEntry.getValue()) {
				final StockStandardOracle.StockCoverage std = StockStandardOracle
						.analyze(obs.entry(), obs.probes());
				final StockKotlinFragmentOracle.FragmentCoverage frags = StockKotlinFragmentOracle
						.analyze(obs.entry(), obs.probes());
				final ClassDependency dep = new ClassDependency(
						std.hitMethods(), std.hitLines(), frags.hitFragments());
				byClass.merge(obs.entry().className(), dep,
						ClassDependency::union);
			}
			result.put(invocationId, new InvocationDependencies(byClass));
		}
		return Collections.unmodifiableMap(result);
	}

	/**
	 * Summarizes aggregate totals and union coverage across all invocations.
	 *
	 * @param perInvocation
	 *            per-invocation dependencies keyed by invocation ID
	 * @return aggregate summary across the run
	 */
	public static AggregateCoverageSummary summarizeAggregate(
			final Map<String, InvocationDependencies> perInvocation) {
		Objects.requireNonNull(perInvocation, "perInvocation must not be null");
		int totalClasses = 0;
		int totalMethods = 0;
		int totalLines = 0;
		int totalFragLines = 0;
		final Map<String, ClassDependency> union = new LinkedHashMap<>();
		for (final InvocationDependencies inv : perInvocation.values()) {
			totalClasses += inv.hitClassCount();
			totalMethods += inv.hitMethodCount();
			totalLines += inv.hitLineCount();
			totalFragLines += inv.hitFragmentLineCount();
			for (final Map.Entry<String, ClassDependency> e : inv.byClass()
					.entrySet()) {
				union.merge(e.getKey(), e.getValue(), ClassDependency::union);
			}
		}
		return new AggregateCoverageSummary(totalClasses, totalMethods,
				totalLines, totalFragLines, union);
	}

	/**
	 * Asserts strict per-invocation TIA equivalence between expected and actual
	 * dependency maps. Fails if invocation IDs differ or if any individual
	 * invocation's methods, lines, or fragments differ, even when aggregate
	 * totals and union coverage are equal.
	 *
	 * @param expected
	 *            reference per-invocation dependencies
	 * @param actual
	 *            actual per-invocation dependencies under test
	 */
	public static void assertPerInvocationEquivalence(
			final Map<String, InvocationDependencies> expected,
			final Map<String, InvocationDependencies> actual) {
		Objects.requireNonNull(expected, "expected must not be null");
		Objects.requireNonNull(actual, "actual must not be null");

		assertEquals(expected.keySet(), actual.keySet(),
				"Invocation ID set mismatch");
		for (final String invocationId : expected.keySet()) {
			final InvocationDependencies expInv = expected.get(invocationId);
			final InvocationDependencies actInv = actual.get(invocationId);
			assertEquals(expInv.byClass().keySet(), actInv.byClass().keySet(),
					() -> "Observed class set mismatch for invocation "
							+ invocationId);
			for (final String className : expInv.byClass().keySet()) {
				final ClassDependency expDep = expInv.byClass().get(className);
				final ClassDependency actDep = actInv.byClass().get(className);
				assertEquals(expDep.hitMethods(), actDep.hitMethods(),
						() -> "Per-invocation hitMethods mismatch for invocation "
								+ invocationId + " on " + className);
				assertEquals(expDep.hitLines(), actDep.hitLines(),
						() -> "Per-invocation hitLines mismatch for invocation "
								+ invocationId + " on " + className);
				assertEquals(expDep.hitFragments(), actDep.hitFragments(),
						() -> "Per-invocation hitFragments mismatch for invocation "
								+ invocationId + " on " + className);
			}
		}
	}

}
