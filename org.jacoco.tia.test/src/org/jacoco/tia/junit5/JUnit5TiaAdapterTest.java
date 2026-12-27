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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod;
import static org.junit.platform.launcher.EngineFilter.includeEngines;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassHits;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.JaCoCo;
import org.jacoco.core.internal.InputStreams;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.tia.AttemptEvidence;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.ClassIdentity;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.InvocationEvidence;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeLayoutFingerprint;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.TestAttemptOutcome;
import org.jacoco.tia.UnavailableReason;
import org.jacoco.tia.UnresolvedClassEvidence;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContext;
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Label;

/**
 * Unit tests for {@link JUnit5TiaAdapter}, {@link InvocationIdentityResolver},
 * {@link ClassBytesProvider}, {@link AttemptEvidence}, and
 * {@link InvocationEvidence}.
 */
class JUnit5TiaAdapterTest {

	static final class SampleTargets {

		int alpha(final int value) {
			final int doubled = value * 2;
			return doubled + 1;
		}

		int beta(final int value) {
			final int tripled = value * 3;
			return tripled - 1;
		}

		int failureOnlyPath(final int value) {
			return value - 100;
		}

		int passingOnlyPath(final int value) {
			return value + 100;
		}

	}

	private static final String SAMPLE_VM_NAME = SampleTargets.class.getName()
			.replace('.', '/');

	private static FakeTiaAgent activeFakeAgent;
	private static SampleLayout activeLayout;
	private static AtomicInteger rerunCounter;
	private static AtomicInteger templateCounter;

	static class SampleJUnitSuite {

		@Test
		void alphaTest() {
			activeFakeAgent.recordMethodHit(activeLayout, "alpha");
		}

		@Test
		void betaTest() {
			activeFakeAgent.recordMethodHit(activeLayout, "beta");
		}

		@Test
		void zeroHitTest() {
			assertEquals(4, 2 + 2);
		}

		@Test
		void abortedTest() {
			activeFakeAgent.recordMethodHit(activeLayout, "alpha");
			Assumptions.assumeTrue(false, "skipped via assumption");
		}

	}

	static class RunnerRetrySuite {

		@Test
		void flakyByRunnerRerun() {
			final int attempt = rerunCounter.incrementAndGet();
			if (attempt == 1) {
				activeFakeAgent.recordMethodHit(activeLayout,
						"failureOnlyPath");
				throw new AssertionError("first attempt fails");
			}
			activeFakeAgent.recordMethodHit(activeLayout, "passingOnlyPath");
		}

	}

	static final class TwoAttemptProvider
			implements TestTemplateInvocationContextProvider {

		@Override
		public boolean supportsTestTemplate(final ExtensionContext context) {
			return true;
		}

		@Override
		public Stream<TestTemplateInvocationContext> provideTestTemplateInvocationContexts(
				final ExtensionContext context) {
			return Stream.of(attemptContext("Attempt 1"),
					attemptContext("Attempt 2"));
		}

		private static TestTemplateInvocationContext attemptContext(
				final String name) {
			return new TestTemplateInvocationContext() {
				@Override
				public String getDisplayName(final int invocationIndex) {
					return name;
				}
			};
		}

	}

	static class TemplateRetrySuite {

		@TestTemplate
		@Tag("retry")
		@ExtendWith(TwoAttemptProvider.class)
		void flakyByTemplate() {
			final int attempt = templateCounter.incrementAndGet();
			if (attempt == 1) {
				activeFakeAgent.recordMethodHit(activeLayout,
						"failureOnlyPath");
				throw new AssertionError("template attempt 1 fails");
			}
			activeFakeAgent.recordMethodHit(activeLayout, "passingOnlyPath");
		}

	}

