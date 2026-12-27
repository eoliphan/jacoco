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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.launcher.EngineFilter.includeEngines;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.jacoco.agent.AgentJar;
import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaRT;
import org.jacoco.tia.AttemptEvidence;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.ClassIdentity;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.EvidenceReconciler;
import org.jacoco.tia.ExpectedExecution;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.JvmReport;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ReconciledInvocationEvidence;
import org.jacoco.tia.ReconciledRunEvidence;
import org.jacoco.tia.ScopeTarget;
import org.jacoco.tia.ScopedEvidence;
import org.jacoco.tia.TiaEvidenceCollector;
import org.jacoco.tia.attribution.fixtures.java.JavaAnnotatedFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaAsyncFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaAsyncWorker;
import org.jacoco.tia.attribution.fixtures.java.JavaConstantConsumer;
import org.jacoco.tia.attribution.fixtures.java.JavaImplicitExceptionFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaInlinedConstants;
import org.jacoco.tia.attribution.fixtures.java.JavaLateSpilloverWorker;
import org.jacoco.tia.attribution.fixtures.java.JavaOrderRecord;
import org.jacoco.tia.attribution.fixtures.java.JavaRuntimeConstants;
import org.jacoco.tia.attribution.fixtures.java.JavaSharedInitFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaSourceOnlyAnnotation;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAnnotationsFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAsyncFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAsyncWorkerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinConstantConsumerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinImplicitExceptionFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlineCalleeKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlineCallerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlinedConstants;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinLateSpilloverWorkerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinMetricRecord;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinRuntimeConstants;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinSharedInitFixture;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinSourceMarker;
import org.jacoco.tia.junit5.InvocationIdentityResolver;
import org.jacoco.tia.junit5.JUnit5TiaAdapter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * End-to-end standalone attribution verification over a declared Java and
 * Kotlin fixture corpus executed against the packaged shaded
 * {@code jacocoagent.jar} without an external selector (issue #52).
 *
 * <p>
 * Exercises shared initialization, compile-time inlined vs runtime constants,
 * Java and Kotlin records, {@code @Generated} vs source-only annotations,
 * joined and late/spillover async work, implicit exceptions, and cross-class
 * Kotlin inline fragments, comparing against three separate references:
 * </p>
 * <ol>
 * <li>{@link StandardCoverageReference} (stock {@code Analyzer} under standard
 * coverage filters)</li>
 * <li>{@link KotlinFragmentReference} (stock pre-filter SMAP inline
 * fragments)</li>
 * <li>{@link AttributionCorpusVerifier} (independent per-invocation expected
 * dependency specs and explicit {@link SelectorResponsibility} records)</li>
 * </ol>
 */
class AttributionCorpusIntegrationTest {

	private static final String FIXTURE_PACKAGE_PREFIX = "org/jacoco/tia/attribution/fixtures/";

	@Test
	void packaged_agent_verifies_java_and_kotlin_attribution_corpus_under_selective()
			throws Exception {
		runSubprocess(EntryProbePolicy.SELECTIVE);
	}

	@Test
	void packaged_agent_verifies_java_and_kotlin_attribution_corpus_under_none()
			throws Exception {
		runSubprocess(EntryProbePolicy.NONE);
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
			final String includes = "org.jacoco.tia.attribution.fixtures.*";
			final String agentArg = "-javaagent:" + agentJar.getAbsolutePath()
					+ "=output=none,dumponexit=false,sessionid=tia-attr-corpus-"
					+ policy.name() + ",includes=" + includes + ",entryprobes="
					+ entryProbes;
			final ProcessBuilder pb = new ProcessBuilder(javaBin, agentArg,
					"-cp", childClasspath, SubprocessRunner.class.getName(),
					policy.name(), agentJar.getAbsolutePath());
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
			assertEquals(0, exit, "Attribution corpus subprocess failed for "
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

	// =========================================================================
	// JUnit 5 fixture test suites executed inside the packaged-agent JVM
	// =========================================================================

	static volatile SharedSetupHook sharedSetupHook;
	static volatile CountDownLatch javaLateGate;
	static volatile CountDownLatch javaLateDone;
	static volatile CountDownLatch kotlinLateGate;
	static volatile CountDownLatch kotlinLateDone;

	@FunctionalInterface
	interface SharedSetupHook {
		void onSharedSetupComplete(String containerId, String observationId);
	}

	public static class JavaSharedInitSuite {

		@BeforeAll
		static void setUpSharedContainer() {
			JavaSharedInitFixture.prepareContainerSetup(3);
			if (sharedSetupHook != null) {
				sharedSetupHook.onSharedSetupComplete("container-java-shared",
						"obs-java-shared-setup");
			}
		}

		@Test
		void javaSharedInitConsumerA() {
			final String result = JavaSharedInitFixture.lookupForConsumerA(1);
			if (!"A:alpha:30".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void javaSharedInitConsumerB() {
			final String result = JavaSharedInitFixture.lookupForConsumerB(2);
			if (!"B:beta:30".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

	}

	public static class KotlinSharedInitSuite {

		@BeforeAll
		static void setUpSharedContainer() {
			KotlinSharedInitFixture.prepareContainerSetup(4);
			if (sharedSetupHook != null) {
				sharedSetupHook.onSharedSetupComplete("container-kotlin-shared",
						"obs-kotlin-shared-setup");
			}
		}

		@Test
		void kotlinSharedInitConsumerA() {
			final String result = KotlinSharedInitFixture.readForConsumerA(1);
			if (!"KA:kt-alpha:40".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void kotlinSharedInitConsumerB() {
			final String result = KotlinSharedInitFixture.readForConsumerB(2);
			if (!"KB:kt-beta:40".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

	}

	public static class CoreCorpusSuite {

		@Test
		void javaInlinedConstantTest() {
			final String result = JavaConstantConsumer.applyInlinedTax(200);
			if (!"JAVA_INLINED_V1:234".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void javaRuntimeConstantTest() {
			final int result = JavaConstantConsumer.applyRuntimeFactor(10);
			if (result != 130) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void kotlinInlinedConstantTest() {
			final String result = KotlinConstantConsumerKt
					.applyKotlinInlinedMultiplier(6);
			if (!"KT_INLINED_V1:42".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void kotlinRuntimeConstantTest() {
			final int result = KotlinConstantConsumerKt
					.applyKotlinRuntimeOffset(10);
			if (result != 39) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void javaRecordTest() {
			final JavaOrderRecord rec = new JavaOrderRecord("SKU-1", 3);
			final JavaOrderRecord same = new JavaOrderRecord("SKU-1", 3);
			if (!"SKU-1".equals(rec.sku()) || rec.quantity() != 3
					|| !rec.equals(same) || rec.hashCode() != same.hashCode()
					|| !rec.toString().contains("SKU-1")
					|| rec.totalCents(500) != 1500) {
				throw new AssertionError("Unexpected record behavior");
			}
		}

		@Test
		void kotlinRecordTest() {
			final KotlinMetricRecord rec = new KotlinMetricRecord("latency",
					42);
			final KotlinMetricRecord same = new KotlinMetricRecord("latency",
					42);
			if (!"latency".equals(rec.key()) || rec.score() != 42
					|| !rec.equals(same) || rec.hashCode() != same.hashCode()
					|| !rec.toString().contains("latency")
					|| rec.weightedScore(2) != 84) {
				throw new AssertionError("Unexpected Kotlin record behavior");
			}
		}

		@Test
		void javaGeneratedAnnotationTest() {
			if (JavaAnnotatedFixture.generatedCompute(5) != 16) {
				throw new AssertionError("Unexpected generatedCompute result");
			}
		}

		@Test
		void javaSourceAnnotationTest() {
			if (JavaAnnotatedFixture.sourceAnnotatedCompute(8) != 50) {
				throw new AssertionError(
						"Unexpected sourceAnnotatedCompute result");
			}
		}

		@Test
		void kotlinGeneratedAnnotationTest() {
			if (KotlinAnnotationsFixtureKt.kotlinGeneratedTransform(5) != 21) {
				throw new AssertionError(
						"Unexpected kotlinGeneratedTransform result");
			}
		}

		@Test
		void kotlinSourceAnnotationTest() {
			if (KotlinAnnotationsFixtureKt
					.kotlinSourceMarkedTransform(8) != 27) {
				throw new AssertionError(
						"Unexpected kotlinSourceMarkedTransform result");
			}
		}

		@Test
		void javaJoinedAsyncTest() throws Exception {
			if (JavaAsyncFixture.runJoinedAsync(4) != 18) {
				throw new AssertionError("Unexpected Java async result");
			}
		}

		@Test
		void kotlinJoinedAsyncTest() {
			if (KotlinAsyncFixtureKt.runKotlinJoinedAsync(4) != 33) {
				throw new AssertionError("Unexpected Kotlin async result");
			}
		}

		@Test
		void javaImplicitNullPointerTest() {
			try {
				JavaImplicitExceptionFixture.dereferenceNull(null);
				throw new AssertionError("Expected NullPointerException");
			} catch (final NullPointerException expected) {
				// Implicit exception before standard probe
			}
		}

		@Test
		void javaImplicitDivideByZeroTest() {
			try {
				JavaImplicitExceptionFixture.divideByZero(10, 0);
				throw new AssertionError("Expected ArithmeticException");
			} catch (final ArithmeticException expected) {
				// Implicit exception before standard probe
			}
		}

		@Test
		void kotlinImplicitArrayBoundsTest() {
			try {
				KotlinImplicitExceptionFixtureKt
						.readKotlinArrayElement(new int[0], 3);
				throw new AssertionError(
						"Expected ArrayIndexOutOfBoundsException");
			} catch (final ArrayIndexOutOfBoundsException expected) {
				// Implicit exception before standard probe
			}
		}

		@Test
		void kotlinImplicitDivideByZeroTest() {
			try {
				KotlinImplicitExceptionFixtureKt.divideKotlinNumbers(10, 0);
				throw new AssertionError("Expected ArithmeticException");
			} catch (final ArithmeticException expected) {
				// Implicit exception before standard probe
			}
		}

		@Test
		void kotlinInlineFragmentsTest() {
			final int underLimit = KotlinInlineCallerKt
					.runKotlinInlinedPipeline(5);
			final int clamped = KotlinInlineCallerKt
					.runKotlinInlinedPipeline(20);
			if (underLimit != 13 || clamped != 25) {
				throw new AssertionError("Unexpected inline pipeline results: "
						+ underLimit + ", " + clamped);
			}
		}

		@Test
		void kotlinNonInlinedIsolationTest() {
			if (KotlinInlineCallerKt.runKotlinNonInlinedPath(5) != 32) {
				throw new AssertionError("Unexpected non-inlined result");
			}
		}

		@Test
		void javaRecordDeliberatelyOmittedDependencyTest() {
			final JavaOrderRecord rec = new JavaOrderRecord("SKU-OMIT", 2);
			if (!"SKU-OMIT".equals(rec.sku())) {
				throw new AssertionError("Unexpected sku");
			}
			// Deliberately omits calling totalCents(...) to test miss reporting
		}

	}

	public static class LateSpilloverSuite {

		@Test
		void javaUnjoinedLateAsyncTest() {
			JavaAsyncFixture.launchUnjoinedLateWork(7, javaLateGate,
					javaLateDone);
		}

		@Test
		void kotlinUnjoinedLateAsyncTest() {
			KotlinAsyncFixtureKt.launchKotlinUnjoinedLateWork(7, kotlinLateGate,
					kotlinLateDone);
		}

		@Test
		void bystanderInSameJvmTest() {
			if (JavaAnnotatedFixture.sourceAnnotatedCompute(1) != 43) {
				throw new AssertionError("Unexpected bystander result");
			}
		}

	}

	// =========================================================================
	// Subprocess runner attached to packaged shaded jacocoagent.jar
	// =========================================================================

	/**
	 * Entry point executed inside the forked JVM attached to the packaged
	 * shaded {@code jacocoagent.jar}.
	 */
	public static final class SubprocessRunner {

		private static final String JAVA_SHARED = vm(
				JavaSharedInitFixture.class);
		private static final String JAVA_INLINED_CONST = vm(
				JavaInlinedConstants.class);
		private static final String JAVA_RUNTIME_CONST = vm(
				JavaRuntimeConstants.class);
		private static final String JAVA_CONST_CONSUMER = vm(
				JavaConstantConsumer.class);
		private static final String JAVA_RECORD = vm(JavaOrderRecord.class);
		private static final String JAVA_ANNOTATED = vm(
				JavaAnnotatedFixture.class);
		private static final String JAVA_SOURCE_ANNO = vm(
				JavaSourceOnlyAnnotation.class);
		private static final String JAVA_ASYNC = vm(JavaAsyncFixture.class);
		private static final String JAVA_ASYNC_WORKER = vm(
				JavaAsyncWorker.class);
		private static final String JAVA_LATE_WORKER = vm(
				JavaLateSpilloverWorker.class);
		private static final String JAVA_IMPLICIT = vm(
				JavaImplicitExceptionFixture.class);

		private static final String KOTLIN_SHARED = vm(
				KotlinSharedInitFixture.class);
		private static final String KOTLIN_INLINED_CONST = vm(
				KotlinInlinedConstants.class);
		private static final String KOTLIN_RUNTIME_CONST = vm(
				KotlinRuntimeConstants.class);
		private static final String KOTLIN_CONST_CONSUMER = vm(
				KotlinConstantConsumerKt.class);
		private static final String KOTLIN_RECORD = vm(
				KotlinMetricRecord.class);
		private static final String KOTLIN_ANNOTATED = vm(
				KotlinAnnotationsFixtureKt.class);
		private static final String KOTLIN_SOURCE_ANNO = vm(
				KotlinSourceMarker.class);
		private static final String KOTLIN_ASYNC = vm(
				KotlinAsyncFixtureKt.class);
		private static final String KOTLIN_ASYNC_WORKER = vm(
				KotlinAsyncWorkerKt.class);
		private static final String KOTLIN_LATE_WORKER = vm(
				KotlinLateSpilloverWorkerKt.class);
		private static final String KOTLIN_IMPLICIT = vm(
				KotlinImplicitExceptionFixtureKt.class);
		private static final String KOTLIN_INLINE_CALLEE = vm(
				KotlinInlineCalleeKt.class);
		private static final String KOTLIN_INLINE_CALLER = vm(
				KotlinInlineCallerKt.class);

		/**
		 * Exact original source lines in {@code KotlinInlineCallee.kt} executed
		 * by {@code kotlinInlineFragmentsTest}, declared independently of SMAP
		 * cache internals.
		 */
		private static final Set<Integer> EXPECTED_KOTLIN_INLINE_CALLEE_LINES = Set
				.of(20, 21, 25, 26, 28);

		public static void main(final String[] args) throws Exception {
			final EntryProbePolicy policy = EntryProbePolicy.valueOf(args[0]);
			final String expectedAgentJarPath = new File(args[1])
					.getCanonicalPath();

			verifyPackagedAgentLoaded(policy, expectedAgentJarPath);

			final ITiaAgent realAgent = TiaRT.getAgent();
			final RecordingTiaAgent recordingAgent = new RecordingTiaAgent(
					realAgent);
			final ClassBytesProvider classBytes = ClassBytesProvider
					.fromClassLoader(SubprocessRunner.class.getClassLoader());
			final ProbeMappingCache tiaCache = new ProbeMappingCache();
			final TiaEvidenceCollector sharedCollector = new TiaEvidenceCollector(
					tiaCache, classBytes, FilterPolicy.TIA_SAFE,
					vmName -> vmName.startsWith(FIXTURE_PACKAGE_PREFIX));

			// =================================================================
			// Run 1: Clean quiescent Java + Kotlin corpus run
			// =================================================================
			final String mainRunId = "corpus-quiescent-" + policy.name();
			final List<ScopedEvidence> capturedShared = new ArrayList<>();
			sharedSetupHook = (containerId, obsId) -> capturedShared
					.add(sharedCollector.collectSharedEvidence(recordingAgent,
							mainRunId, obsId,
							ScopeTarget.container(containerId), true));

			final JUnit5TiaAdapter mainAdapter = JUnit5TiaAdapter.builder()
					.testRunId(mainRunId).agent(recordingAgent).cache(tiaCache)
					.filterPolicy(FilterPolicy.TIA_SAFE)
					.classBytesProvider(classBytes)
					.classNameFilter(
							vmName -> vmName.startsWith(FIXTURE_PACKAGE_PREFIX))
					.invocationIdentityResolver(
							InvocationIdentityResolver.byUniqueId())
					.build();

			// Drain any JVM startup noise before starting the corpus suites.
			sharedCollector.drainBeforeAttempt(realAgent, mainRunId, true);

			executeSuite(mainAdapter, JavaSharedInitSuite.class);
			executeSuite(mainAdapter, KotlinSharedInitSuite.class);
			executeSuite(mainAdapter, CoreCorpusSuite.class);
			sharedSetupHook = null;

			final String mainJvmId = resolveJvmId(
					mainAdapter.getAttemptEvidence());
			final EvidenceReconciler mainReconciler = new EvidenceReconciler(
					mainRunId);
			final Map<String, String> uniqueIdByMethod = new LinkedHashMap<>();

			for (final AttemptEvidence attempt : mainAdapter
					.getAttemptEvidence()) {
				final String methodName = extractMethodName(
						attempt.invocationId());
				uniqueIdByMethod.put(methodName, attempt.invocationId());
				final String containerId = containerForMethod(methodName);
				mainReconciler.expect(new ExpectedExecution(
						attempt.invocationId(), containerId, mainJvmId));
				mainReconciler.recordAttempt(attempt);
			}
			for (final ScopedEvidence shared : capturedShared) {
				mainReconciler.recordScopedEvidence(shared);
			}
			mainReconciler.recordJvmReport(JvmReport.exitedClean(mainJvmId));
			final ReconciledRunEvidence mainRun = mainReconciler.reconcile();

			// 1A. Verify independent per-invocation attribution specs (Ref #3)
			final List<ExpectedInvocationSpec> mainSpecs = buildMainCorpusSpecs(
					uniqueIdByMethod, policy);
			final AttributionCorpusVerifier.VerificationReport mainReport = AttributionCorpusVerifier
					.verify(mainRun, mainSpecs);
			if (!mainReport.passed()) {
				throw new AssertionError("Main corpus verification failed:\n"
						+ mainReport.formatSummary());
			}
			if (mainReport.selectorResponsibilityCount() < 6) {
				throw new AssertionError(
						"Expected >= 6 recorded selector responsibilities, got "
								+ mainReport.selectorResponsibilityCount()
								+ ":\n" + mainReport.formatSummary());
			}
			// Verify selector responsibilities are never counted as attribution
			// passes.
			int declaredRuntimeDeps = 0;
			for (final ExpectedInvocationSpec s : mainSpecs) {
				declaredRuntimeDeps += s.expectedRuntimeDependencies().size();
			}
			if (mainReport.attributedCount() != declaredRuntimeDeps) {
				throw new AssertionError(
						"attributedCount (" + mainReport.attributedCount()
								+ ") must equal declared runtime dependencies ("
								+ declaredRuntimeDeps
								+ "), excluding selector responsibilities");
			}

			// Verify shared container isolation (Java shared setup does not
			// leak to Kotlin shared container and vice versa)
			verifySharedContainerIsolation(mainRun, uniqueIdByMethod);

			// 1B. Verify SEPARATE Standard Coverage Reference (Ref #1) and
			// SEPARATE Kotlin Fragment Reference (Ref #2) on raw packaged-agent
			// probe arrays!
			verifySeparateStandardAndFragmentReferences(recordingAgent,
					classBytes, mainRun, uniqueIdByMethod, policy);

			// 1C. Verify deliberately removed dependency is reported as a miss
			// (both real omitted-call fixture AND stripped-evidence mutations)
			verifyDeliberatelyRemovedDependenciesReportMisses(mainRun,
					uniqueIdByMethod, policy);

			// =================================================================
			// Run 2: Unjoined late/spillover async work (Java + Kotlin)
			// =================================================================
			verifyLateAsyncSpilloverRun(realAgent, recordingAgent, classBytes,
					tiaCache, sharedCollector, policy);

			System.out.println(mainReport.formatSummary());
			System.out.println("OK:" + policy.name());
		}

		private static void verifyPackagedAgentLoaded(
				final EntryProbePolicy policy,
				final String expectedAgentJarPath) throws Exception {
			if (!TiaRT.isAvailable()) {
				throw new AssertionError(
						"TiaRT is not available from packaged jacocoagent.jar");
			}
			final var codeSource = TiaRT.class.getProtectionDomain()
					.getCodeSource();
			if (codeSource == null || codeSource.getLocation() == null) {
				throw new AssertionError("TiaRT has no CodeSource location");
			}
			final String actualJarPath = new File(
					codeSource.getLocation().toURI()).getCanonicalPath();
			if (!expectedAgentJarPath.equals(actualJarPath)) {
				throw new AssertionError(
						"Expected TiaRT to load from packaged agent jar "
								+ expectedAgentJarPath + ", but loaded from "
								+ actualJarPath);
			}
			if (!policy.name()
					.equals(TiaRT.getAgent().getEntryProbePolicy().name())) {
				throw new AssertionError("Unexpected packaged agent policy: "
						+ TiaRT.getAgent().getEntryProbePolicy());
			}
		}

		private static List<ExpectedInvocationSpec> buildMainCorpusSpecs(
				final Map<String, String> ids, final EntryProbePolicy policy) {
			final List<ExpectedInvocationSpec> specs = new ArrayList<>();

			// 1. Java shared initialization
			specs.add(new ExpectedInvocationSpec(
					ids.get("javaSharedInitConsumerA"), FixtureLanguage.JAVA,
					FixtureCategory.SHARED_INIT,
					List.of(ExpectedDependency.sharedMethod(JAVA_SHARED,
							new MethodId("<clinit>", "()V")),
							ExpectedDependency.sharedMethod(JAVA_SHARED,
									new MethodId("buildInitialTable",
											"()Ljava/util/Map;")),
							ExpectedDependency.sharedMethod(JAVA_SHARED,
									new MethodId("prepareContainerSetup",
											"(I)V")),
							ExpectedDependency.directMethod(JAVA_SHARED,
									new MethodId("lookupForConsumerA",
											"(I)Ljava/lang/String;"))),
					List.of(),
					Set.of(KOTLIN_SHARED, JAVA_RECORD, JAVA_CONST_CONSUMER),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("javaSharedInitConsumerB"), FixtureLanguage.JAVA,
					FixtureCategory.SHARED_INIT,
					List.of(ExpectedDependency.sharedMethod(JAVA_SHARED,
							new MethodId("<clinit>", "()V")),
							ExpectedDependency.sharedMethod(JAVA_SHARED,
									new MethodId("buildInitialTable",
											"()Ljava/util/Map;")),
							ExpectedDependency.sharedMethod(JAVA_SHARED,
									new MethodId("prepareContainerSetup",
											"(I)V")),
							ExpectedDependency.directMethod(JAVA_SHARED,
									new MethodId("lookupForConsumerB",
											"(I)Ljava/lang/String;"))),
					List.of(),
					Set.of(KOTLIN_SHARED, JAVA_RECORD, JAVA_CONST_CONSUMER),
					TiaEvidenceCompleteness.COMPLETE));

			// 2. Kotlin shared initialization
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinSharedInitConsumerA"),
					FixtureLanguage.KOTLIN, FixtureCategory.SHARED_INIT,
					List.of(ExpectedDependency.sharedMethod(KOTLIN_SHARED,
							new MethodId("<clinit>", "()V")),
							ExpectedDependency.sharedMethod(KOTLIN_SHARED,
									new MethodId("seedInitialEntries",
											"()Ljava/util/Map;")),
							ExpectedDependency.sharedMethod(KOTLIN_SHARED,
									new MethodId("prepareContainerSetup",
											"(I)V")),
							ExpectedDependency.directMethod(KOTLIN_SHARED,
									new MethodId("readForConsumerA",
											"(I)Ljava/lang/String;"))),
					List.of(),
					Set.of(JAVA_SHARED, KOTLIN_RECORD, KOTLIN_CONST_CONSUMER),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinSharedInitConsumerB"),
					FixtureLanguage.KOTLIN, FixtureCategory.SHARED_INIT,
					List.of(ExpectedDependency.sharedMethod(KOTLIN_SHARED,
							new MethodId("<clinit>", "()V")),
							ExpectedDependency.sharedMethod(KOTLIN_SHARED,
									new MethodId("seedInitialEntries",
											"()Ljava/util/Map;")),
							ExpectedDependency.sharedMethod(KOTLIN_SHARED,
									new MethodId("prepareContainerSetup",
											"(I)V")),
							ExpectedDependency.directMethod(KOTLIN_SHARED,
									new MethodId("readForConsumerB",
											"(I)Ljava/lang/String;"))),
					List.of(),
					Set.of(JAVA_SHARED, KOTLIN_RECORD, KOTLIN_CONST_CONSUMER),
					TiaEvidenceCompleteness.COMPLETE));

			// 3. Java constants (compile-time inlined -> selector
			// responsibility; runtime constant -> direct runtime hit)
			specs.add(new ExpectedInvocationSpec(
					ids.get("javaInlinedConstantTest"), FixtureLanguage.JAVA,
					FixtureCategory.CONSTANTS,
					List.of(ExpectedDependency.directMethod(JAVA_CONST_CONSUMER,
							new MethodId("applyInlinedTax",
									"(I)Ljava/lang/String;"))),
					List.of(new SelectorResponsibility(JAVA_INLINED_CONST,
							"INLINED_TAX_RATE",
							SelectorResponsibility.Reason.COMPILE_TIME_INLINED_CONSTANT,
							"JLS 15.28 int constant inlined by javac into caller bytecode"),
							new SelectorResponsibility(JAVA_INLINED_CONST,
									"INLINED_LABEL",
									SelectorResponsibility.Reason.COMPILE_TIME_INLINED_CONSTANT,
									"JLS 15.28 String constant inlined by javac into caller bytecode")),
					Set.of(JAVA_INLINED_CONST, JAVA_RUNTIME_CONST),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("javaRuntimeConstantTest"), FixtureLanguage.JAVA,
					FixtureCategory.CONSTANTS,
					List.of(ExpectedDependency.directMethod(JAVA_CONST_CONSUMER,
							new MethodId("applyRuntimeFactor", "(I)I")),
							ExpectedDependency.directMethod(JAVA_RUNTIME_CONST,
									new MethodId("<clinit>", "()V")),
							ExpectedDependency.directMethod(JAVA_RUNTIME_CONST,
									new MethodId("computeInitialFactor",
											"()I"))),
					List.of(), Set.of(JAVA_INLINED_CONST),
					TiaEvidenceCompleteness.COMPLETE));

			// 4. Kotlin constants (const val -> selector responsibility;
			// runtime val -> direct runtime hit)
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinInlinedConstantTest"),
					FixtureLanguage.KOTLIN, FixtureCategory.CONSTANTS,
					List.of(ExpectedDependency.directMethod(
							KOTLIN_CONST_CONSUMER,
							new MethodId("applyKotlinInlinedMultiplier",
									"(I)Ljava/lang/String;"))),
					List.of(new SelectorResponsibility(KOTLIN_INLINED_CONST,
							"INLINED_MULTIPLIER",
							SelectorResponsibility.Reason.COMPILE_TIME_INLINED_CONSTANT,
							"Kotlin const val inlined by kotlinc into caller bytecode"),
							new SelectorResponsibility(KOTLIN_INLINED_CONST,
									"INLINED_TAG",
									SelectorResponsibility.Reason.COMPILE_TIME_INLINED_CONSTANT,
									"Kotlin const val String inlined by kotlinc into caller bytecode")),
					Set.of(KOTLIN_INLINED_CONST, KOTLIN_RUNTIME_CONST),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinRuntimeConstantTest"),
					FixtureLanguage.KOTLIN, FixtureCategory.CONSTANTS, List.of(
							ExpectedDependency.directMethod(
									KOTLIN_CONST_CONSUMER,
									new MethodId("applyKotlinRuntimeOffset",
											"(I)I")),
							ExpectedDependency.directMethod(
									KOTLIN_RUNTIME_CONST,
									new MethodId("<clinit>", "()V")),
							ExpectedDependency.directMethod(
									KOTLIN_RUNTIME_CONST,
									new MethodId("getRuntimeOffset", "()I")),
							ExpectedDependency.directMethod(
									KOTLIN_RUNTIME_CONST,
									new MethodId("computeInitialOffset",
											"()I"))),
					List.of(), Set.of(KOTLIN_INLINED_CONST),
					TiaEvidenceCompleteness.COMPLETE));

			// 5. Java records (TIA_SAFE retains record accessors/equals/
			// hashCode/toString alongside custom totalCents)
			specs.add(new ExpectedInvocationSpec(ids.get("javaRecordTest"),
					FixtureLanguage.JAVA, FixtureCategory.RECORDS, List.of(
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("<init>",
											"(Ljava/lang/String;I)V")),
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("sku",
											"()Ljava/lang/String;")),
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("quantity", "()I")),
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("equals",
											"(Ljava/lang/Object;)Z")),
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("hashCode", "()I")),
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("toString",
											"()Ljava/lang/String;")),
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("totalCents", "(I)I"))),
					List.of(), Set.of(KOTLIN_RECORD, JAVA_ANNOTATED),
					TiaEvidenceCompleteness.COMPLETE));

			// 6. Kotlin @JvmRecord data class: TIA_SAFE suppresses
			// RecordsFilter (retaining key() and score() which carry source
			// line numbers) while KotlinGeneratedFilter continues to filter
			// lineless data-class equals/hashCode/toString per ADR-0012.
			specs.add(new ExpectedInvocationSpec(ids.get("kotlinRecordTest"),
					FixtureLanguage.KOTLIN, FixtureCategory.RECORDS, List.of(
							ExpectedDependency.directMethod(KOTLIN_RECORD,
									new MethodId("<init>",
											"(Ljava/lang/String;I)V")),
							ExpectedDependency.directMethod(KOTLIN_RECORD,
									new MethodId("key",
											"()Ljava/lang/String;")),
							ExpectedDependency.directMethod(KOTLIN_RECORD,
									new MethodId("score", "()I")),
							ExpectedDependency.directMethod(KOTLIN_RECORD,
									new MethodId("weightedScore", "(I)I"))),
					List.of(), Set.of(JAVA_RECORD, KOTLIN_ANNOTATED),
					TiaEvidenceCompleteness.COMPLETE));

			// 7. Java annotations (@Generated retained under TIA_SAFE;
			// SOURCE-retention annotation recorded as selector responsibility)
			specs.add(new ExpectedInvocationSpec(
					ids.get("javaGeneratedAnnotationTest"),
					FixtureLanguage.JAVA, FixtureCategory.ANNOTATIONS,
					List.of(ExpectedDependency.directMethod(JAVA_ANNOTATED,
							new MethodId("generatedCompute", "(I)I"))),
					List.of(), Set.of(KOTLIN_ANNOTATED),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("javaSourceAnnotationTest"), FixtureLanguage.JAVA,
					FixtureCategory.ANNOTATIONS,
					List.of(ExpectedDependency.directMethod(JAVA_ANNOTATED,
							new MethodId("sourceAnnotatedCompute", "(I)I"))),
					List.of(new SelectorResponsibility(JAVA_SOURCE_ANNO,
							"JavaSourceOnlyAnnotation",
							SelectorResponsibility.Reason.SOURCE_RETENTION_ANNOTATION,
							"RetentionPolicy.SOURCE annotation is absent from class bytecode and runtime probes")),
					Set.of(JAVA_SOURCE_ANNO, KOTLIN_ANNOTATED),
					TiaEvidenceCompleteness.COMPLETE));

			// 8. Kotlin annotations (@KotlinGenerated retained under TIA_SAFE;
			// SOURCE-retention annotation recorded as selector responsibility)
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinGeneratedAnnotationTest"),
					FixtureLanguage.KOTLIN, FixtureCategory.ANNOTATIONS,
					List.of(ExpectedDependency.directMethod(KOTLIN_ANNOTATED,
							new MethodId("kotlinGeneratedTransform", "(I)I"))),
					List.of(), Set.of(JAVA_ANNOTATED),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinSourceAnnotationTest"),
					FixtureLanguage.KOTLIN, FixtureCategory.ANNOTATIONS,
					List.of(ExpectedDependency.directMethod(KOTLIN_ANNOTATED,
							new MethodId("kotlinSourceMarkedTransform",
									"(I)I"))),
					List.of(new SelectorResponsibility(KOTLIN_SOURCE_ANNO,
							"KotlinSourceMarker",
							SelectorResponsibility.Reason.SOURCE_RETENTION_ANNOTATION,
							"AnnotationRetention.SOURCE annotation is absent from class bytecode and runtime probes")),
					Set.of(KOTLIN_SOURCE_ANNO, JAVA_ANNOTATED),
					TiaEvidenceCompleteness.COMPLETE));

			// 9. Joined off-thread async work (Java + Kotlin)
			specs.add(new ExpectedInvocationSpec(ids.get("javaJoinedAsyncTest"),
					FixtureLanguage.JAVA, FixtureCategory.ASYNC_WORK,
					List.of(ExpectedDependency.directMethod(JAVA_ASYNC,
							new MethodId("runJoinedAsync", "(I)I")),
							ExpectedDependency.directMethod(JAVA_ASYNC_WORKER,
									new MethodId("process", "(I)I"))),
					List.of(), Set.of(KOTLIN_ASYNC_WORKER, JAVA_LATE_WORKER),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinJoinedAsyncTest"), FixtureLanguage.KOTLIN,
					FixtureCategory.ASYNC_WORK, List.of(
							ExpectedDependency.directMethod(KOTLIN_ASYNC,
									new MethodId("runKotlinJoinedAsync",
											"(I)I")),
							ExpectedDependency.directMethod(KOTLIN_ASYNC_WORKER,
									new MethodId("computeKotlinAsyncWork",
											"(I)I"))),
					List.of(), Set.of(JAVA_ASYNC_WORKER, KOTLIN_LATE_WORKER),
					TiaEvidenceCompleteness.COMPLETE));

			// 10. Implicit exceptions (Java + Kotlin): observed via
			// ENTERED_METHOD under SELECTIVE; selector responsibility under
			// NONE
			if (policy == EntryProbePolicy.SELECTIVE) {
				specs.add(new ExpectedInvocationSpec(
						ids.get("javaImplicitNullPointerTest"),
						FixtureLanguage.JAVA,
						FixtureCategory.IMPLICIT_EXCEPTIONS,
						List.of(ExpectedDependency.enteredMethod(JAVA_IMPLICIT,
								new MethodId("dereferenceNull",
										"(Ljava/lang/String;)I"))),
						List.of(), Set.of(KOTLIN_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
				specs.add(new ExpectedInvocationSpec(
						ids.get("javaImplicitDivideByZeroTest"),
						FixtureLanguage.JAVA,
						FixtureCategory.IMPLICIT_EXCEPTIONS,
						List.of(ExpectedDependency.enteredMethod(JAVA_IMPLICIT,
								new MethodId("divideByZero", "(II)I"))),
						List.of(), Set.of(KOTLIN_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
				specs.add(new ExpectedInvocationSpec(
						ids.get("kotlinImplicitArrayBoundsTest"),
						FixtureLanguage.KOTLIN,
						FixtureCategory.IMPLICIT_EXCEPTIONS,
						List.of(ExpectedDependency.enteredMethod(
								KOTLIN_IMPLICIT,
								new MethodId("readKotlinArrayElement",
										"([II)I"))),
						List.of(), Set.of(JAVA_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
				specs.add(new ExpectedInvocationSpec(
						ids.get("kotlinImplicitDivideByZeroTest"),
						FixtureLanguage.KOTLIN,
						FixtureCategory.IMPLICIT_EXCEPTIONS,
						List.of(ExpectedDependency.enteredMethod(
								KOTLIN_IMPLICIT,
								new MethodId("divideKotlinNumbers", "(II)I"))),
						List.of(), Set.of(JAVA_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
			} else {
				specs.add(new ExpectedInvocationSpec(
						ids.get("javaImplicitNullPointerTest"),
						FixtureLanguage.JAVA,
						FixtureCategory.IMPLICIT_EXCEPTIONS, List.of(),
						List.of(new SelectorResponsibility(JAVA_IMPLICIT,
								"dereferenceNull",
								SelectorResponsibility.Reason.ENTRY_PROBES_DISABLED,
								"Implicit NPE before standard probe is unobservable when entryprobes=false")),
						Set.of(KOTLIN_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
				specs.add(new ExpectedInvocationSpec(
						ids.get("javaImplicitDivideByZeroTest"),
						FixtureLanguage.JAVA,
						FixtureCategory.IMPLICIT_EXCEPTIONS, List.of(),
						List.of(new SelectorResponsibility(JAVA_IMPLICIT,
								"divideByZero",
								SelectorResponsibility.Reason.ENTRY_PROBES_DISABLED,
								"Implicit ArithmeticException before standard probe is unobservable when entryprobes=false")),
						Set.of(KOTLIN_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
				specs.add(new ExpectedInvocationSpec(
						ids.get("kotlinImplicitArrayBoundsTest"),
						FixtureLanguage.KOTLIN,
						FixtureCategory.IMPLICIT_EXCEPTIONS, List.of(),
						List.of(new SelectorResponsibility(KOTLIN_IMPLICIT,
								"readKotlinArrayElement",
								SelectorResponsibility.Reason.ENTRY_PROBES_DISABLED,
								"Implicit ArrayIndexOutOfBoundsException before standard probe is unobservable when entryprobes=false")),
						Set.of(JAVA_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
				specs.add(new ExpectedInvocationSpec(
						ids.get("kotlinImplicitDivideByZeroTest"),
						FixtureLanguage.KOTLIN,
						FixtureCategory.IMPLICIT_EXCEPTIONS, List.of(),
						List.of(new SelectorResponsibility(KOTLIN_IMPLICIT,
								"divideKotlinNumbers",
								SelectorResponsibility.Reason.ENTRY_PROBES_DISABLED,
								"Implicit ArithmeticException before standard probe is unobservable when entryprobes=false")),
						Set.of(JAVA_IMPLICIT),
						TiaEvidenceCompleteness.COMPLETE));
			}

			// 11. Kotlin cross-class inline fragments + non-inlined isolation
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinInlineFragmentsTest"),
					FixtureLanguage.KOTLIN,
					FixtureCategory.KOTLIN_INLINE_FRAGMENTS, List.of(
							ExpectedDependency.directMethod(
									KOTLIN_INLINE_CALLER,
									new MethodId("runKotlinInlinedPipeline",
											"(I)I")),
							ExpectedDependency.kotlinInlineFragment(
									KOTLIN_INLINE_CALLEE,
									EXPECTED_KOTLIN_INLINE_CALLEE_LINES)),
					List.of(), Set.of(JAVA_RECORD, KOTLIN_RECORD),
					TiaEvidenceCompleteness.COMPLETE));
			specs.add(new ExpectedInvocationSpec(
					ids.get("kotlinNonInlinedIsolationTest"),
					FixtureLanguage.KOTLIN,
					FixtureCategory.KOTLIN_INLINE_FRAGMENTS,
					List.of(ExpectedDependency.directMethod(
							KOTLIN_INLINE_CALLER,
							new MethodId("runKotlinNonInlinedPath", "(I)I"))),
					List.of(), Set.of(KOTLIN_INLINE_CALLEE),
					TiaEvidenceCompleteness.COMPLETE));

			return specs;
		}

		private static void verifySharedContainerIsolation(
				final ReconciledRunEvidence mainRun,
				final Map<String, String> ids) {
			final ReconciledInvocationEvidence javaA = mainRun
					.invocation(ids.get("javaSharedInitConsumerA"))
					.orElseThrow();
			final ReconciledInvocationEvidence javaB = mainRun
					.invocation(ids.get("javaSharedInitConsumerB"))
					.orElseThrow();
			final ReconciledInvocationEvidence ktA = mainRun
					.invocation(ids.get("kotlinSharedInitConsumerA"))
					.orElseThrow();
			final ReconciledInvocationEvidence core = mainRun
					.invocation(ids.get("javaRecordTest")).orElseThrow();

			// Java consumer A must not receive consumer B's direct method or
			// Kotlin shared init.
			if (javaA.directHitMethods(JAVA_SHARED).contains(
					new MethodId("lookupForConsumerB", "(I)Ljava/lang/String;"))
					|| !javaA.sharedHitMethods(KOTLIN_SHARED).isEmpty()) {
				throw new AssertionError(
						"Java shared container A leaked unrelated hits: direct="
								+ javaA.directHitMethods(JAVA_SHARED)
								+ ", kotlinShared="
								+ javaA.sharedHitMethods(KOTLIN_SHARED));
			}
			// Java consumer B must not receive consumer A's direct method.
			if (javaB.directHitMethods(JAVA_SHARED).contains(new MethodId(
					"lookupForConsumerA", "(I)Ljava/lang/String;"))) {
				throw new AssertionError(
						"Java shared container B leaked consumer A direct hit");
			}
			// Kotlin container must not receive Java shared init.
			if (!ktA.sharedHitMethods(JAVA_SHARED).isEmpty()) {
				throw new AssertionError(
						"Kotlin shared container leaked Java shared init");
			}
			// Core container must not receive either shared container's setup.
			if (core.hasSharedEvidence()) {
				throw new AssertionError(
						"Core container unexpectedly received shared setup: "
								+ core.sharedEvidence());
			}
		}

		/**
		 * Verifies that Standard Coverage Reference (Ref #1), Kotlin Fragment
		 * Reference (Ref #2), and Per-Invocation Attribution Reference (Ref #3)
		 * stay strictly separate and agree with their respective policies on
		 * real raw probes from the packaged agent.
		 */
		private static void verifySeparateStandardAndFragmentReferences(
				final RecordingTiaAgent recordingAgent,
				final ClassBytesProvider classBytes,
				final ReconciledRunEvidence mainRun,
				final Map<String, String> ids, final EntryProbePolicy policy)
				throws IOException {
			// 1. Java record: STANDARD suppresses accessors/equals/hashCode/
			// toString, while TIA_SAFE per-invocation attribution retains them.
			final StandardCoverageReference.StandardClassCoverage javaRecordStd = StandardCoverageReference
					.analyze(JAVA_RECORD,
							classBytes.loadClassBytes(JAVA_RECORD),
							recordingAgent.requireProbes(
									ids.get("javaRecordTest"), JAVA_RECORD));
			if (javaRecordStd.coveredMethods()
					.contains(new MethodId("sku", "()Ljava/lang/String;"))
					|| javaRecordStd.coveredMethods().contains(
							new MethodId("equals", "(Ljava/lang/Object;)Z"))
					|| !javaRecordStd.coveredMethods()
							.contains(new MethodId("totalCents", "(I)I"))) {
				throw new AssertionError(
						"StandardCoverageReference for JavaOrderRecord unexpected: "
								+ javaRecordStd.coveredMethods());
			}

			// 2. Kotlin @JvmRecord: STANDARD suppresses record boilerplate,
			// while TIA_SAFE retains it.
			final StandardCoverageReference.StandardClassCoverage ktRecordStd = StandardCoverageReference
					.analyze(KOTLIN_RECORD,
							classBytes.loadClassBytes(KOTLIN_RECORD),
							recordingAgent.requireProbes(
									ids.get("kotlinRecordTest"),
									KOTLIN_RECORD));
			if (ktRecordStd.coveredMethods()
					.contains(new MethodId("key", "()Ljava/lang/String;"))
					|| ktRecordStd.coveredMethods()
							.contains(new MethodId("hashCode", "()I"))
					|| !ktRecordStd.coveredMethods()
							.contains(new MethodId("weightedScore", "(I)I"))) {
				throw new AssertionError(
						"StandardCoverageReference for KotlinMetricRecord unexpected: "
								+ ktRecordStd.coveredMethods());
			}

			// 3. Java & Kotlin @Generated: STANDARD suppresses both, while
			// TIA_SAFE retains both.
			final StandardCoverageReference.StandardClassCoverage javaGenStd = StandardCoverageReference
					.analyze(JAVA_ANNOTATED,
							classBytes.loadClassBytes(JAVA_ANNOTATED),
							recordingAgent.requireProbes(
									ids.get("javaGeneratedAnnotationTest"),
									JAVA_ANNOTATED));
			if (!javaGenStd.coveredMethods().isEmpty()
					|| !javaGenStd.coveredLines().isEmpty()) {
				throw new AssertionError(
						"StandardCoverageReference should filter @JavaGeneratedAnnotation: "
								+ javaGenStd);
			}
			final StandardCoverageReference.StandardClassCoverage ktGenStd = StandardCoverageReference
					.analyze(KOTLIN_ANNOTATED,
							classBytes.loadClassBytes(KOTLIN_ANNOTATED),
							recordingAgent.requireProbes(
									ids.get("kotlinGeneratedAnnotationTest"),
									KOTLIN_ANNOTATED));
			if (!ktGenStd.coveredMethods().isEmpty()
					|| !ktGenStd.coveredLines().isEmpty()) {
				throw new AssertionError(
						"StandardCoverageReference should filter @KotlinGenerated: "
								+ ktGenStd);
			}

			// 4. Implicit exceptions under SELECTIVE: entry-only hits never
			// pollute StandardCoverageReference (coveredMethods and
			// coveredLines remain empty!).
			if (policy == EntryProbePolicy.SELECTIVE) {
				final StandardCoverageReference.StandardClassCoverage javaNpeStd = StandardCoverageReference
						.analyze(JAVA_IMPLICIT,
								classBytes.loadClassBytes(JAVA_IMPLICIT),
								recordingAgent.requireProbes(
										ids.get("javaImplicitNullPointerTest"),
										JAVA_IMPLICIT));
				if (!javaNpeStd.coveredMethods().isEmpty()
						|| !javaNpeStd.coveredLines().isEmpty()) {
					throw new AssertionError(
							"Entry-only implicit NPE polluted StandardCoverageReference: "
									+ javaNpeStd);
				}
				final StandardCoverageReference.StandardClassCoverage ktDivStd = StandardCoverageReference
						.analyze(KOTLIN_IMPLICIT,
								classBytes.loadClassBytes(KOTLIN_IMPLICIT),
								recordingAgent.requireProbes(ids
										.get("kotlinImplicitDivideByZeroTest"),
										KOTLIN_IMPLICIT));
				if (!ktDivStd.coveredMethods().isEmpty()
						|| !ktDivStd.coveredLines().isEmpty()) {
					throw new AssertionError(
							"Entry-only Kotlin implicit div-by-zero polluted StandardCoverageReference: "
									+ ktDivStd);
				}
			}

			// 5. Kotlin inline fragments: separate StandardCoverageReference vs
			// KotlinFragmentReference vs ReconciledInvocationEvidence!
			final String inlineInvId = ids.get("kotlinInlineFragmentsTest");
			final byte[] inlineCallerBytes = classBytes
					.loadClassBytes(KOTLIN_INLINE_CALLER);
			final boolean[] inlineCallerProbes = recordingAgent
					.requireProbes(inlineInvId, KOTLIN_INLINE_CALLER);

			final StandardCoverageReference.StandardClassCoverage inlineStd = StandardCoverageReference
					.analyze(KOTLIN_INLINE_CALLER, inlineCallerBytes,
							inlineCallerProbes);
			final KotlinFragmentReference.FragmentCoverage inlineFragRef = KotlinFragmentReference
					.analyze(KOTLIN_INLINE_CALLER, inlineCallerBytes,
							inlineCallerProbes);

			if (!inlineStd.coveredMethods().equals(
					Set.of(new MethodId("runKotlinInlinedPipeline", "(I)I")))) {
				throw new AssertionError(
						"StandardCoverageReference for KotlinInlineCaller unexpected: "
								+ inlineStd);
			}
			// Synthetic SMAP output lines (34..39) must NOT appear in standard
			// coveredLines or reconciled hitLines!
			for (int synthetic = 34; synthetic <= 39; synthetic++) {
				if (inlineStd.coveredLines().contains(synthetic)) {
					throw new AssertionError(
							"Synthetic SMAP line leaked into StandardCoverageReference: "
									+ synthetic);
				}
			}
			final ReconciledInvocationEvidence inlineInv = mainRun
					.invocation(inlineInvId).orElseThrow();
			if (!inlineInv.effectiveHitLines(KOTLIN_INLINE_CALLER)
					.equals(inlineStd.coveredLines())) {
				throw new AssertionError(
						"Reconciled caller hitLines diverged from StandardCoverageReference: reconciled="
								+ inlineInv
										.effectiveHitLines(KOTLIN_INLINE_CALLER)
								+ " standard=" + inlineStd.coveredLines());
			}
			// Independent KotlinFragmentReference matches declared original
			// lines in KotlinInlineCallee.kt AND matches reconciled
			// hitFragments!
			final Map<String, Set<Integer>> expectedFragments = Map.of(
					KOTLIN_INLINE_CALLEE, EXPECTED_KOTLIN_INLINE_CALLEE_LINES);
			if (!expectedFragments
					.equals(inlineFragRef.fragmentsByDeclaringClass())) {
				throw new AssertionError(
						"KotlinFragmentReference mismatch: expected="
								+ expectedFragments + " actual="
								+ inlineFragRef.fragmentsByDeclaringClass());
			}
			if (!inlineFragRef.fragmentsByDeclaringClass()
					.equals(inlineInv.directHitFragments())) {
				throw new AssertionError(
						"Reconciled directHitFragments diverged from KotlinFragmentReference: reconciled="
								+ inlineInv.directHitFragments() + " ref="
								+ inlineFragRef.fragmentsByDeclaringClass());
			}
			// Declaring callee class itself had ZERO direct probes hit because
			// its functions were inlined into KotlinInlineCallerKt.
			if (!inlineInv.directHitMethods(KOTLIN_INLINE_CALLEE).isEmpty()) {
				throw new AssertionError(
						"Expected zero direct method probes in inlined callee class: "
								+ inlineInv.directHitMethods(
										KOTLIN_INLINE_CALLEE));
			}
		}

		private static void verifyDeliberatelyRemovedDependenciesReportMisses(
				final ReconciledRunEvidence mainRun,
				final Map<String, String> ids, final EntryProbePolicy policy) {
			// A. Real packaged-agent invocation that deliberately omitted
			// calling JavaOrderRecord.totalCents(int) is reported as a miss!
			final ExpectedDependency omittedTotalCents = ExpectedDependency
					.directMethod(JAVA_RECORD,
							new MethodId("totalCents", "(I)I"));
			final ExpectedInvocationSpec strictRecordSpec = new ExpectedInvocationSpec(
					ids.get("javaRecordDeliberatelyOmittedDependencyTest"),
					FixtureLanguage.JAVA, FixtureCategory.RECORDS, List.of(
							ExpectedDependency.directMethod(JAVA_RECORD,
									new MethodId("sku",
											"()Ljava/lang/String;")),
							omittedTotalCents),
					List.of(), Set.of(), TiaEvidenceCompleteness.COMPLETE);
			final AttributionCorpusVerifier.VerificationReport omittedReport = AttributionCorpusVerifier
					.verify(mainRun, List.of(strictRecordSpec));
			if (omittedReport.passed() || omittedReport.missedCount() != 1
					|| !omittedReport.resultFor(strictRecordSpec.invocationId())
							.orElseThrow().missedDependencies()
							.equals(List.of(omittedTotalCents))) {
				throw new AssertionError(
						"Deliberately omitted dependency was not reported as a miss:\n"
								+ omittedReport.formatSummary());
			}

			// B. Deliberately strip Kotlin inline fragment from real
			// packaged-agent evidence -> reported as miss!
			final String inlineInvId = ids.get("kotlinInlineFragmentsTest");
			final ReconciledInvocationEvidence realInlineInv = mainRun
					.invocation(inlineInvId).orElseThrow();
			final Map<ClassIdentity, ClassEvidence> strippedDirect = new LinkedHashMap<>();
			for (final Map.Entry<ClassIdentity, ClassEvidence> entry : realInlineInv
					.directClassEvidence().entrySet()) {
				final ClassEvidence ce = entry.getValue();
				strippedDirect.put(entry.getKey(),
						new ClassEvidence(ce.classIdentity(), ce.hitMethods(),
								ce.hitLines(), Map.of(), ce.enteredMethods(),
								ce.entryEvidenceAvailable()));
			}
			final ReconciledInvocationEvidence strippedInv = new ReconciledInvocationEvidence(
					realInlineInv.testRunId(),
					realInlineInv.expectedExecution(), realInlineInv.attempts(),
					strippedDirect, realInlineInv.sharedClassEvidence(),
					realInlineInv.unresolvedClassEvidence(), strippedDirect,
					realInlineInv.sharedEvidence(),
					realInlineInv.unresolvedEvidence(),
					realInlineInv.unresolvedClasses(),
					realInlineInv.completeness(),
					realInlineInv.completenessScope(),
					realInlineInv.uncertaintyScope(),
					realInlineInv.completenessGaps());
			final ExpectedDependency expectedFrag = ExpectedDependency
					.kotlinInlineFragment(KOTLIN_INLINE_CALLEE,
							EXPECTED_KOTLIN_INLINE_CALLEE_LINES);
			final ExpectedInvocationSpec inlineSpec = new ExpectedInvocationSpec(
					inlineInvId, FixtureLanguage.KOTLIN,
					FixtureCategory.KOTLIN_INLINE_FRAGMENTS,
					List.of(ExpectedDependency.directMethod(
							KOTLIN_INLINE_CALLER,
							new MethodId("runKotlinInlinedPipeline", "(I)I")),
							expectedFrag),
					List.of(), Set.of(), TiaEvidenceCompleteness.COMPLETE);
			final AttributionCorpusVerifier.InvocationResult strippedResult = AttributionCorpusVerifier
					.verifyInvocation(strippedInv, inlineSpec);
			if (strippedResult.passed() || !strippedResult.missedDependencies()
					.equals(List.of(expectedFrag))) {
				throw new AssertionError(
						"Deliberately stripped Kotlin inline fragment was not reported as a miss: "
								+ strippedResult);
			}

			// C. Under SELECTIVE, deliberately strip enteredMethods from real
			// packaged-agent implicit-NPE evidence -> reported as miss!
			if (policy == EntryProbePolicy.SELECTIVE) {
				final String npeId = ids.get("javaImplicitNullPointerTest");
				final ReconciledInvocationEvidence realNpe = mainRun
						.invocation(npeId).orElseThrow();
				final ReconciledInvocationEvidence strippedNpe = new ReconciledInvocationEvidence(
						realNpe.testRunId(), realNpe.expectedExecution(),
						realNpe.attempts(), Map.of(), Map.of(), Map.of(),
						Map.of(), List.of(), List.of(), List.of(),
						realNpe.completeness(), realNpe.completenessScope(),
						realNpe.uncertaintyScope(), realNpe.completenessGaps());
				final ExpectedDependency expectedEntry = ExpectedDependency
						.enteredMethod(JAVA_IMPLICIT, new MethodId(
								"dereferenceNull", "(Ljava/lang/String;)I"));
				final ExpectedInvocationSpec npeSpec = new ExpectedInvocationSpec(
						npeId, FixtureLanguage.JAVA,
						FixtureCategory.IMPLICIT_EXCEPTIONS,
						List.of(expectedEntry), List.of(), Set.of(),
						TiaEvidenceCompleteness.COMPLETE);
				final AttributionCorpusVerifier.InvocationResult strippedNpeRes = AttributionCorpusVerifier
						.verifyInvocation(strippedNpe, npeSpec);
				if (strippedNpeRes.passed() || !strippedNpeRes
						.missedDependencies().equals(List.of(expectedEntry))) {
					throw new AssertionError(
							"Deliberately stripped entry hit was not reported as a miss: "
									+ strippedNpeRes);
				}
			}
		}

		private static void verifyLateAsyncSpilloverRun(
				final ITiaAgent realAgent,
				final RecordingTiaAgent recordingAgent,
				final ClassBytesProvider classBytes,
				final ProbeMappingCache tiaCache,
				final TiaEvidenceCollector collector,
				final EntryProbePolicy policy) throws InterruptedException {
			final String spilloverRunId = "corpus-spillover-" + policy.name();
			javaLateGate = new CountDownLatch(1);
			javaLateDone = new CountDownLatch(1);
			kotlinLateGate = new CountDownLatch(1);
			kotlinLateDone = new CountDownLatch(1);

			final JUnit5TiaAdapter spilloverAdapter = JUnit5TiaAdapter.builder()
					.testRunId(spilloverRunId).agent(recordingAgent)
					.cache(tiaCache).filterPolicy(FilterPolicy.TIA_SAFE)
					.classBytesProvider(classBytes)
					.classNameFilter(
							vmName -> vmName.startsWith(FIXTURE_PACKAGE_PREFIX))
					.invocationIdentityResolver(
							InvocationIdentityResolver.byUniqueId())
					.build();

			collector.drainBeforeAttempt(realAgent, spilloverRunId, true);
			executeSuite(spilloverAdapter, LateSpilloverSuite.class);

			// Release background workers AFTER all tests in the suite have
			// already finished, then collect late spillover conservatively.
			javaLateGate.countDown();
			kotlinLateGate.countDown();
			if (!javaLateDone.await(10, TimeUnit.SECONDS)
					|| !kotlinLateDone.await(10, TimeUnit.SECONDS)) {
				throw new AssertionError(
						"Late spillover workers did not complete in time");
			}

			final String jvmId = resolveJvmId(
					spilloverAdapter.getAttemptEvidence());
			final ScopedEvidence spilloverEvidence = collector
					.collectSpilloverEvidence(realAgent, spilloverRunId,
							"obs-late-async-spillover", ScopeTarget.jvm(jvmId),
							false);

			final EvidenceReconciler reconciler = new EvidenceReconciler(
					spilloverRunId);
			final Map<String, String> ids = new LinkedHashMap<>();
			for (final AttemptEvidence attempt : spilloverAdapter
					.getAttemptEvidence()) {
				final String methodName = extractMethodName(
						attempt.invocationId());
				ids.put(methodName, attempt.invocationId());
				reconciler.expect(new ExpectedExecution(attempt.invocationId(),
						"container-spillover", jvmId));
				reconciler.recordAttempt(attempt);
			}
			reconciler.recordScopedEvidence(spilloverEvidence);
			reconciler.recordJvmReport(JvmReport.exitedClean(jvmId));
			final ReconciledRunEvidence run = reconciler.reconcile();

			final ExpectedDependency javaLateDep = ExpectedDependency
					.unresolvedMethod(JAVA_LATE_WORKER,
							new MethodId("executeLateTask", "(I)I"));
			final ExpectedDependency kotlinLateDep = ExpectedDependency
					.unresolvedMethod(KOTLIN_LATE_WORKER,
							new MethodId("executeKotlinLateTask", "(I)I"));

			final List<ExpectedInvocationSpec> spilloverSpecs = List.of(
					new ExpectedInvocationSpec(
							ids.get("javaUnjoinedLateAsyncTest"),
							FixtureLanguage.JAVA, FixtureCategory.ASYNC_WORK,
							List.of(ExpectedDependency.directMethod(JAVA_ASYNC,
									new MethodId("launchUnjoinedLateWork",
											"(ILjava/util/concurrent/CountDownLatch;Ljava/util/concurrent/CountDownLatch;)Ljava/lang/Thread;")),
									javaLateDep, kotlinLateDep),
							List.of(),
							Set.of(JAVA_LATE_WORKER, KOTLIN_LATE_WORKER),
							TiaEvidenceCompleteness.UNKNOWN),
					new ExpectedInvocationSpec(
							ids.get("kotlinUnjoinedLateAsyncTest"),
							FixtureLanguage.KOTLIN, FixtureCategory.ASYNC_WORK,
							List.of(ExpectedDependency.directMethod(
									KOTLIN_ASYNC,
									new MethodId("launchKotlinUnjoinedLateWork",
											"(ILjava/util/concurrent/CountDownLatch;Ljava/util/concurrent/CountDownLatch;)Ljava/lang/Thread;")),
									javaLateDep, kotlinLateDep),
							List.of(),
							Set.of(JAVA_LATE_WORKER, KOTLIN_LATE_WORKER),
							TiaEvidenceCompleteness.UNKNOWN),
					new ExpectedInvocationSpec(
							ids.get("bystanderInSameJvmTest"),
							FixtureLanguage.JAVA, FixtureCategory.ASYNC_WORK,
							List.of(ExpectedDependency.directMethod(
									JAVA_ANNOTATED,
									new MethodId("sourceAnnotatedCompute",
											"(I)I")),
									javaLateDep, kotlinLateDep),
							List.of(),
							Set.of(JAVA_LATE_WORKER, KOTLIN_LATE_WORKER),
							TiaEvidenceCompleteness.UNKNOWN));

			final AttributionCorpusVerifier.VerificationReport report = AttributionCorpusVerifier
					.verify(run, spilloverSpecs);
			if (!report.passed()) {
				throw new AssertionError("Late spillover verification failed:\n"
						+ report.formatSummary());
			}
			// Late spillover must never be misclassified as SHARED.
			for (final ReconciledInvocationEvidence inv : run.invocations()
					.values()) {
				if (inv.hasSharedEvidence() || !inv.hasUnresolvedEvidence()) {
					throw new AssertionError(
							"Expected unresolved (not shared) spillover for "
									+ inv.invocationId());
				}
			}
		}

		private static void executeSuite(final JUnit5TiaAdapter adapter,
				final Class<?> suiteClass) {
			final Launcher launcher = LauncherFactory.create();
			launcher.registerTestExecutionListeners(adapter);
			final LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder
					.request().filters(includeEngines("junit-jupiter"))
					.selectors(selectClass(suiteClass)).build();
			launcher.execute(request);
		}

		private static String resolveJvmId(
				final List<AttemptEvidence> attempts) {
			for (final AttemptEvidence a : attempts) {
				final String jvmId = a.collectionOutcome().getMetadata()
						.getJvmId();
				if (jvmId != null && !jvmId.isBlank()) {
					return jvmId;
				}
			}
			return "jvm-packaged-agent";
		}

		private static String extractMethodName(final String uniqueId) {
			final int marker = uniqueId.lastIndexOf("method:");
			if (marker < 0) {
				throw new IllegalArgumentException(
						"Cannot extract method name from " + uniqueId);
			}
			final String tail = uniqueId.substring(marker + "method:".length());
			final int paren = tail.indexOf('(');
			return paren >= 0 ? tail.substring(0, paren) : tail;
		}

		private static String containerForMethod(final String methodName) {
			if (methodName.startsWith("javaSharedInit")) {
				return "container-java-shared";
			}
			if (methodName.startsWith("kotlinSharedInit")) {
				return "container-kotlin-shared";
			}
			return "container-core";
		}

		private static String vm(final Class<?> type) {
			return type.getName().replace('.', '/');
		}

	}

	/**
	 * Thin test-only tee around the real packaged {@link ITiaAgent} that
	 * records raw {@code boolean[]} probe vectors per invocation so
	 * {@link StandardCoverageReference} and {@link KotlinFragmentReference} can
	 * analyze them independently of {@link ProbeMappingCache}.
	 */
	static final class RecordingTiaAgent implements ITiaAgent {

		private final ITiaAgent delegate;
		private final Map<String, Map<String, boolean[]>> probesByInvocation = new LinkedHashMap<>();

		RecordingTiaAgent(final ITiaAgent delegate) {
			this.delegate = delegate;
		}

		@Override
		public String getVersion() {
			return delegate.getVersion();
		}

		@Override
		public String getCommitId() {
			return delegate.getCommitId();
		}

		@Override
		public String getSessionId() {
			return delegate.getSessionId();
		}

		@Override
		public void setSessionId(final String id) {
			delegate.setSessionId(id);
		}

		@Override
		public String getJvmId() {
			return delegate.getJvmId();
		}

		@Override
		public TiaEntryProbePolicy getEntryProbePolicy() {
			return delegate.getEntryProbePolicy();
		}

		@Override
		public TiaEvidenceSnapshot captureHitsAndReset(
				final TiaCollectionRequest request) {
			return delegate.captureHitsAndReset(request);
		}

		@Override
		public List<TiaEvidenceSnapshot> getPendingSnapshots() {
			return delegate.getPendingSnapshots();
		}

		@Override
		public TiaEvidenceSnapshot getPendingSnapshot(final long snapshotId) {
			return delegate.getPendingSnapshot(snapshotId);
		}

		@Override
		public TiaCollectionOutcome acknowledgeDelivery(final long snapshotId) {
			return delegate.acknowledgeDelivery(snapshotId);
		}

		@Override
		public TiaCollectionOutcome recordKnownLoss(final long snapshotId,
				final Throwable cause) {
			return delegate.recordKnownLoss(snapshotId, cause);
		}

		@Override
		public TiaCollectionOutcome recordUncertainDelivery(
				final long snapshotId, final Throwable cause) {
			return delegate.recordUncertainDelivery(snapshotId, cause);
		}

		@Override
		public TiaCollectionOutcome collectHitsAndReset(
				final TiaCollectionRequest request,
				final ITiaEvidenceListener listener) {
			final String invocationId = request.getInvocationId();
			return delegate.collectHitsAndReset(request,
					new ITiaEvidenceListener() {
						@Override
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
							listener.onCollectionStart(metadata);
						}

						@Override
						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance layoutProvenance) {
							if (invocationId != null && className != null
									&& probes != null) {
								synchronized (probesByInvocation) {
									probesByInvocation
											.computeIfAbsent(invocationId,
													k -> new LinkedHashMap<>())
											.put(className, probes.clone());
								}
							}
							listener.onClassHits(classId, className, probes,
									layoutProvenance);
						}

						@Override
						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
							listener.onCollectionEnd(metadata);
						}
					});
		}

		boolean[] requireProbes(final String invocationId,
				final String vmClassName) {
			synchronized (probesByInvocation) {
				final Map<String, boolean[]> byClass = probesByInvocation
						.get(invocationId);
				if (byClass == null || !byClass.containsKey(vmClassName)) {
					throw new AssertionError("No raw probes recorded for "
							+ invocationId + " / " + vmClassName + " (classes="
							+ (byClass == null ? "none" : byClass.keySet())
							+ ")");
				}
				return byClass.get(vmClassName).clone();
			}
		}

	}

}
