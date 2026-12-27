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
package org.jacoco.tia.attribution;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.ReconciledInvocationEvidence;
import org.jacoco.tia.ReconciledRunEvidence;

/**
 * Independent verifier comparing reconciled per-invocation TIA evidence against
 * hand-authored {@link ExpectedInvocationSpec} references without any external
 * test selector (issue #52).
 *
 * <p>
 * Runtime-observable dependencies are checked strictly against their declared
 * attribution buckets (direct, shared, unresolved, entered, or Kotlin inline
 * fragments). Dependencies that runtime evidence cannot observe (such as
 * compile-time inlined constants or source-retention annotations) are verified
 * absent from runtime evidence and recorded explicitly as
 * {@link SelectorResponsibility} entries rather than attribution passes.
 * </p>
 */
public final class AttributionCorpusVerifier {

	private AttributionCorpusVerifier() {
	}

	/**
	 * Per-invocation comparison result separating attributed runtime
	 * dependencies, misses, selector responsibilities, unexpected direct leaks,
	 * and completeness/classification violations.
	 */
	public record InvocationResult(ExpectedInvocationSpec spec,
			boolean invocationPresent,
			List<ExpectedDependency> attributedDependencies,
			List<ExpectedDependency> missedDependencies,
			List<SelectorResponsibility> selectorResponsibilities,
			List<SelectorResponsibility> misclassifiedSelectorResponsibilities,
			List<String> unexpectedDirectLeaks, String completenessViolation) {

		public InvocationResult {
			Objects.requireNonNull(spec, "spec must not be null");
			attributedDependencies = List.copyOf(attributedDependencies);
			missedDependencies = List.copyOf(missedDependencies);
			selectorResponsibilities = List.copyOf(selectorResponsibilities);
			misclassifiedSelectorResponsibilities = List
					.copyOf(misclassifiedSelectorResponsibilities);
			unexpectedDirectLeaks = List.copyOf(unexpectedDirectLeaks);
		}

		public boolean passed() {
			return invocationPresent && missedDependencies.isEmpty()
					&& misclassifiedSelectorResponsibilities.isEmpty()
					&& unexpectedDirectLeaks.isEmpty()
					&& completenessViolation == null;
		}
	}

	/**
	 * Aggregate verification report across all declared corpus invocations.
	 */
	public record VerificationReport(List<InvocationResult> results) {

		public VerificationReport {
			Objects.requireNonNull(results, "results must not be null");
			results = List.copyOf(results);
		}

		public boolean passed() {
			for (final InvocationResult result : results) {
				if (!result.passed()) {
					return false;
				}
			}
			return !results.isEmpty();
		}

		public int attributedCount() {
			int total = 0;
			for (final InvocationResult result : results) {
				total += result.attributedDependencies().size();
			}
			return total;
		}

		public int missedCount() {
			int total = 0;
			for (final InvocationResult result : results) {
				total += result.missedDependencies().size();
			}
			return total;
		}

		public int selectorResponsibilityCount() {
			int total = 0;
			for (final InvocationResult result : results) {
				total += result.selectorResponsibilities().size();
			}
			return total;
		}

		public int unexpectedLeakCount() {
			int total = 0;
			for (final InvocationResult result : results) {
				total += result.unexpectedDirectLeaks().size();
			}
			return total;
		}

		public Optional<InvocationResult> resultFor(final String invocationId) {
			Objects.requireNonNull(invocationId,
					"invocationId must not be null");
			for (final InvocationResult result : results) {
				if (invocationId.equals(result.spec().invocationId())) {
					return Optional.of(result);
				}
			}
			return Optional.empty();
		}

		public String formatSummary() {
			final StringBuilder sb = new StringBuilder();
			sb.append("Attribution Corpus Verification Report (passed=")
					.append(passed()).append(", invocations=")
					.append(results.size()).append(", attributed=")
					.append(attributedCount()).append(", missed=")
					.append(missedCount()).append(", selectorResponsibilities=")
					.append(selectorResponsibilityCount())
					.append(", unexpectedLeaks=").append(unexpectedLeakCount())
					.append(")\n");
			for (final InvocationResult r : results) {
				sb.append("  [").append(r.passed() ? "PASS" : "FAIL")
						.append("] ").append(r.spec().invocationId())
						.append(" (").append(r.spec().language()).append("/")
						.append(r.spec().category()).append("): attributed=")
						.append(r.attributedDependencies().size())
						.append(", missed=")
						.append(r.missedDependencies().size())
						.append(", selectorResponsibilities=")
						.append(r.selectorResponsibilities().size());
				if (!r.invocationPresent()) {
					sb.append(" [INVOCATION_MISSING]");
				}
				if (r.completenessViolation() != null) {
					sb.append(" [COMPLETENESS: ")
							.append(r.completenessViolation()).append(']');
				}
				sb.append('\n');
				for (final ExpectedDependency miss : r.missedDependencies()) {
					sb.append("    MISS: ").append(miss.describe())
							.append('\n');
				}
				for (final SelectorResponsibility sr : r
						.selectorResponsibilities()) {
					sb.append("    SELECTOR_RESPONSIBILITY: ")
							.append(sr.describe()).append('\n');
				}
				for (final SelectorResponsibility mis : r
						.misclassifiedSelectorResponsibilities()) {
					sb.append("    MISCLASSIFIED_SELECTOR_RESPONSIBILITY: ")
							.append(mis.describe()).append('\n');
				}
				for (final String leak : r.unexpectedDirectLeaks()) {
					sb.append("    UNEXPECTED_LEAK: ").append(leak)
							.append('\n');
				}
			}
			return sb.toString();
		}
	}

