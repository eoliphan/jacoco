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
package org.jacoco.tia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.agent.AgentJar;
import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaRT;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.InputStreams;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.runtime.LoggerRuntime;
import org.junit.jupiter.api.Test;

/**
 * End-to-end integration tests connecting the actual packaged/shaded
 * {@code jacocoagent.jar} TIA SPI directly to {@link ProbeMappingCache} with
 * zero {@code .exec} serialization, plus fingerprint parity checks between
 * instrumentation-time computation in {@code org.jacoco.core} and analysis-time
 * computation in {@code org.jacoco.tia}.
 */
class ShadedAgentTiaSpiIntegrationTest {

	static final class TargetService {

		int alpha(final int value) {
			return value > 0 ? value + 10 : value - 10;
		}

		String beta(final String input) {
			return switch (input) {
			case "a" -> "alpha";
			case "b" -> "beta";
			default -> "other";
			};
		}

		int failBeforeStandardProbe(final String nullable) {
			return nullable.length();
		}

	}

	record SampleRecord(String name, int count) {
		int compute(final int delta) {
			int total = count;
			try {
				if (delta > 0) {
					total += delta;
				} else {
					total -= delta;
				}
			} finally {
				total += 1;
			}
			return total;
		}
	}

	interface SampleInterface {
		default int helper(final int x) {
			return x * 3;
		}
	}

	@Test
	void instrumenter_layout_fingerprint_matches_probe_layout_fingerprint_compute_bit_for_bit()
			throws IOException {
		for (final Class<?> fixture : List.of(TargetService.class,
				SampleRecord.class, SampleInterface.class)) {
			final byte[] bytes = classBytesOf(fixture);
			for (final EntryProbePolicy policy : EntryProbePolicy.values()) {
				final ProbeLayoutFingerprint expected = ProbeLayoutFingerprint
						.compute(bytes, policy);

				final Instrumenter instrumenter = new Instrumenter(
						new LoggerRuntime());
				instrumenter
						.setEntryProbes(policy == EntryProbePolicy.SELECTIVE);
				final AtomicReference<ProbeLayoutInfo> observed = new AtomicReference<>();
				instrumenter.setProbeLayoutObserver(observed::set);
				instrumenter.instrument(bytes, fixture.getName());

				final ProbeLayoutInfo actual = observed.get();
				assertNotNull(actual, "Missing observed layout for " + fixture);
				assertEquals(expected.version(), actual.getFingerprintVersion(),
						"Version mismatch for " + fixture + " / " + policy);
				assertEquals(expected.value(), actual.getFingerprint(),
						"Digest mismatch for " + fixture + " / " + policy);
			}
		}
	}

	@Test
	void shaded_agent_spi_should_feed_probe_mapping_cache_without_exec_serialization_under_none()
			throws Exception {
		runSubprocess("NONE");
	}

	@Test
	void shaded_agent_spi_should_feed_probe_mapping_cache_with_entry_probes_under_selective()
			throws Exception {
		runSubprocess("SELECTIVE");
	}

	private static void runSubprocess(final String policy) throws Exception {
		final File agentJar = AgentJar.extractToTempLocation();
		try {
			final String childClasspath = filterOutUnshadedAgentRt(
					System.getProperty("java.class.path"));
			final String javaBin = new File(System.getProperty("java.home"),
					"bin/java").getAbsolutePath();
			final boolean entryProbes = "SELECTIVE".equals(policy);
			final String targetName = TargetService.class.getName();
			final String agentArg = "-javaagent:" + agentJar.getAbsolutePath()
					+ "=output=none,dumponexit=false,sessionid=tia-e2e-"
					+ policy + ",includes=" + targetName + ",entryprobes="
					+ entryProbes;
			final ProcessBuilder pb = new ProcessBuilder(javaBin, agentArg,
					"-cp", childClasspath, SubprocessRunner.class.getName(),
					policy);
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
			assertEquals(0, exit, "Shaded agent TIA E2E subprocess failed for "
					+ policy + ":\n" + output);
			assertTrue(output.toString().contains("OK:" + policy),
					"Missing success marker:\n" + output);
		} finally {
			agentJar.delete();
		}
	}