	@Test
	void separates_distinct_tests_and_reports_complete_for_zero_hit_test()
			throws IOException {
		activeLayout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		activeFakeAgent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		// Seed stale setup hit before the test plan starts to verify pre-test
		// drain clears it cleanly.
		activeFakeAgent.recordMethodHit(activeLayout, "beta");

		final ProbeMappingCache cache = new ProbeMappingCache();
		final List<AttemptEvidence> streamed = new ArrayList<>();
		final JUnit5TiaAdapter[] holder = new JUnit5TiaAdapter[1];
		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("unit-run-1").agent(activeFakeAgent).cache(cache)
				.filterPolicy(FilterPolicy.TIA_SAFE)
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, activeLayout.bytes)))
				.attemptEvidenceConsumer(attempt -> {
					streamed.add(attempt);
					// Verify callback can query adapter without deadlocking.
					assertTrue(holder[0]
							.getInvocationEvidence(attempt.invocationId())
							.isPresent());
				}).build();
		holder[0] = adapter;

		execute(adapter, selectClass(SampleJUnitSuite.class));

		assertEquals("unit-run-1", adapter.getTestRunId());
		assertEquals(4, adapter.getAttemptEvidence().size());
		assertEquals(4, streamed.size());
		assertEquals(4, adapter.getInvocationEvidence().size());

		final InvocationEvidence alpha = findByMethodName(adapter, "alphaTest");
		assertTrue(alpha.isComplete());
		assertNull(alpha.affectedScope());
		assertEquals(1, alpha.attempts().size());
		assertEquals(TestAttemptOutcome.SUCCESSFUL,
				alpha.attempts().get(0).testOutcome());
		assertContainsMethodName(alpha.hitMethods(SAMPLE_VM_NAME), "alpha");
		assertDoesNotContainMethodName(alpha.hitMethods(SAMPLE_VM_NAME),
				"beta");
		assertFalse(alpha.hitLines(SAMPLE_VM_NAME).isEmpty());

		final InvocationEvidence beta = findByMethodName(adapter, "betaTest");
		assertTrue(beta.isComplete());
		assertNull(beta.affectedScope());
		assertContainsMethodName(beta.hitMethods(SAMPLE_VM_NAME), "beta");
		assertDoesNotContainMethodName(beta.hitMethods(SAMPLE_VM_NAME),
				"alpha");
		assertFalse(beta.hitLines(SAMPLE_VM_NAME).isEmpty());

		final InvocationEvidence zeroHit = findByMethodName(adapter,
				"zeroHitTest");
		assertTrue(zeroHit.isComplete());
		assertEquals(TiaEvidenceCompleteness.COMPLETE, zeroHit.completeness());
		assertNull(zeroHit.affectedScope());
		assertFalse(zeroHit.hasHits());
		assertTrue(zeroHit.unionClassEvidence().isEmpty());
		assertTrue(zeroHit.unresolvedClasses().isEmpty());
		assertEquals(TestAttemptOutcome.SUCCESSFUL,
				zeroHit.attempts().get(0).testOutcome());
		assertTrue(zeroHit.attempts().get(0).isComplete());

		final InvocationEvidence aborted = findByMethodName(adapter,
				"abortedTest");
		assertTrue(aborted.isComplete());
		assertEquals(TestAttemptOutcome.ABORTED,
				aborted.attempts().get(0).testOutcome());
		assertContainsMethodName(aborted.hitMethods(SAMPLE_VM_NAME), "alpha");

		// Cache built once and reused across subsequent tests hitting the same
		// class.
		assertEquals(1L, cache.stats().builds());
		assertEquals(2L, cache.stats().hits());
	}

	@Test
	void preserves_failed_attempt_evidence_and_unions_across_runner_retries()
			throws IOException {
		activeLayout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		activeFakeAgent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		rerunCounter = new AtomicInteger();

		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("retry-run").agent(activeFakeAgent)
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, activeLayout.bytes)))
				.build();

		// Simulate Surefire/Gradle runner retry executing the same test method
		// twice.
		execute(adapter,
				selectMethod(RunnerRetrySuite.class, "flakyByRunnerRerun"));
		execute(adapter,
				selectMethod(RunnerRetrySuite.class, "flakyByRunnerRerun"));

		assertEquals(1, adapter.getInvocationEvidence().size());
		final InvocationEvidence inv = adapter.getInvocationEvidence().values()
				.iterator().next();
		assertTrue(inv.isComplete());
		assertNull(inv.affectedScope());
		assertEquals(2, inv.attempts().size());
		assertEquals(2, adapter.getAttemptEvidence(inv.invocationId()).size());

		final AttemptEvidence first = inv.attempts().get(0);
		assertEquals(1, first.attemptNumber());
		assertEquals(TestAttemptOutcome.FAILED, first.testOutcome());
		assertTrue(first.isComplete());
		assertContainsMethodName(first.hitMethods(SAMPLE_VM_NAME),
				"failureOnlyPath");
		assertDoesNotContainMethodName(first.hitMethods(SAMPLE_VM_NAME),
				"passingOnlyPath");
		assertFalse(first.hitLines(SAMPLE_VM_NAME).isEmpty());

		final AttemptEvidence second = inv.attempts().get(1);
		assertEquals(2, second.attemptNumber());
		assertEquals(TestAttemptOutcome.SUCCESSFUL, second.testOutcome());
		assertTrue(second.isComplete());
		assertContainsMethodName(second.hitMethods(SAMPLE_VM_NAME),
				"passingOnlyPath");
		assertDoesNotContainMethodName(second.hitMethods(SAMPLE_VM_NAME),
				"failureOnlyPath");
		assertFalse(second.hitLines(SAMPLE_VM_NAME).isEmpty());

		// Union retains hits seen only in the failed attempt alongside the
		// passing retry.
		assertContainsMethodName(inv.hitMethods(SAMPLE_VM_NAME),
				"failureOnlyPath");
		assertContainsMethodName(inv.hitMethods(SAMPLE_VM_NAME),
				"passingOnlyPath");
		assertTrue(inv.hitLines(SAMPLE_VM_NAME)
				.containsAll(first.hitLines(SAMPLE_VM_NAME)));
		assertTrue(inv.hitLines(SAMPLE_VM_NAME)
				.containsAll(second.hitLines(SAMPLE_VM_NAME)));
	}

	@Test
	void groups_test_template_retry_attempts_under_parent_invocation()
			throws IOException {
		activeLayout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		activeFakeAgent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		templateCounter = new AtomicInteger();

		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("template-retry-run").agent(activeFakeAgent)
				.invocationIdentityResolver(
						InvocationIdentityResolver.groupingByParentTag("retry"))
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, activeLayout.bytes)))
				.build();

		execute(adapter, selectClass(TemplateRetrySuite.class));

		assertEquals(1, adapter.getInvocationEvidence().size());
		final InvocationEvidence inv = adapter.getInvocationEvidence().values()
				.iterator().next();
		assertEquals("flakyByTemplate()", inv.displayName());
		assertEquals(2, inv.attempts().size());
		assertEquals(TestAttemptOutcome.FAILED,
				inv.attempts().get(0).testOutcome());
		assertEquals(TestAttemptOutcome.SUCCESSFUL,
				inv.attempts().get(1).testOutcome());
		assertContainsMethodName(inv.hitMethods(SAMPLE_VM_NAME),
				"failureOnlyPath");
		assertContainsMethodName(inv.hitMethods(SAMPLE_VM_NAME),
				"passingOnlyPath");
		assertTrue(inv.isComplete());
	}

	@Test
	void rejects_missing_or_mismatched_layout_provenance_before_using_cache()
			throws IOException {
		final SampleLayout layout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		final FakeTiaAgent agent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		final ProbeMappingCache cache = new ProbeMappingCache();
		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("provenance-run").agent(agent).cache(cache)
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, layout.bytes)))
				.build();

		// 1. Warm the cache with valid provenance.
		final TestIdentifier validId = syntheticTest("valid");
		adapter.executionStarted(validId);
		agent.recordMethodHit(layout, "alpha");
		adapter.executionFinished(validId, TestExecutionResult.successful());
		assertEquals(1L, cache.stats().builds());
		assertEquals(0L, cache.stats().hits());
		assertTrue(adapter.getInvocationEvidence(validId.getUniqueId())
				.orElseThrow().isComplete());

		// 2. Unavailable provenance (missing fingerprint) must be rejected
		// before consulting the cache.
		final TestIdentifier unavailableId = syntheticTest("unavailable");
		adapter.executionStarted(unavailableId);
		agent.recordRawHit(layout.classId, SAMPLE_VM_NAME,
				layout.probesForMethod("alpha"),
				TiaClassLayoutProvenance.unavailable(layout.probeCount));
		adapter.executionFinished(unavailableId,
				TestExecutionResult.successful());
		assertUnresolved(adapter, unavailableId,
				UnavailableReason.MISSING_LAYOUT_FINGERPRINT);
		assertEquals(0L, cache.stats().hits());

		// 3. Probe count mismatch between provenance and delivered probe array.
		final TestIdentifier countMismatchId = syntheticTest("count-mismatch");
		adapter.executionStarted(countMismatchId);
		agent.recordRawHit(layout.classId, SAMPLE_VM_NAME,
				layout.probesForMethod("alpha"),
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE,
						layout.probeCount + 1, 1, layout.fingerprint.value()));
		adapter.executionFinished(countMismatchId,
				TestExecutionResult.successful());
		assertUnresolved(adapter, countMismatchId,
				UnavailableReason.PROBE_COUNT_MISMATCH);
		assertEquals(0L, cache.stats().hits());

		// 4. Unsupported fingerprint version.
		final TestIdentifier versionMismatchId = syntheticTest(
				"version-mismatch");
		adapter.executionStarted(versionMismatchId);
		agent.recordRawHit(layout.classId, SAMPLE_VM_NAME,
				layout.probesForMethod("alpha"),
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE,
						layout.probeCount, 99, layout.fingerprint.value()));
		adapter.executionFinished(versionMismatchId,
				TestExecutionResult.successful());
		assertUnresolved(adapter, versionMismatchId,
				UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH);
		assertEquals(0L, cache.stats().hits());

		// 5. Tampered fingerprint digest must not reuse the cached entry.
		final TestIdentifier tamperedId = syntheticTest("tampered");
		adapter.executionStarted(tamperedId);
		agent.recordRawHit(layout.classId, SAMPLE_VM_NAME,
				layout.probesForMethod("alpha"),
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE,
						layout.probeCount, 1,
						"0000000000000000000000000000000000000000000000000000000000000000"));
		adapter.executionFinished(tamperedId, TestExecutionResult.successful());
		assertUnresolved(adapter, tamperedId,
				UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH);
		assertEquals(0L, cache.stats().hits());

		// 6. Unknown entry probe policy on provenance.
		final TestIdentifier unknownPolicyId = syntheticTest("unknown-policy");
		adapter.executionStarted(unknownPolicyId);
		agent.recordRawHit(layout.classId, SAMPLE_VM_NAME,
				layout.probesForMethod("alpha"),
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.UNKNOWN,
						layout.probeCount, 1, layout.fingerprint.value()));
		adapter.executionFinished(unknownPolicyId,
				TestExecutionResult.successful());
		assertUnresolved(adapter, unknownPolicyId,
				UnavailableReason.MISSING_LAYOUT_FINGERPRINT);
		assertEquals(0L, cache.stats().hits());

		// 7. Missing original class bytes reports INCOMPLETE with
		// INVALID_CLASS_BYTES.
		final JUnit5TiaAdapter missingBytesAdapter = JUnit5TiaAdapter.builder()
				.testRunId("missing-bytes-run").agent(agent)
				.classBytesProvider(vmName -> null).build();
		final TestIdentifier missingBytesId = syntheticTest("missing-bytes");
		missingBytesAdapter.executionStarted(missingBytesId);
		agent.recordMethodHit(layout, "alpha");
		missingBytesAdapter.executionFinished(missingBytesId,
				TestExecutionResult.successful());
		assertUnresolved(missingBytesAdapter, missingBytesId,
				UnavailableReason.INVALID_CLASS_BYTES);

		// 8. IOException from ClassBytesProvider reports INCOMPLETE.
		final JUnit5TiaAdapter ioErrorAdapter = JUnit5TiaAdapter.builder()
				.testRunId("io-error-run").agent(agent)
				.classBytesProvider(vmName -> {
					throw new IOException("simulated disk error");
				}).build();
		final TestIdentifier ioErrorId = syntheticTest("io-error");
		ioErrorAdapter.executionStarted(ioErrorId);
		agent.recordMethodHit(layout, "alpha");
		ioErrorAdapter.executionFinished(ioErrorId,
				TestExecutionResult.successful());
		assertUnresolved(ioErrorAdapter, ioErrorId,
				UnavailableReason.INVALID_CLASS_BYTES);
	}

	@Test
	void degrades_completeness_on_overlapping_tests_unstarted_finish_and_delivery_failures()
			throws IOException {
		final SampleLayout layout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		final FakeTiaAgent agent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("failure-modes").agent(agent)
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, layout.bytes)))
				.build();

		// Overlapping concurrent tests must not claim COMPLETE.
		final TestIdentifier t1 = syntheticTest("concurrent-1");
		final TestIdentifier t2 = syntheticTest("concurrent-2");
		adapter.executionStarted(t1);
		adapter.executionStarted(t2);
		agent.recordMethodHit(layout, "alpha");
		adapter.executionFinished(t1, TestExecutionResult.successful());
		adapter.executionFinished(t2, TestExecutionResult.successful());

		final InvocationEvidence inv1 = adapter
				.getInvocationEvidence(t1.getUniqueId()).orElseThrow();
		final InvocationEvidence inv2 = adapter
				.getInvocationEvidence(t2.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv1.completeness());
		assertEquals(TiaUncertaintyScope.JVM, inv1.affectedScope());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, inv2.completeness());
		assertEquals(TiaUncertaintyScope.JVM, inv2.affectedScope());

		// executionFinished without executionStarted must not claim COMPLETE.
		final TestIdentifier unstarted = syntheticTest("unstarted");
		adapter.executionFinished(unstarted, TestExecutionResult.successful());
		final InvocationEvidence unstartedInv = adapter
				.getInvocationEvidence(unstarted.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				unstartedInv.completeness());
		assertEquals(TiaUncertaintyScope.JVM, unstartedInv.affectedScope());

		// Known delivery loss yields INCOMPLETE.
		final TestIdentifier knownLossId = syntheticTest("known-loss");
		adapter.executionStarted(knownLossId);
		agent.nextOutcomeOverride = req -> makeOutcome(req,
				TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.FAILED_KNOWN_LOSS,
				TiaEvidenceCompleteness.INCOMPLETE,
				TiaUncertaintyScope.INVOCATION);
		adapter.executionFinished(knownLossId,
				TestExecutionResult.successful());
		final InvocationEvidence knownLossInv = adapter
				.getInvocationEvidence(knownLossId.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				knownLossInv.completeness());
		assertEquals(TiaUncertaintyScope.INVOCATION,
				knownLossInv.affectedScope());

		// Uncertain delivery failure yields UNKNOWN.
		final TestIdentifier uncertainId = syntheticTest("uncertain");
		adapter.executionStarted(uncertainId);
		agent.nextOutcomeOverride = req -> makeOutcome(req,
				TiaCollectionStatus.COMPLETE,
				TiaDeliveryOutcome.FAILED_UNCERTAIN,
				TiaEvidenceCompleteness.UNKNOWN,
				TiaUncertaintyScope.INVOCATION);
		adapter.executionFinished(uncertainId,
				TestExecutionResult.successful());
		final InvocationEvidence uncertainInv = adapter
				.getInvocationEvidence(uncertainId.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				uncertainInv.completeness());
		assertEquals(TiaUncertaintyScope.INVOCATION,
				uncertainInv.affectedScope());

		// Unclean interval reported by runtime degrades COMPLETE to UNKNOWN at
		// JVM scope.
		final TestIdentifier uncleanId = syntheticTest("unclean-interval");
		adapter.executionStarted(uncleanId);
		agent.nextOutcomeOverride = req -> makeOutcome(req,
				TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL,
				TiaDeliveryOutcome.DELIVERED, TiaEvidenceCompleteness.COMPLETE,
				TiaUncertaintyScope.JVM);
		adapter.executionFinished(uncleanId, TestExecutionResult.successful());
		final InvocationEvidence uncleanInv = adapter
				.getInvocationEvidence(uncleanId.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				uncleanInv.completeness());
		assertEquals(TiaUncertaintyScope.JVM, uncleanInv.affectedScope());

		// Failed pre-test drain forces non-quiescent post-test collection.
		final TestIdentifier failedDrainId = syntheticTest("failed-drain");
		agent.nextOutcomeOverride = req -> makeOutcome(req,
				TiaCollectionStatus.FAILED, TiaDeliveryOutcome.NOT_ATTEMPTED,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.JVM);
		adapter.executionStarted(failedDrainId);
		adapter.executionFinished(failedDrainId,
				TestExecutionResult.successful());
		final InvocationEvidence failedDrainInv = adapter
				.getInvocationEvidence(failedDrainId.getUniqueId())
				.orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				failedDrainInv.completeness());
		assertEquals(TiaUncertaintyScope.JVM, failedDrainInv.affectedScope());
	}

	@Test
	void invocation_completeness_combines_attempts_with_incomplete_over_unknown_over_complete()
			throws IOException {
		final SampleLayout layout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		final FakeTiaAgent agent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("combine-run").agent(agent)
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, layout.bytes)))
				.build();

		final TestIdentifier id = syntheticTest("mixed-attempts");
		// Attempt 1: UNKNOWN at JVM scope
		adapter.executionStarted(id);
		agent.nextOutcomeOverride = req -> makeOutcome(req,
				TiaCollectionStatus.NON_QUIESCENT, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.UNKNOWN, TiaUncertaintyScope.JVM);
		adapter.executionFinished(id, TestExecutionResult.failed(null));

		final InvocationEvidence afterOne = adapter
				.getInvocationEvidence(id.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.UNKNOWN, afterOne.completeness());
		assertEquals(TiaUncertaintyScope.JVM, afterOne.affectedScope());

		// Attempt 2: INCOMPLETE at INVOCATION scope -> combined must be
		// INCOMPLETE with widened JVM scope.
		adapter.executionStarted(id);
		agent.recordRawHit(layout.classId, SAMPLE_VM_NAME,
				layout.probesForMethod("alpha"),
				TiaClassLayoutProvenance.unavailable(layout.probeCount));
		adapter.executionFinished(id, TestExecutionResult.successful());

		final InvocationEvidence afterTwo = adapter
				.getInvocationEvidence(id.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				afterTwo.completeness());
		assertEquals(TiaUncertaintyScope.JVM, afterTwo.affectedScope());
		assertEquals(2, afterTwo.attempts().size());
		assertEquals(1, afterTwo.unresolvedClasses().size());
	}

	@Test
	void class_bytes_provider_supports_classloader_directory_map_and_composite(
			@TempDir final Path tempDir) throws IOException {
		final byte[] sampleBytes = classBytesOf(SampleTargets.class);

		final ClassBytesProvider fromLoader = ClassBytesProvider
				.fromClassLoader(SampleTargets.class.getClassLoader());
		assertTrue(Arrays.equals(sampleBytes,
				fromLoader.loadClassBytes(SAMPLE_VM_NAME)));
		assertNull(fromLoader.loadClassBytes("no/such/ClassName"));

		final Path classFile = tempDir.resolve(SAMPLE_VM_NAME + ".class");
		Files.createDirectories(classFile.getParent());
		Files.write(classFile, sampleBytes);
		final ClassBytesProvider fromDir = ClassBytesProvider
				.fromDirectory(tempDir);
		assertTrue(Arrays.equals(sampleBytes,
				fromDir.loadClassBytes(SAMPLE_VM_NAME)));
		assertNull(fromDir.loadClassBytes("../../etc/passwd"));
		assertNull(fromDir.loadClassBytes("missing/Class"));

		final byte[] mutableBytes = new byte[] { 1, 2, 3 };
		final ClassBytesProvider mapProvider = ClassBytesProvider
				.fromMap(Map.of("in/Mem", mutableBytes));
		mutableBytes[0] = 99;
		final ClassBytesProvider composite = ClassBytesProvider
				.composite(vmName -> null, mapProvider, fromDir);
		assertTrue(Arrays.equals(new byte[] { 1, 2, 3 },
				composite.loadClassBytes("in/Mem")));
		assertTrue(Arrays.equals(sampleBytes,
				composite.loadClassBytes(SAMPLE_VM_NAME)));
	}

	@Test
	void records_unresolved_evidence_when_delivered_class_name_is_null_and_enforces_complete_scope_invariant()
			throws IOException {
		final SampleLayout layout = inspectLayout(SampleTargets.class,
				EntryProbePolicy.NONE);
		final FakeTiaAgent agent = new FakeTiaAgent(TiaEntryProbePolicy.NONE);
		final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
				.testRunId("null-name-run").agent(agent)
				.classBytesProvider(ClassBytesProvider
						.fromMap(Map.of(SAMPLE_VM_NAME, layout.bytes)))
				.build();

		final TestIdentifier id = syntheticTest("null-class-name");
		adapter.executionStarted(id);
		agent.nextRawListenerHit = listener -> listener.onClassHits(
				layout.classId, null, layout.probesForMethod("alpha"),
				layout.provenance());
		adapter.executionFinished(id, TestExecutionResult.successful());

		final InvocationEvidence inv = adapter
				.getInvocationEvidence(id.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv.completeness());
		assertEquals(TiaUncertaintyScope.INVOCATION, inv.affectedScope());
		assertEquals(1, inv.unresolvedClasses().size());
		assertEquals(UnavailableReason.CLASS_NAME_MISMATCH,
				inv.unresolvedClasses().get(0).reason());

		final TiaCollectionOutcome completeOutcome = makeOutcome(
				TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.COMPLETE, null);
		assertThrows(IllegalArgumentException.class,
				() -> new AttemptEvidence("r", "inv", "att-1", 1,
						TestAttemptOutcome.SUCCESSFUL,
						TiaEvidenceCompleteness.COMPLETE,
						TiaUncertaintyScope.JVM, completeOutcome, Map.of(),
						List.of()));
		final AttemptEvidence validAttempt = new AttemptEvidence("r", "inv",
				"att-1", 1, TestAttemptOutcome.SUCCESSFUL,
				TiaEvidenceCompleteness.COMPLETE, null, completeOutcome,
				Map.of(), List.of());
		assertThrows(IllegalArgumentException.class,
				() -> new InvocationEvidence("r", "inv", "d",
						List.of(validAttempt), Map.of(), List.of(),
						TiaEvidenceCompleteness.COMPLETE,
						TiaUncertaintyScope.INVOCATION));
	}

	@Test
	void class_evidence_merge_unions_hits_fragments_and_tracks_entry_availability() {
		final ClassIdentity id = new ClassIdentity(42L, "com/example/Foo");
		final MethodId m1 = new MethodId("a", "()V");
		final MethodId m2 = new MethodId("b", "()V");
		final ClassEvidence first = new ClassEvidence(id, Set.of(m1),
				Set.of(10), Map.of("com/example/CalleeKt", Set.of(100)),
				Set.of(m1), true);
		final ClassEvidence second = new ClassEvidence(
				id, Set.of(m2), Set.of(20), Map.of("com/example/CalleeKt",
						Set.of(101), "com/example/OtherKt", Set.of(200)),
				Set.of(), false);

		final ClassEvidence merged = first.merge(second);
		assertEquals(Set.of(m1, m2), merged.hitMethods());
		assertEquals(Set.of(10, 20), merged.hitLines());
		assertEquals(
				Map.of("com/example/CalleeKt", Set.of(100, 101),
						"com/example/OtherKt", Set.of(200)),
				merged.hitFragments());
		assertEquals(Set.of(m1), merged.enteredMethods());
		assertFalse(merged.entryEvidenceAvailable());

		final ClassEvidence fragmentOnly = new ClassEvidence(id, Set.of(),
				Set.of(), Map.of("com/example/CalleeKt", Set.of(42)), Set.of(),
				false);
		assertTrue(fragmentOnly.hasHits());
		assertEquals(Map.of("com/example/CalleeKt", Set.of(42)),
				fragmentOnly.merge(new ClassEvidence(id, Set.of(), Set.of(),
						Set.of(), false)).hitFragments());
		assertEquals(Map.of("com/example/CalleeKt", Set.of(42)),
				new ClassEvidence(id, Set.of(), Set.of(), Set.of(), false)
						.merge(fragmentOnly).hitFragments());

		// Validation checks on hitFragments
		assertThrows(NullPointerException.class, () -> new ClassEvidence(id,
				Set.of(), Set.of(), null, Set.of(), false));
		assertThrows(IllegalArgumentException.class, () -> new ClassEvidence(id,
				Set.of(), Set.of(), Map.of("", Set.of(1)), Set.of(), false));
		assertThrows(IllegalArgumentException.class,
				() -> new ClassEvidence(id, Set.of(), Set.of(),
						Map.of("com/example/CalleeKt", Set.of()), Set.of(),
						false));
		assertThrows(IllegalArgumentException.class,
				() -> new ClassEvidence(id, Set.of(), Set.of(),
						Map.of("com/example/CalleeKt", Set.of(-1)), Set.of(),
						false));

		// AttemptEvidence and InvocationEvidence propagate hitFragments
		final TiaCollectionOutcome completeOutcome = makeOutcome(
				TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),
				TiaCollectionStatus.COMPLETE, TiaDeliveryOutcome.DELIVERED,
				TiaEvidenceCompleteness.COMPLETE, null);
		final AttemptEvidence att1 = new AttemptEvidence("r", "inv", "att-1", 1,
				TestAttemptOutcome.FAILED, TiaEvidenceCompleteness.COMPLETE,
				null, completeOutcome, Map.of(id, first), List.of());
		final AttemptEvidence att2 = new AttemptEvidence("r", "inv", "att-2", 2,
				TestAttemptOutcome.SUCCESSFUL, TiaEvidenceCompleteness.COMPLETE,
				null, completeOutcome, Map.of(id, second), List.of());
		assertEquals(Set.of(100), att1.hitFragments("com/example/CalleeKt"));
		assertEquals(Set.of(), att1.hitFragments("com/example/MissingKt"));
		assertEquals(Map.of("com/example/CalleeKt", Set.of(100)),
				att1.hitFragmentsByClass());

		final InvocationEvidence inv = InvocationEvidence.fromAttempts("r",
				"inv", "d", List.of(att1, att2));
		assertEquals(Set.of(100, 101),
				inv.hitFragments("com/example/CalleeKt"));
		assertEquals(Set.of(200), inv.hitFragments("com/example/OtherKt"));
		assertEquals(Set.of(), inv.hitFragments("com/example/MissingKt"));
		assertEquals(
				Map.of("com/example/CalleeKt", Set.of(100, 101),
						"com/example/OtherKt", Set.of(200)),
				inv.hitFragmentsByClass());
	}

	private static void assertUnresolved(final JUnit5TiaAdapter adapter,
			final TestIdentifier id, final UnavailableReason expectedReason) {
		final InvocationEvidence inv = adapter
				.getInvocationEvidence(id.getUniqueId()).orElseThrow();
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE, inv.completeness());
		assertEquals(TiaUncertaintyScope.INVOCATION, inv.affectedScope());
		assertTrue(inv.unionClassEvidence().isEmpty());
		assertEquals(1, inv.unresolvedClasses().size());
		final UnresolvedClassEvidence unresolved = inv.unresolvedClasses()
				.get(0);
		assertEquals(expectedReason, unresolved.reason());
		assertEquals(SAMPLE_VM_NAME, unresolved.className());
	}

	private static InvocationEvidence findByMethodName(
			final JUnit5TiaAdapter adapter, final String methodName) {
		for (final InvocationEvidence inv : adapter.getInvocationEvidence()
				.values()) {
			if (inv.invocationId().contains(methodName)) {
				return inv;
			}
		}
		throw new AssertionError("No invocation found matching " + methodName
				+ " in " + adapter.getInvocationEvidence().keySet());
	}

	private static void assertContainsMethodName(final Set<MethodId> methods,
			final String expectedName) {
		for (final MethodId m : methods) {
			if (expectedName.equals(m.name())) {
				return;
			}
		}
		throw new AssertionError(
				"Expected method " + expectedName + " in " + methods);
	}

	private static void assertDoesNotContainMethodName(
			final Set<MethodId> methods, final String forbiddenName) {
		for (final MethodId m : methods) {
			if (forbiddenName.equals(m.name())) {
				throw new AssertionError("Did not expect method "
						+ forbiddenName + " in " + methods);
			}
		}
	}

	private static void execute(final JUnit5TiaAdapter adapter,
			final org.junit.platform.engine.DiscoverySelector selector) {
		final LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder
				.request().filters(includeEngines("junit-jupiter"))
				.selectors(selector).build();
		final Launcher launcher = LauncherFactory.create();
		launcher.registerTestExecutionListeners(adapter);
		launcher.execute(request);
	}

	private static TestIdentifier syntheticTest(final String name) {
		final UniqueId uid = UniqueId.forEngine("synthetic").append("test",
				name);
		return TestIdentifier.from(new AbstractTestDescriptor(uid, name) {
			@Override
			public Type getType() {
				return Type.TEST;
			}
		});
	}

	private static byte[] classBytesOf(final Class<?> type) throws IOException {
		final String resource = "/" + type.getName().replace('.', '/')
				+ ".class";
		try (InputStream in = type.getResourceAsStream(resource)) {
			assertNotNull(in, "Resource not found: " + resource);
			return InputStreams.readFully(in);
		}
	}

	private static SampleLayout inspectLayout(final Class<?> type,
			final EntryProbePolicy policy) throws IOException {
		final byte[] bytes = classBytesOf(type);
		final long classId = CRC64.classId(bytes);
		final ProbeLayoutFingerprint fp = ProbeLayoutFingerprint.compute(bytes,
				policy);
		final Map<String, List<Integer>> probesByMethod = new LinkedHashMap<>();
		final int[] total = new int[1];
		final ClassReader reader = InstrSupport.classReaderFor(bytes);
		final ClassProbesVisitor visitor = new ClassProbesVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				final List<Integer> ids = new ArrayList<>();
				probesByMethod.put(name, ids);
				return new MethodProbesVisitor() {
					@Override
					public void visitProbe(final int probeId) {
						ids.add(Integer.valueOf(probeId));
					}

					@Override
					public void visitJumpInsnWithProbe(final int opcode,
							final Label label, final int probeId,
							final org.jacoco.core.internal.flow.IFrame frame) {
						ids.add(Integer.valueOf(probeId));
					}

					@Override
					public void visitInsnWithProbe(final int opcode,
							final int probeId) {
						ids.add(Integer.valueOf(probeId));
					}
				};
			}

			@Override
			public void visitTotalProbeCount(final int count) {
				total[0] = count;
			}
		};
		reader.accept(new ClassProbesAdapter(visitor, false), 0);
		return new SampleLayout(bytes, classId,
				type.getName().replace('.', '/'), total[0], fp,
				TiaEntryProbePolicy.valueOf(policy.name()), probesByMethod);
	}

	private record SampleLayout(byte[] bytes, long classId, String vmName,
			int probeCount, ProbeLayoutFingerprint fingerprint,
			TiaEntryProbePolicy spiPolicy,
			Map<String, List<Integer>> probesByMethod) {

		boolean[] probesForMethod(final String methodName) {
			final boolean[] probes = new boolean[probeCount];
			final List<Integer> ids = probesByMethod.get(methodName);
			assertNotNull(ids, "No probes recorded for method " + methodName);
			assertFalse(ids.isEmpty(),
					"Expected at least one probe for " + methodName);
			for (final int id : ids) {
				probes[id] = true;
			}
			return probes;
		}

		TiaClassLayoutProvenance provenance() {
			return TiaClassLayoutProvenance.of(spiPolicy, probeCount,
					fingerprint.version(), fingerprint.value());
		}

	}

	private static TiaCollectionOutcome makeOutcome(
			final TiaCollectionRequest req, final TiaCollectionStatus status,
			final TiaDeliveryOutcome delivery,
			final TiaEvidenceCompleteness completeness,
			final TiaUncertaintyScope affectedScope) {
		final long now = System.currentTimeMillis();
		final TiaEvidenceMetadata metadata = new TiaEvidenceMetadata(1L,
				"fake-session", "fake-jvm", req.getTestRunId(),
				req.getInvocationId(), req.getAttemptId(), now, now,
				req.getScope(), req.isQuiescent(), true, 0, JaCoCo.VERSION,
				JaCoCo.COMMITID, TiaEntryProbePolicy.NONE,
				ProbeLayoutFingerprint.CURRENT_VERSION);
		final TiaEvidenceSnapshot snapshot = status == TiaCollectionStatus.FAILED
				? null
				: new TiaEvidenceSnapshot(metadata, Collections.emptyList());
		return new TiaCollectionOutcome(status, delivery, completeness,
				affectedScope, snapshot, metadata, null);
	}

	private static final class FakeTiaAgent implements ITiaAgent {

		private final TiaEntryProbePolicy policy;
		private final List<TiaClassHits> pendingHits = new ArrayList<>();
		private long seq;
		private String sessionId = "fake-session";
		private java.util.function.Function<TiaCollectionRequest, TiaCollectionOutcome> nextOutcomeOverride;
		private java.util.function.Consumer<ITiaEvidenceListener> nextRawListenerHit;

		FakeTiaAgent(final TiaEntryProbePolicy policy) {
			this.policy = policy;
		}

		void recordMethodHit(final SampleLayout layout,
				final String methodName) {
			recordRawHit(layout.classId, layout.vmName,
					layout.probesForMethod(methodName), layout.provenance());
		}

		void recordRawHit(final long classId, final String vmName,
				final boolean[] probes,
				final TiaClassLayoutProvenance provenance) {
			pendingHits
					.add(new TiaClassHits(classId, vmName, probes, provenance));
		}

		@Override
		public String getVersion() {
			return JaCoCo.VERSION;
		}

		@Override
		public String getCommitId() {
			return JaCoCo.COMMITID;
		}

		@Override
		public String getSessionId() {
			return sessionId;
		}

		@Override
		public void setSessionId(final String id) {
			this.sessionId = id;
		}

		@Override
		public String getJvmId() {
			return "fake-jvm-1";
		}

		@Override
		public TiaEntryProbePolicy getEntryProbePolicy() {
			return policy;
		}

		@Override
		public TiaCollectionOutcome collectHitsAndReset(
				final TiaCollectionRequest request,
				final ITiaEvidenceListener listener) {
			if (nextOutcomeOverride != null) {
				final var override = nextOutcomeOverride;
				nextOutcomeOverride = null;
				pendingHits.clear();
				return override.apply(request);
			}
			final List<TiaClassHits> captured = new ArrayList<>(pendingHits);
			pendingHits.clear();
			final long now = System.currentTimeMillis();
			final TiaEvidenceMetadata metadata = new TiaEvidenceMetadata(++seq,
					sessionId, getJvmId(), request.getTestRunId(),
					request.getInvocationId(), request.getAttemptId(), now, now,
					request.getScope(), request.isQuiescent(), true,
					captured.size(), JaCoCo.VERSION, JaCoCo.COMMITID, policy,
					ProbeLayoutFingerprint.CURRENT_VERSION);
			final TiaEvidenceSnapshot snapshot = new TiaEvidenceSnapshot(
					metadata, captured);
			snapshot.accept(listener);
			if (nextRawListenerHit != null) {
				final var raw = nextRawListenerHit;
				nextRawListenerHit = null;
				raw.accept(listener);
			}
			final TiaCollectionStatus status = request.isQuiescent()
					? TiaCollectionStatus.COMPLETE
					: TiaCollectionStatus.NON_QUIESCENT;
			final TiaEvidenceCompleteness completeness = request.isQuiescent()
					? TiaEvidenceCompleteness.COMPLETE
					: TiaEvidenceCompleteness.UNKNOWN;
			final TiaUncertaintyScope affectedScope = request.isQuiescent()
					? null
					: request.getScope()
							.widenToAtLeast(TiaUncertaintyScope.JVM);
			return new TiaCollectionOutcome(status,
					TiaDeliveryOutcome.DELIVERED, completeness, affectedScope,
					snapshot, metadata, null);
		}

		@Override
		public TiaEvidenceSnapshot captureHitsAndReset(
				final TiaCollectionRequest request) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<TiaEvidenceSnapshot> getPendingSnapshots() {
			return Collections.emptyList();
		}

		@Override
		public TiaEvidenceSnapshot getPendingSnapshot(final long snapshotId) {
			return null;
		}

		@Override
		public TiaCollectionOutcome acknowledgeDelivery(final long snapshotId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public TiaCollectionOutcome recordKnownLoss(final long snapshotId,
				final Throwable cause) {
			throw new UnsupportedOperationException();
		}

		@Override
		public TiaCollectionOutcome recordUncertainDelivery(
				final long snapshotId, final Throwable cause) {
			throw new UnsupportedOperationException();
		}

	}

}
