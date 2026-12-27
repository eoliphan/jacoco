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
package org.jacoco.tia.mutation;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.launcher.EngineFilter.includeEngines;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.jacoco.agent.AgentJar;
import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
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
import org.jacoco.tia.junit5.InvocationIdentityResolver;
import org.jacoco.tia.junit5.JUnit5TiaAdapter;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Forks a JVM attached to the packaged shaded {@code jacocoagent.jar} under
 * {@code -Xverify:all}, executes {@link FixtureCorpusTestSuite} against the
 * baseline unmutated fixture corpus, verifies all baseline tests pass, and
 * returns the reconciled {@link ReconciledRunEvidence} to the caller.
 */
public final class BaselineEvidenceSubprocess {

	private static final String FIXTURE_PACKAGE_PREFIX = "org/jacoco/tia/attribution/fixtures/";

	private BaselineEvidenceSubprocess() {
	}

	/**
	 * Collects real baseline {@link ReconciledRunEvidence} from a forked JVM
	 * attached to the packaged shaded {@code jacocoagent.jar}.
	 */
	public static ReconciledRunEvidence collectBaseline(
			final EntryProbePolicy policy) throws Exception {
		final File agentJar = AgentJar.extractToTempLocation();
		final Path evidenceFile = Files.createTempFile("tia-baseline-evidence-",
				".tsv");
		try {
			final String childClasspath = filterOutUnshadedAgentRt(
					System.getProperty("java.class.path"));
			final String javaBin = new File(System.getProperty("java.home"),
					"bin/java").getAbsolutePath();
			final boolean entryProbes = policy == EntryProbePolicy.SELECTIVE;
			final String agentArg = "-javaagent:" + agentJar.getAbsolutePath()
					+ "=output=none,dumponexit=false,sessionid=tia-mut-base-"
					+ policy.name()
					+ ",includes=org.jacoco.tia.attribution.fixtures.*,entryprobes="
					+ entryProbes;
			final ProcessBuilder pb = new ProcessBuilder(javaBin,
					"-Xverify:all", agentArg, "-cp", childClasspath,
					CollectorMain.class.getName(), policy.name(),
					agentJar.getAbsolutePath(),
					evidenceFile.toAbsolutePath().toString());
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
			if (exit != 0 || !output.toString()
					.contains("BASELINE_OK:" + policy.name())) {
				throw new AssertionError(
						"Baseline packaged-agent subprocess failed (exit="
								+ exit + "):\n" + output);
			}
			return readEvidence(evidenceFile);
		} finally {
			agentJar.delete();
			Files.deleteIfExists(evidenceFile);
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

	/**
	 * Entry point executed inside the forked JVM attached to the packaged
	 * shaded {@code jacocoagent.jar}.
	 */
	public static final class CollectorMain {

		public static void main(final String[] args) throws Exception {
			final EntryProbePolicy policy = EntryProbePolicy.valueOf(args[0]);
			final String expectedAgentJar = new File(args[1])
					.getCanonicalPath();
			final Path outputFile = Path.of(args[2]);

			verifyPackagedAgentLoaded(policy, expectedAgentJar);

			final ITiaAgent agent = TiaRT.getAgent();
			final ClassBytesProvider classBytes = ClassBytesProvider
					.fromClassLoader(CollectorMain.class.getClassLoader());
			final ProbeMappingCache cache = new ProbeMappingCache();
			final TiaEvidenceCollector collector = new TiaEvidenceCollector(
					cache, classBytes, FilterPolicy.TIA_SAFE,
					vmName -> vmName.startsWith(FIXTURE_PACKAGE_PREFIX));

			final String runId = "baseline-corpus-" + policy.name();
			final List<ScopedEvidence> capturedShared = new ArrayList<>();
			FixtureCorpusTestSuite.sharedSetupHook = (containerId, obsId) -> {
				capturedShared.add(collector.collectSharedEvidence(agent, runId,
						obsId, ScopeTarget.container(containerId), true));
			};

			final JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
					.testRunId(runId).agent(agent).cache(cache)
					.filterPolicy(FilterPolicy.TIA_SAFE)
					.classBytesProvider(classBytes)
					.classNameFilter(
							vmName -> vmName.startsWith(FIXTURE_PACKAGE_PREFIX))
					.invocationIdentityResolver(
							InvocationIdentityResolver.byUniqueId())
					.build();

			collector.drainBeforeAttempt(agent, runId, true);
			final List<String> baselineFailures = new ArrayList<>();
			executeSuite(adapter,
					FixtureCorpusTestSuite.JavaSharedInitSuite.class,
					baselineFailures);
			executeSuite(adapter,
					FixtureCorpusTestSuite.KotlinSharedInitSuite.class,
					baselineFailures);
			executeSuite(adapter, FixtureCorpusTestSuite.CoreCorpusSuite.class,
					baselineFailures);
			FixtureCorpusTestSuite.sharedSetupHook = null;

			if (!baselineFailures.isEmpty()) {
				throw new AssertionError("Baseline fixture suite had failures: "
						+ baselineFailures);
			}

			final String jvmId = resolveJvmId(adapter.getAttemptEvidence());
			final EvidenceReconciler reconciler = new EvidenceReconciler(runId);
			for (final AttemptEvidence attempt : adapter.getAttemptEvidence()) {
				final String methodName = extractMethodName(
						attempt.invocationId());
				reconciler.expect(new ExpectedExecution(attempt.invocationId(),
						containerForMethod(methodName), jvmId));
				reconciler.recordAttempt(attempt);
			}
			for (final ScopedEvidence shared : capturedShared) {
				reconciler.recordScopedEvidence(shared);
			}
			reconciler.recordJvmReport(JvmReport.exitedClean(jvmId));
			final ReconciledRunEvidence runEvidence = reconciler.reconcile();
			if (!runEvidence.isComplete()) {
				throw new AssertionError(
						"Baseline fixture corpus run was not COMPLETE: "
								+ runEvidence.runCompleteness() + " gaps="
								+ runEvidence.completenessGaps());
			}
			writeEvidence(runEvidence, outputFile);
			System.out.println("BASELINE_OK:" + policy.name());
		}

		private static void verifyPackagedAgentLoaded(
				final EntryProbePolicy policy, final String expectedAgentJar)
				throws Exception {
			if (!TiaRT.isAvailable()) {
				throw new AssertionError(
						"TiaRT unavailable from packaged jacocoagent.jar");
			}
			final var cs = TiaRT.class.getProtectionDomain().getCodeSource();
			final String actualJar = new File(cs.getLocation().toURI())
					.getCanonicalPath();
			if (!expectedAgentJar.equals(actualJar)) {
				throw new AssertionError(
						"TiaRT loaded from unexpected jar: " + actualJar);
			}
			if (!policy.name()
					.equals(TiaRT.getAgent().getEntryProbePolicy().name())) {
				throw new AssertionError("Unexpected agent entry policy: "
						+ TiaRT.getAgent().getEntryProbePolicy());
			}
		}

		private static void executeSuite(final JUnit5TiaAdapter adapter,
				final Class<?> suiteClass, final List<String> failures) {
			final Launcher launcher = LauncherFactory.create();
			launcher.registerTestExecutionListeners(adapter,
					new TestExecutionListener() {
						@Override
						public void executionFinished(
								final TestIdentifier testIdentifier,
								final TestExecutionResult result) {
							if (testIdentifier.isTest() && result
									.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
								failures.add(testIdentifier.getUniqueId() + ": "
										+ result.getThrowable().orElse(null));
							}
						}
					});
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

	}

	private static void writeEvidence(final ReconciledRunEvidence run,
			final Path file) throws IOException {
		final StringBuilder sb = new StringBuilder();
		sb.append("RUN\t").append(run.testRunId()).append('\n');
		for (final ReconciledInvocationEvidence inv : run.invocations()
				.values()) {
			final ExpectedExecution exp = inv.expectedExecution();
			sb.append("INV\t").append(exp.invocationId()).append('\t')
					.append(exp.containerId()).append('\t').append(exp.jvmId())
					.append('\t').append(inv.completeness().name())
					.append('\n');
			writeClassBucket(sb, "DIRECT", exp.invocationId(),
					inv.directClassEvidence());
			writeClassBucket(sb, "SHARED", exp.invocationId(),
					inv.sharedClassEvidence());
			writeClassBucket(sb, "UNRESOLVED", exp.invocationId(),
					inv.unresolvedClassEvidence());
		}
		Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
	}

	private static void writeClassBucket(final StringBuilder sb,
			final String bucket, final String invId,
			final Map<ClassIdentity, ClassEvidence> classes) {
		for (final ClassEvidence ce : classes.values()) {
			final long cid = ce.classIdentity().classId();
			final String cname = ce.className();
			for (final MethodId m : ce.hitMethods()) {
				sb.append("HIT_METHOD\t").append(bucket).append('\t')
						.append(invId).append('\t').append(cid).append('\t')
						.append(cname).append('\t').append(m.name())
						.append('\t').append(m.descriptor()).append('\n');
			}
			for (final MethodId m : ce.enteredMethods()) {
				sb.append("ENTERED_METHOD\t").append(bucket).append('\t')
						.append(invId).append('\t').append(cid).append('\t')
						.append(cname).append('\t').append(m.name())
						.append('\t').append(m.descriptor()).append('\n');
			}
			for (final Map.Entry<String, Set<Integer>> frag : ce.hitFragments()
					.entrySet()) {
				final StringJoiner lines = new StringJoiner(",");
				for (final Integer l : new TreeSet<>(frag.getValue())) {
					lines.add(l.toString());
				}
				sb.append("FRAGMENT\t").append(bucket).append('\t')
						.append(invId).append('\t').append(cid).append('\t')
						.append(cname).append('\t').append(frag.getKey())
						.append('\t').append(lines).append('\n');
			}
		}
	}

	private static ReconciledRunEvidence readEvidence(final Path file)
			throws IOException {
		String runId = "baseline-run";
		final Map<String, ExpectedExecution> expectedByInv = new LinkedHashMap<>();
		final Map<String, Map<ClassIdentity, MutableClassEvidence>> direct = new LinkedHashMap<>();
		final Map<String, Map<ClassIdentity, MutableClassEvidence>> shared = new LinkedHashMap<>();
		final Map<String, Map<ClassIdentity, MutableClassEvidence>> unresolved = new LinkedHashMap<>();

		for (final String line : Files.readAllLines(file,
				StandardCharsets.UTF_8)) {
			final String[] parts = line.split("\t", -1);
			switch (parts[0]) {
			case "RUN":
				runId = parts[1];
				break;
			case "INV":
				if (TiaEvidenceCompleteness.valueOf(
						parts[4]) != TiaEvidenceCompleteness.COMPLETE) {
					throw new IllegalStateException(
							"Expected COMPLETE baseline invocation " + parts[1]
									+ " but got " + parts[4]);
				}
				expectedByInv.put(parts[1],
						new ExpectedExecution(parts[1], parts[2], parts[3]));
				direct.put(parts[1], new LinkedHashMap<>());
				shared.put(parts[1], new LinkedHashMap<>());
				unresolved.put(parts[1], new LinkedHashMap<>());
				break;
			case "HIT_METHOD": {
				final MutableClassEvidence mce = bucketFor(parts[1], parts[2],
						direct, shared, unresolved).computeIfAbsent(
								new ClassIdentity(Long.parseLong(parts[3]),
										parts[4]),
								MutableClassEvidence::new);
				mce.hitMethods.add(new MethodId(parts[5], parts[6]));
				break;
			}
			case "ENTERED_METHOD": {
				final MutableClassEvidence mce = bucketFor(parts[1], parts[2],
						direct, shared, unresolved).computeIfAbsent(
								new ClassIdentity(Long.parseLong(parts[3]),
										parts[4]),
								MutableClassEvidence::new);
				mce.enteredMethods.add(new MethodId(parts[5], parts[6]));
				break;
			}
			case "FRAGMENT": {
				final MutableClassEvidence mce = bucketFor(parts[1], parts[2],
						direct, shared, unresolved).computeIfAbsent(
								new ClassIdentity(Long.parseLong(parts[3]),
										parts[4]),
								MutableClassEvidence::new);
				final Set<Integer> lines = mce.fragments
						.computeIfAbsent(parts[5], k -> new LinkedHashSet<>());
				for (final String s : parts[6].split(",")) {
					if (!s.isBlank()) {
						lines.add(Integer.valueOf(s));
					}
				}
				break;
			}
			default:
				break;
			}
		}

		final Map<String, ReconciledInvocationEvidence> invocations = new LinkedHashMap<>();
		for (final Map.Entry<String, ExpectedExecution> entry : expectedByInv
				.entrySet()) {
			final String invId = entry.getKey();
			final Map<ClassIdentity, ClassEvidence> dMap = freeze(
					direct.get(invId));
			final Map<ClassIdentity, ClassEvidence> sMap = freeze(
					shared.get(invId));
			final Map<ClassIdentity, ClassEvidence> uMap = freeze(
					unresolved.get(invId));
			final Map<ClassIdentity, ClassEvidence> eff = mergeAll(dMap, sMap,
					uMap);
			invocations.put(invId, new ReconciledInvocationEvidence(runId,
					entry.getValue(), List.of(), dMap, sMap, uMap, eff,
					List.of(), List.of(), List.of(),
					TiaEvidenceCompleteness.COMPLETE, null, null, List.of()));
		}
		return new ReconciledRunEvidence(runId, invocations, List.of(),
				List.of(), List.of(), List.of(), List.of(),
				TiaEvidenceCompleteness.COMPLETE, null);
	}

	private static Map<ClassIdentity, MutableClassEvidence> bucketFor(
			final String bucket, final String invId,
			final Map<String, Map<ClassIdentity, MutableClassEvidence>> direct,
			final Map<String, Map<ClassIdentity, MutableClassEvidence>> shared,
			final Map<String, Map<ClassIdentity, MutableClassEvidence>> unresolved) {
		return switch (bucket) {
		case "DIRECT" -> direct.get(invId);
		case "SHARED" -> shared.get(invId);
		default -> unresolved.get(invId);
		};
	}

	private static Map<ClassIdentity, ClassEvidence> freeze(
			final Map<ClassIdentity, MutableClassEvidence> source) {
		final Map<ClassIdentity, ClassEvidence> out = new LinkedHashMap<>();
		for (final Map.Entry<ClassIdentity, MutableClassEvidence> e : source
				.entrySet()) {
			out.put(e.getKey(), e.getValue().freeze());
		}
		return out;
	}

	@SafeVarargs
	private static Map<ClassIdentity, ClassEvidence> mergeAll(
			final Map<ClassIdentity, ClassEvidence>... maps) {
		final Map<ClassIdentity, ClassEvidence> merged = new LinkedHashMap<>();
		for (final Map<ClassIdentity, ClassEvidence> map : maps) {
			for (final Map.Entry<ClassIdentity, ClassEvidence> e : map
					.entrySet()) {
				merged.merge(e.getKey(), e.getValue(), ClassEvidence::merge);
			}
		}
		return merged;
	}

	private static final class MutableClassEvidence {
		final ClassIdentity id;
		final Set<MethodId> hitMethods = new LinkedHashSet<>();
		final Set<MethodId> enteredMethods = new LinkedHashSet<>();
		final Map<String, Set<Integer>> fragments = new LinkedHashMap<>();

		MutableClassEvidence(final ClassIdentity id) {
			this.id = id;
		}

		ClassEvidence freeze() {
			return new ClassEvidence(id, hitMethods, Set.of(), fragments,
					enteredMethods, !enteredMethods.isEmpty());
		}
	}

}