	private static String filterOutUnshadedAgentRt(final String classpath) {
		final String sep = File.pathSeparator;
		final StringBuilder filtered = new StringBuilder();
		for (final String entry : classpath
				.split(java.util.regex.Pattern.quote(sep))) {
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

	private static byte[] classBytesOf(final Class<?> type) throws IOException {
		final String resource = "/" + type.getName().replace('.', '/')
				+ ".class";
		try (InputStream in = type.getResourceAsStream(resource)) {
			assertNotNull(in, "Resource not found: " + resource);
			return InputStreams.readFully(in);
		}
	}

	/**
	 * Executed in a forked JVM attached to the shaded {@code jacocoagent.jar}
	 * without unshaded {@code org.jacoco.agent.rt} on the classpath.
	 */
	public static final class SubprocessRunner {

		public static void main(final String[] args) throws Exception {
			final String policyName = args[0];
			final EntryProbePolicy expectedPolicy = EntryProbePolicy
					.valueOf(policyName);
			if (!TiaRT.isAvailable()) {
				throw new AssertionError("TiaRT is not available");
			}
			final ITiaAgent agent = TiaRT.getAgent();
			if (!policyName.equals(agent.getEntryProbePolicy().name())) {
				throw new AssertionError(
						"Policy mismatch: " + agent.getEntryProbePolicy());
			}

			final byte[] targetBytes = classBytesOf(TargetService.class);
			final String targetVmName = TargetService.class.getName()
					.replace('.', '/');
			final ProbeMappingCache cache = new ProbeMappingCache();

			final TargetService service = new TargetService();
			// Drain constructor hits before per-test intervals
			drain(agent);

			// Test 1: execute alpha only
			if (service.alpha(5) != 15) {
				throw new AssertionError("alpha returned unexpected value");
			}
			final CapturedEvidence alphaEvidence = collectSingleClass(agent,
					targetVmName, "inv-alpha", "att-1");
			assertLayoutMatches(targetBytes, expectedPolicy,
					alphaEvidence.layout);

			final ProbeMappingResult alphaRes = cache.resolve(targetBytes,
					FilterPolicy.STANDARD,
					toProbeEvidence(alphaEvidence, expectedPolicy));
			final ProbeMappingResult.Resolved alphaResolved = requireResolved(
					alphaRes);
			assertContainsMethod(alphaResolved.hitMethods(), "alpha");
			assertDoesNotContainMethod(alphaResolved.hitMethods(), "beta");

			// Test 2: execute beta only (cache hit, zero rebuilds)
			if (!"beta".equals(service.beta("b"))) {
				throw new AssertionError("beta returned unexpected value");
			}
			final CapturedEvidence betaEvidence = collectSingleClass(agent,
					targetVmName, "inv-beta", "att-1");
			final ProbeMappingResult betaRes = cache.resolve(targetBytes,
					FilterPolicy.STANDARD,
					toProbeEvidence(betaEvidence, expectedPolicy));
			final ProbeMappingResult.Resolved betaResolved = requireResolved(
					betaRes);
			assertContainsMethod(betaResolved.hitMethods(), "beta");
			assertDoesNotContainMethod(betaResolved.hitMethods(), "alpha");
			if (cache.stats().builds() != 1L || cache.stats().hits() != 1L) {
				throw new AssertionError(
						"Unexpected cache stats: " + cache.stats());
			}

			// Tampered layout fingerprint must be rejected by ProbeMappingCache
			final ProbeEvidence tampered = new ProbeEvidence(
					toProbeHits(betaEvidence), expectedPolicy,
					new ProbeLayoutFingerprint(1,
							"0000000000000000000000000000000000000000000000000000000000000000"));
			final ProbeMappingResult rejected = cache.resolve(targetBytes,
					FilterPolicy.STANDARD, tampered);
			if (!(rejected instanceof ProbeMappingResult.Unavailable u) || u
					.reason() != UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH) {
				throw new AssertionError(
						"Expected LAYOUT_FINGERPRINT_MISMATCH, got: "
								+ rejected);
			}

			// Under SELECTIVE, an implicit NPE before any standard probe must
			// still be captured via entry probe and resolved by cache.
			if (expectedPolicy == EntryProbePolicy.SELECTIVE) {
				try {
					service.failBeforeStandardProbe(null);
					throw new AssertionError("Expected NullPointerException");
				} catch (final NullPointerException expected) {
				}
				final CapturedEvidence entryEvidence = collectSingleClass(agent,
						targetVmName, "inv-npe", "att-1");
				final ProbeMappingResult entryRes = cache.resolve(targetBytes,
						FilterPolicy.STANDARD,
						toProbeEvidence(entryEvidence, expectedPolicy));
				final ProbeMappingResult.Resolved entryResolved = requireResolved(
						entryRes);
				if (!entryResolved.entryEvidenceAvailable()) {
					throw new AssertionError(
							"Expected entryEvidenceAvailable=true");
				}
				assertContainsMethod(entryResolved.enteredMethods(),
						"failBeforeStandardProbe");
			}

			System.out.println("OK:" + policyName);
		}

		private static void drain(final ITiaAgent agent) {
			agent.collectHitsAndReset(
					TiaCollectionRequest.quiescent(TiaUncertaintyScope.JVM),
					new ITiaEvidenceListener() {
						@Override
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
						}

						@Override
						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance layout) {
						}

						@Override
						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
						}
					});
		}