	/**
	 * Verifies every {@link ExpectedInvocationSpec} against reconciled run
	 * evidence.
	 *
	 * @param runEvidence
	 *            reconciled run evidence produced from runtime observations
	 * @param specs
	 *            independent list of per-invocation expected dependency specs
	 * @return aggregate verification report
	 */
	public static VerificationReport verify(
			final ReconciledRunEvidence runEvidence,
			final List<ExpectedInvocationSpec> specs) {
		Objects.requireNonNull(runEvidence, "runEvidence must not be null");
		Objects.requireNonNull(specs, "specs must not be null");
		final List<InvocationResult> results = new ArrayList<>(specs.size());
		for (final ExpectedInvocationSpec spec : specs) {
			final Optional<ReconciledInvocationEvidence> actual = runEvidence
					.invocation(spec.invocationId());
			if (actual.isEmpty()) {
				results.add(new InvocationResult(spec, false, List.of(),
						spec.expectedRuntimeDependencies(),
						spec.selectorResponsibilities(), List.of(), List.of(),
						"Expected invocation missing from ReconciledRunEvidence"));
			} else {
				results.add(verifyInvocation(actual.get(), spec));
			}
		}
		return new VerificationReport(results);
	}

	/**
	 * Verifies a single {@link ReconciledInvocationEvidence} against its
	 * independent {@link ExpectedInvocationSpec}.
	 *
	 * @param actual
	 *            reconciled invocation evidence
	 * @param spec
	 *            independent expected-dependency specification
	 * @return per-invocation verification result
	 */
	public static InvocationResult verifyInvocation(
			final ReconciledInvocationEvidence actual,
			final ExpectedInvocationSpec spec) {
		Objects.requireNonNull(actual, "actual must not be null");
		Objects.requireNonNull(spec, "spec must not be null");

		final List<ExpectedDependency> attributed = new ArrayList<>();
		final List<ExpectedDependency> missed = new ArrayList<>();
		for (final ExpectedDependency dep : spec
				.expectedRuntimeDependencies()) {
			if (isObserved(actual, dep)) {
				attributed.add(dep);
			} else {
				missed.add(dep);
			}
		}

		final List<SelectorResponsibility> recordedSelector = new ArrayList<>();
		final List<SelectorResponsibility> misclassifiedSelector = new ArrayList<>();
		for (final SelectorResponsibility sr : spec
				.selectorResponsibilities()) {
			if (wasUnexpectedlyObservedAtRuntime(actual, sr)) {
				misclassifiedSelector.add(sr);
			} else {
				recordedSelector.add(sr);
			}
		}

		final List<String> leaks = new ArrayList<>();
		for (final String forbiddenClass : spec.forbiddenDirectClasses()) {
			if (hasDirectHitForClass(actual, forbiddenClass)) {
				leaks.add(forbiddenClass);
			}
		}

		final String completenessViolation = actual.completeness() == spec
				.expectedCompleteness() ? null
						: "expected " + spec.expectedCompleteness()
								+ " but got " + actual.completeness();

		return new InvocationResult(spec, true, attributed, missed,
				recordedSelector, misclassifiedSelector, leaks,
				completenessViolation);
	}

	private static boolean isObserved(final ReconciledInvocationEvidence actual,
			final ExpectedDependency dep) {
		return switch (dep.kind()) {
		case DIRECT_METHOD -> actual.directHitMethods(dep.targetClassName())
				.contains(dep.methodId());
		case SHARED_METHOD -> actual.sharedHitMethods(dep.targetClassName())
				.contains(dep.methodId());
		case UNRESOLVED_METHOD ->
			actual.unresolvedHitMethods(dep.targetClassName())
					.contains(dep.methodId());
		case ENTERED_METHOD ->
			actual.effectiveEnteredMethods(dep.targetClassName())
					.contains(dep.methodId());
		case KOTLIN_INLINE_FRAGMENT -> {
			final Set<Integer> observedLines = actual.directHitFragments()
					.getOrDefault(dep.targetClassName(), Set.of());
			yield observedLines.containsAll(dep.expectedFragmentLines());
		}
		};
	}

	private static boolean wasUnexpectedlyObservedAtRuntime(
			final ReconciledInvocationEvidence actual,
			final SelectorResponsibility sr) {
		if (sr.reason() == SelectorResponsibility.Reason.ENTRY_PROBES_DISABLED) {
			// Under NONE, the implicit-exception method must not appear in
			// enteredMethods or hitMethods.
			for (final var m : actual
					.effectiveEnteredMethods(sr.targetClassName())) {
				if (sr.symbolName().equals(m.name())) {
					return true;
				}
			}
			for (final var m : actual
					.effectiveHitMethods(sr.targetClassName())) {
				if (sr.symbolName().equals(m.name())) {
					return true;
				}
			}
			return false;
		}
		// Compile-time inlined constants and source-retention annotations must
		// have zero runtime probe hits in the target class.
		for (final ClassEvidence ce : actual.effectiveClassEvidence()
				.values()) {
			if (sr.targetClassName().equals(ce.className()) && ce.hasHits()) {
				return true;
			}
		}
		return !actual.effectiveHitFragments(sr.targetClassName()).isEmpty();
	}

	private static boolean hasDirectHitForClass(
			final ReconciledInvocationEvidence actual,
			final String vmClassName) {
		for (final ClassEvidence ce : actual.directClassEvidence().values()) {
			if (vmClassName.equals(ce.className()) && ce.hasHits()) {
				return true;
			}
		}
		final Map<String, Set<Integer>> directFragments = actual
				.directHitFragments();
		return !directFragments.getOrDefault(vmClassName, Set.of()).isEmpty();
	}

}
