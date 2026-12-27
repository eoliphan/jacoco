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
package org.jacoco.tia.junit5;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod;
import static org.junit.platform.launcher.EngineFilter.includeEngines;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.jacoco.agent.AgentJar;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaRT;
import org.jacoco.tia.AttemptEvidence;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.InvocationEvidence;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.TestAttemptOutcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * End-to-end integration tests running a real JUnit 5 suite through
 * {@link JUnit5TiaAdapter} inside a forked JVM attached to the packaged shaded
 * {@code jacocoagent.jar} (with unshaded {@code org.jacoco.agent.rt} removed
 * from the child classpath).
 */
class JUnit5TiaAdapterIntegrationTest {

	public static final class AlphaService {

		public int compute(final int value) {
			final int scaled = value * 4;
			return scaled + 3;
		}

		public int untouched(final int value) {
			return value - 7;
		}

		public int failBeforeStandardProbe(final String nullable) {
			return nullable.length();
		}

	}

	public static final class BetaService {

		public String format(final String input) {
			final String trimmed = input.trim();
			return "[" + trimmed + "]";
		}

	}

	public static final class RetryService {

		public String failedAttemptOnly(final String label) {
			final String normalized = label.toUpperCase();
			return "FAIL:" + normalized;
		}

		public String passingAttemptOnly(final String label) {
			final String normalized = label.toLowerCase();
			return "PASS:" + normalized;
		}

	}

	@Test
	void end_to_end_junit5_adapter_produces_per_test_evidence_under_none()
			throws Exception {
		runSubprocess(EntryProbePolicy.NONE);
	}

	@Test
	void end_to_end_junit5_adapter_produces_per_test_evidence_under_selective()
			throws Exception {
		runSubprocess(EntryProbePolicy.SELECTIVE);
	}