		private static CapturedEvidence collectSingleClass(
				final ITiaAgent agent, final String targetVmName,
				final String invocationId, final String attemptId) {
			final Map<String, CapturedEvidence> captured = new HashMap<>();
			final TiaCollectionRequest request = TiaCollectionRequest.builder()
					.quiescent(true).scope(TiaUncertaintyScope.INVOCATION)
					.testRunId("e2e-run").invocationId(invocationId)
					.attemptId(attemptId).build();
			final TiaCollectionOutcome outcome = agent
					.collectHitsAndReset(request, new ITiaEvidenceListener() {
						@Override
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
						}

						@Override
						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance layout) {
							captured.put(className, new CapturedEvidence(
									classId, className, probes, layout));
						}

						@Override
						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
						}
					});
			if (!outcome.isCollectionSucceeded() || !outcome.isDelivered()
					|| !outcome.isComplete()) {
				throw new AssertionError(
						"Expected complete collection outcome: " + outcome);
			}
			final CapturedEvidence ev = captured.get(targetVmName);
			if (ev == null) {
				throw new AssertionError("Missing hits for " + targetVmName
						+ ", got " + captured.keySet());
			}
			return ev;
		}

		private static void assertLayoutMatches(final byte[] targetBytes,
				final EntryProbePolicy policy,
				final TiaClassLayoutProvenance layout) {
			if (!layout.hasFingerprint()) {
				throw new AssertionError("Missing layout fingerprint");
			}
			if (layout.getEntryProbePolicy() != TiaEntryProbePolicy
					.valueOf(policy.name())) {
				throw new AssertionError(
						"Unexpected provenance policy: " + layout);
			}
			final ProbeLayoutFingerprint expected = ProbeLayoutFingerprint
					.compute(targetBytes, policy);
			if (expected.version() != layout.getFingerprintVersion()
					|| !expected.value().equals(layout.getFingerprint())) {
				throw new AssertionError("Fingerprint mismatch: expected "
						+ expected + " got " + layout);
			}
		}

		private static ProbeHits toProbeHits(final CapturedEvidence ev) {
			final List<Integer> hitIds = new ArrayList<>();
			for (int i = 0; i < ev.probes.length; i++) {
				if (ev.probes[i]) {
					hitIds.add(Integer.valueOf(i));
				}
			}
			return new ProbeHits(ev.classId, ev.className, ev.probes.length,
					hitIds);
		}

		private static ProbeEvidence toProbeEvidence(final CapturedEvidence ev,
				final EntryProbePolicy policy) {
			final ProbeLayoutFingerprint fp = ev.layout.hasFingerprint()
					? new ProbeLayoutFingerprint(
							ev.layout.getFingerprintVersion(),
							ev.layout.getFingerprint())
					: null;
			return new ProbeEvidence(toProbeHits(ev), policy, fp);
		}

		private static ProbeMappingResult.Resolved requireResolved(
				final ProbeMappingResult result) {
			if (result instanceof ProbeMappingResult.Resolved r) {
				return r;
			}
			throw new AssertionError("Expected Resolved, got: " + result);
		}

		private static void assertContainsMethod(final Set<MethodId> methods,
				final String name) {
			for (final MethodId m : methods) {
				if (name.equals(m.name())) {
					return;
				}
			}
			throw new AssertionError(
					"Expected method " + name + " in " + methods);
		}

		private static void assertDoesNotContainMethod(
				final Set<MethodId> methods, final String name) {
			for (final MethodId m : methods) {
				if (name.equals(m.name())) {
					throw new AssertionError(
							"Did not expect method " + name + " in " + methods);
				}
			}
		}

		private record CapturedEvidence(long classId, String className,
				boolean[] probes, TiaClassLayoutProvenance layout) {
		}

	}

}