	private static void runSubprocess(final EntryProbePolicy policy)
			throws Exception {
		final File agentJar = AgentJar.extractToTempLocation();
		try {
			final String childClasspath = filterOutUnshadedAgentRt(
					System.getProperty("java.class.path"));
			final String javaBin = new File(System.getProperty("java.home"),
					"bin/java").getAbsolutePath();
			final boolean entryProbes = policy == EntryProbePolicy.SELECTIVE;
			final String includes = AlphaService.class.getName() + ":"
					+ BetaService.class.getName() + ":"
					+ RetryService.class.getName();
			final String agentArg = "-javaagent:" + agentJar.getAbsolutePath()
					+ "=output=none,dumponexit=false,sessionid=tia-junit5-e2e-"
					+ policy.name() + ",includes=" + includes + ",entryprobes="
					+ entryProbes;
			final ProcessBuilder pb = new ProcessBuilder(javaBin, agentArg,
					"-cp", childClasspath, SubprocessRunner.class.getName(),
					policy.name());
			pb.redirectErrorStream(true);
			final Process process = pb.start();
			final StringBuilder output = new StringBuilder();
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(process.getInputStream(),
							StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					output.append(line).append('\n');
				}
			}
			final int exit = process.waitFor();
			assertEquals(0, exit, "JUnit 5 TIA E2E subprocess failed for "
					+ policy + ":\n" + output);
			assertTrue(output.toString().contains("OK:" + policy.name()),
					"Missing success marker for " + policy + ":\n" + output);
		} finally {
			agentJar.delete();
		}
	}

	private static String filterOutUnshadedAgentRt(final String classpath) {
		final String sep = File.pathSeparator;
		final StringBuilder filtered = new StringBuilder();
		for (final String entry : classpath.split(Pattern.quote(sep))) {
			if (entry.contains("org.jacoco.agent.rt")) {
				continue;
			}
			if (filtered.length() > 0) {
				filtered.append(sep);
			}
			filtered.append(entry);
		}
		return filtered.toString();
	}

	public static final class TwoAttemptRetryProvider
			implements TestTemplateInvocationContextProvider {

		@Override
		public boolean supportsTestTemplate(final ExtensionContext context) {
			return true;
		}

		@Override
		public Stream<TestTemplateInvocationContext> provideTestTemplateInvocationContexts(
				final ExtensionContext context) {
			return Stream.of(contextFor("Attempt 1"), contextFor("Attempt 2"));
		}

		private static TestTemplateInvocationContext contextFor(
				final String label) {
			return new TestTemplateInvocationContext() {
				@Override
				public String getDisplayName(final int invocationIndex) {
					return label;
				}
			};
		}

	}

	/**
	 * JUnit 5 suite executed inside the forked JVM under the packaged shaded
	 * {@code jacocoagent.jar}.
	 */
	public static class EndToEndFixtureSuite {

		private static final AtomicInteger TEMPLATE_ATTEMPTS = new AtomicInteger();

		@Test
		void alphaTest() {
			final AlphaService service = new AlphaService();
			if (service.compute(5) != 23) {
				throw new AssertionError("unexpected alpha result");
			}
		}

		@Test
		void alphaSecondTestReusesCache() {
			final AlphaService service = new AlphaService();
			if (service.compute(2) != 11) {
				throw new AssertionError("unexpected alpha result");
			}
		}

		@Test
		void betaTest() {
			final BetaService service = new BetaService();
			if (!"[tia]".equals(service.format(" tia "))) {
				throw new AssertionError("unexpected beta result");
			}
		}

		@Test
		void zeroHitTest() {
			final int result = 21 + 21;
			if (result != 42) {
				throw new AssertionError("math broken");
			}
		}

		@TestTemplate
		@Tag("retry")
		@ExtendWith(TwoAttemptRetryProvider.class)
		void flakyTemplateRetryTest() {
			final RetryService service = new RetryService();
			if (TEMPLATE_ATTEMPTS.incrementAndGet() == 1) {
				final String msg = service.failedAttemptOnly("first");
				throw new AssertionError(msg);
			}
			final String ok = service.passingAttemptOnly("second");
			if (!"PASS:second".equals(ok)) {
				throw new AssertionError("unexpected retry result: " + ok);
			}
		}

		@Test
		void entryProbeImplicitNpeTest() {
			final AlphaService service = new AlphaService();
			try {
				service.failBeforeStandardProbe(null);
				throw new AssertionError("Expected NullPointerException");
			} catch (final NullPointerException expected) {
				// Expected implicit NPE before standard probe.
			}
		}

	}

	/**
	 * Separate fixture class exercising runner-level retry (same test
	 * identifier executed twice on one adapter).
	 */
	public static class RunnerRerunFixtureSuite {

		private static final AtomicInteger RERUN_ATTEMPTS = new AtomicInteger();

		@Test
		void flakyRunnerRerunTest() {
			final RetryService service = new RetryService();
			if (RERUN_ATTEMPTS.incrementAndGet() == 1) {
				final String msg = service.failedAttemptOnly("runner-first");
				throw new AssertionError(msg);
			}
			final String ok = service.passingAttemptOnly("runner-second");
			if (!"PASS:runner-second".equals(ok)) {
				throw new AssertionError("unexpected rerun result: " + ok);
			}
		}

	}

	/**
	 * Entry point executed inside the forked JVM attached to the packaged
	 * shaded {@code jacocoagent.jar}.
	 */
	public static final class SubprocessRunner {

		public static void main(final String[] args) {
			final EntryProbePolicy policy = EntryProbePolicy.valueOf(args[0]);
			if (!TiaRT.isAvailable()) {
				throw new AssertionError("TiaRT is not available");
			}
			if (!policy.name()
					.equals(TiaRT.getAgent().getEntryProbePolicy().name())) {
				throw new AssertionError("Unexpected agent policy: "
						+ TiaRT.getAgent().getEntryProbePolicy());
			}

			final String alphaVm = AlphaService.class.getName().replace('.',
					'/');
			final String betaVm = BetaService.class.getName().replace('.', '/');
			final String retryVm = RetryService.class.getName().replace('.',
					'/');

			final ProbeMappingCache cache = new ProbeMappingCache();
			final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
					.testRunId("e2e-junit5-" + policy.name()).cache(cache)
					.filterPolicy(FilterPolicy.TIA_SAFE)
					.classBytesProvider(ClassBytesProvider.fromClassLoader(
							SubprocessRunner.class.getClassLoader()))
					.invocationIdentityResolver(InvocationIdentityResolver
							.groupingByParentTag("retry"))
					.build();

			final Launcher launcher = LauncherFactory.create();
			launcher.registerTestExecutionListeners(adapter);

			final LauncherDiscoveryRequest mainRequest = LauncherDiscoveryRequestBuilder
					.request().filters(includeEngines("junit-jupiter"))
					.selectors(selectClass(EndToEndFixtureSuite.class)).build();
			launcher.execute(mainRequest);

			// Also verify runner-level retry (same TestIdentifier executed
			// twice on the same adapter).
			final LauncherDiscoveryRequest rerunRequest = LauncherDiscoveryRequestBuilder
					.request().filters(includeEngines("junit-jupiter"))
					.selectors(selectMethod(RunnerRerunFixtureSuite.class,
							"flakyRunnerRerunTest"))
					.build();
			launcher.execute(rerunRequest);
			launcher.execute(rerunRequest);

			// 1. Distinct dependency check: alphaTest touches AlphaService
			// only.
			final InvocationEvidence alpha = findInvocation(adapter,
					"alphaTest");
			requireComplete(alpha, "alphaTest");
			requireContainsMethod(alpha.hitMethods(alphaVm), "compute",
					"alphaTest");
			requireExcludesMethod(alpha.hitMethods(alphaVm), "untouched",
					"alphaTest");
			requireNonEmptyLines(alpha.hitLines(alphaVm), "alphaTest");
			if (!alpha.hitMethods(betaVm).isEmpty()
					|| !alpha.hitMethods(retryVm).isEmpty()) {
				throw new AssertionError(
						"alphaTest leaked unrelated dependencies: "
								+ alpha.hitMethodsByClass());
			}

			// 2. Distinct dependency check: betaTest touches BetaService only.
			final InvocationEvidence beta = findInvocation(adapter, "betaTest");
			requireComplete(beta, "betaTest");
			requireContainsMethod(beta.hitMethods(betaVm), "format",
					"betaTest");
			requireNonEmptyLines(beta.hitLines(betaVm), "betaTest");
			if (!beta.hitMethods(alphaVm).isEmpty()
					|| !beta.hitMethods(retryVm).isEmpty()) {
				throw new AssertionError(
						"betaTest leaked unrelated dependencies: "
								+ beta.hitMethodsByClass());
			}

			// 3. Zero-hit passing test produces Complete evidence with empty
			// hits.
			final InvocationEvidence zeroHit = findInvocation(adapter,
					"zeroHitTest");
			requireComplete(zeroHit, "zeroHitTest");
			if (zeroHit.attempts().size() != 1 || zeroHit.attempts().get(0)
					.testOutcome() != TestAttemptOutcome.SUCCESSFUL) {
				throw new AssertionError(
						"Unexpected zeroHit attempts: " + zeroHit.attempts());
			}
			if (zeroHit.hasHits() || !zeroHit.unionClassEvidence().isEmpty()
					|| !zeroHit.unresolvedClasses().isEmpty()) {
				throw new AssertionError(
						"Expected zero hits for zeroHitTest: " + zeroHit);
			}

			// 4. Template retry preserves individual attempts and keeps failed
			// attempt hits in the invocation union after passing retry.
			verifyRetryInvocation(
					findInvocation(adapter, "flakyTemplateRetryTest"), retryVm,
					"flakyTemplateRetryTest");

			// 5. Runner-level retry preserves individual attempts and keeps
			// failed attempt hits in the invocation union after passing retry.
			verifyRetryInvocation(
					findInvocation(adapter, "flakyRunnerRerunTest"), retryVm,
					"flakyRunnerRerunTest");

			// 6. Under SELECTIVE, entry probe captures implicit NPE before any
			// standard probe.
			final InvocationEvidence npe = findInvocation(adapter,
					"entryProbeImplicitNpeTest");
			requireComplete(npe, "entryProbeImplicitNpeTest");
			if (policy == EntryProbePolicy.SELECTIVE) {
				requireContainsMethod(npe.enteredMethods(alphaVm),
						"failBeforeStandardProbe", "entryProbeImplicitNpeTest");
			} else if (!npe.enteredMethods(alphaVm).isEmpty()) {
				throw new AssertionError(
						"Did not expect enteredMethods under NONE: "
								+ npe.enteredMethods(alphaVm));
			}

			// 7. Mapping cache reused entries across tests without rebuilding.
			if (cache.stats().builds() != 3L || cache.stats().hits() < 4L) {
				throw new AssertionError(
						"Unexpected ProbeMappingCache stats (expected 3 builds for 3 services and >=4 hits): "
								+ cache.stats());
			}

			System.out.println("OK:" + policy.name());
		}

		private static void verifyRetryInvocation(
				final InvocationEvidence retry, final String retryVm,
				final String label) {
			requireComplete(retry, label);
			if (retry.attempts().size() != 2) {
				throw new AssertionError(label + " expected 2 attempts, got "
						+ retry.attempts().size());
			}
			final AttemptEvidence first = retry.attempts().get(0);
			final AttemptEvidence second = retry.attempts().get(1);
			if (first.attemptNumber() != 1
					|| first.testOutcome() != TestAttemptOutcome.FAILED) {
				throw new AssertionError(
						label + " attempt 1 unexpected: " + first);
			}
			if (second.attemptNumber() != 2
					|| second.testOutcome() != TestAttemptOutcome.SUCCESSFUL) {
				throw new AssertionError(
						label + " attempt 2 unexpected: " + second);
			}
			requireContainsMethod(first.hitMethods(retryVm),
					"failedAttemptOnly", label + "#1");
			requireExcludesMethod(first.hitMethods(retryVm),
					"passingAttemptOnly", label + "#1");
			requireNonEmptyLines(first.hitLines(retryVm), label + "#1");

			requireContainsMethod(second.hitMethods(retryVm),
					"passingAttemptOnly", label + "#2");
			requireExcludesMethod(second.hitMethods(retryVm),
					"failedAttemptOnly", label + "#2");
			requireNonEmptyLines(second.hitLines(retryVm), label + "#2");

			// Invocation union keeps hits from both the failed first attempt
			// and the passing retry, including lines seen only in the failed
			// attempt.
			if (second.hitLines(retryVm).containsAll(first.hitLines(retryVm))) {
				throw new AssertionError(label
						+ " expected attempt 1 to contain lines not hit in attempt 2: att1="
						+ first.hitLines(retryVm) + " att2="
						+ second.hitLines(retryVm));
			}
			if (first.hitLines(retryVm).containsAll(second.hitLines(retryVm))) {
				throw new AssertionError(label
						+ " expected attempt 2 to contain lines not hit in attempt 1: att1="
						+ first.hitLines(retryVm) + " att2="
						+ second.hitLines(retryVm));
			}
			requireContainsMethod(retry.hitMethods(retryVm),
					"failedAttemptOnly", label + "#union");
			requireContainsMethod(retry.hitMethods(retryVm),
					"passingAttemptOnly", label + "#union");
			final Set<Integer> expectedUnionLines = new java.util.LinkedHashSet<>(
					first.hitLines(retryVm));
			expectedUnionLines.addAll(second.hitLines(retryVm));
			if (!expectedUnionLines.equals(retry.hitLines(retryVm))) {
				throw new AssertionError(
						label + " union lines mismatch: expected="
								+ expectedUnionLines + " actual="
								+ retry.hitLines(retryVm));
			}
		}

		private static InvocationEvidence findInvocation(
				final JUnit5TiaAdapter adapter, final String name) {
			for (final InvocationEvidence inv : adapter.getInvocationEvidence()
					.values()) {
				if (inv.invocationId().contains(name)) {
					return inv;
				}
			}
			throw new AssertionError("Missing invocation " + name + " in "
					+ adapter.getInvocationEvidence().keySet());
		}

		private static void requireComplete(final InvocationEvidence inv,
				final String label) {
			if (!inv.isComplete()
					|| inv.completeness() != TiaEvidenceCompleteness.COMPLETE
					|| inv.affectedScope() != null) {
				throw new AssertionError(label
						+ " expected COMPLETE with null affectedScope, got completeness="
						+ inv.completeness() + ", scope=" + inv.affectedScope()
						+ ", unresolved=" + inv.unresolvedClasses());
			}
		}

		private static void requireContainsMethod(final Set<MethodId> methods,
				final String expected, final String label) {
			for (final MethodId m : methods) {
				if (expected.equals(m.name())) {
					return;
				}
			}
			throw new AssertionError(
					label + " expected method " + expected + " in " + methods);
		}

		private static void requireExcludesMethod(final Set<MethodId> methods,
				final String forbidden, final String label) {
			for (final MethodId m : methods) {
				if (forbidden.equals(m.name())) {
					throw new AssertionError(label + " did not expect method "
							+ forbidden + " in " + methods);
				}
			}
		}

		private static void requireNonEmptyLines(final Set<Integer> lines,
				final String label) {
			if (lines.isEmpty()) {
				throw new AssertionError(label + " expected non-empty lines");
			}
		}

	}

}
