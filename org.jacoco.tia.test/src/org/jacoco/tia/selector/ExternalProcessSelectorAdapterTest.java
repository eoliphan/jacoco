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
package org.jacoco.tia.selector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.ClassIdentity;
import org.jacoco.tia.ExpectedExecution;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ReconciledInvocationEvidence;
import org.jacoco.tia.ReconciledRunEvidence;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ExternalSelectorConfig} and
 * {@link ExternalProcessSelectorAdapter}.
 */
class ExternalProcessSelectorAdapterTest {

	private static final CorpusScope CORPUS = new CorpusScope("corpus-1",
			"rev-1", List.of("pkg/Foo"), "Declared corpus only.");

	private static final MutantDescriptor MUTANT = new MutantDescriptor("m-1",
			"JAVA", "RECORDS", "Mutate foo",
			List.of(ChangedTarget.ofMethod("pkg/Foo", "bar", "(I)I"),
					ChangedTarget.ofLines("pkg/Callee", Set.of(20, 25))));

	@Test
	void unconfigured_command_reports_unavailable_without_invoking_process() {
		final ExternalSelectorConfig config = ExternalSelectorConfig
				.fromProperties(new Properties());
		assertTrue(config.command().isEmpty());
		assertEquals("external-selector", config.selectorName());
		assertEquals("unpinned", config.pinnedVersion());
		assertEquals(30_000L, config.timeoutMillis());

		final ExternalProcessSelectorAdapter adapter = new ExternalProcessSelectorAdapter(
				config, (cmd, stdin, timeout) -> {
					throw new AssertionError("Should not invoke executor");
				});

		final SelectorAvailability availability = adapter.checkAvailability();
		assertFalse(availability.available());
		assertNull(availability.provenance().observedVersion());
		assertTrue(
				availability.unavailabilityReason().contains("not configured"));

		final SelectionResult result = adapter.selectTests(
				new SelectionRequest(CORPUS, sampleBaseline(), MUTANT));
		assertFalse(result.available());
		assertTrue(result.selectedInvocations().isEmpty());
		assertTrue(result.unavailabilityReason().contains("not configured"));
	}

	@Test
	void parses_properties_including_args_configuration_and_timeout() {
		final Properties props = new Properties();
		props.setProperty("tia.selector.name", "prethink");
		props.setProperty("tia.selector.version", "1.4.0");
		props.setProperty("tia.selector.command", "/usr/bin/prethink");
		props.setProperty("tia.selector.args", "--tia-mode,--strict");
		props.setProperty("tia.selector.config.staticGraph", "true");
		props.setProperty("tia.selector.config.scope", "declared");
		props.setProperty("tia.selector.timeoutMillis", "5000");

		final ExternalSelectorConfig config = ExternalSelectorConfig
				.fromProperties(props);
		assertEquals("prethink", config.selectorName());
		assertEquals("1.4.0", config.pinnedVersion());
		assertEquals(List.of("/usr/bin/prethink", "--tia-mode", "--strict"),
				config.command());
		assertEquals(Map.of("scope", "declared", "staticGraph", "true"),
				config.configuration());
		assertEquals(5000L, config.timeoutMillis());
	}

	@Test
	void validates_config_invariants() {
		assertThrows(IllegalArgumentException.class,
				() -> new ExternalSelectorConfig(" ", "1.0", List.of("cmd"),
						Map.of(), 1000L));
		assertThrows(IllegalArgumentException.class,
				() -> new ExternalSelectorConfig("s", " ", List.of("cmd"),
						Map.of(), 1000L));
		assertThrows(IllegalArgumentException.class,
				() -> new ExternalSelectorConfig("s", "1.0", List.of(" "),
						Map.of(), 1000L));
		assertThrows(IllegalArgumentException.class,
				() -> new ExternalSelectorConfig("s", "1.0", List.of("cmd"),
						Map.of(" ", "v"), 1000L));
		assertThrows(IllegalArgumentException.class,
				() -> new ExternalSelectorConfig("s", "1.0", List.of("cmd"),
						Map.of(), 0L));
		final Properties badTimeout = new Properties();
		badTimeout.setProperty("tia.selector.timeoutMillis", "not-a-number");
		assertThrows(IllegalArgumentException.class,
				() -> ExternalSelectorConfig.fromProperties(badTimeout));
	}

	@Test
	void encodes_full_protocol_and_parses_pinned_version_and_selected_tests() {
		final ExternalSelectorConfig config = new ExternalSelectorConfig(
				"prethink", "2.1.0", List.of("fake-selector"),
				Map.of("policy", "conservative"), 5000L);
		final List<String> capturedStdins = new ArrayList<>();
		final ExternalProcessSelectorAdapter adapter = new ExternalProcessSelectorAdapter(
				config, (cmd, stdin, timeout) -> {
					capturedStdins.add(stdin);
					if (stdin.contains("OP=VERSION\n")) {
						return new ExternalProcessSelectorAdapter.CommandOutcome(
								0, "VERSION=2.1.0\n", "", false);
					}
					return new ExternalProcessSelectorAdapter.CommandOutcome(0,
							"VERSION=2.1.0\nSELECTED=inv-1\nSELECTED=inv-2\n",
							"", false);
				});

		final SelectorAvailability availability = adapter.checkAvailability();
		assertTrue(availability.available());
		assertEquals("2.1.0", availability.provenance().observedVersion());
		assertEquals("external-process", availability.provenance().adapterId());
		assertTrue(capturedStdins.get(0).contains("PROTOCOL=1\n"));
		assertTrue(capturedStdins.get(0).contains("OP=VERSION\n"));
		assertTrue(capturedStdins.get(0)
				.contains("CONFIG\tpolicy\tconservative\n"));

		final SelectionResult result = adapter.selectTests(
				new SelectionRequest(CORPUS, sampleBaseline(), MUTANT));
		assertTrue(result.available());
		assertEquals(Set.of("inv-1", "inv-2"), result.selectedInvocations());
		final String selectStdin = capturedStdins.get(1);
		assertTrue(selectStdin.contains("OP=SELECT\n"));
		assertTrue(selectStdin.contains("CORPUS_ID=corpus-1\n"));
		assertTrue(selectStdin.contains("REVISION=rev-1\n"));
		assertTrue(selectStdin.contains("MUTANT_ID=m-1\n"));
		assertTrue(
				selectStdin.contains("CHANGED_TARGET\tpkg/Foo\tbar\t(I)I\t\n"));
		assertTrue(selectStdin
				.contains("CHANGED_TARGET\tpkg/Callee\t\t\t20,25\n"));
		assertTrue(selectStdin.contains("INVOCATION\tinv-1\tCOMPLETE\n"));
		assertTrue(selectStdin
				.contains("DIRECT_METHOD\tinv-1\tpkg/Foo\tbar\t(I)I\n"));
		assertTrue(selectStdin
				.contains("SHARED_METHOD\tinv-1\tpkg/Shared\tinit\t()V\n"));
		assertTrue(selectStdin
				.contains("UNRESOLVED_METHOD\tinv-1\tpkg/Late\trun\t()V\n"));
		assertTrue(selectStdin
				.contains("ENTERED_METHOD\tinv-1\tpkg/Impl\tboom\t()V\n"));
		assertTrue(selectStdin
				.contains("INLINE_FRAGMENT\tinv-1\tpkg/Callee\t20,25\n"));
	}

	@Test
	void rejects_version_mismatch_missing_version_nonzero_exit_timeout_and_io_error() {
		final ExternalSelectorConfig config = new ExternalSelectorConfig(
				"prethink", "2.1.0", List.of("fake-selector"), Map.of(), 1000L);
		final SelectionRequest req = new SelectionRequest(CORPUS,
				sampleBaseline(), MUTANT);

		// Version mismatch on availability check
		final ExternalProcessSelectorAdapter wrongVer = new ExternalProcessSelectorAdapter(
				config,
				(cmd, stdin,
						timeout) -> new ExternalProcessSelectorAdapter.CommandOutcome(
								0, "VERSION=9.9.9\n", "", false));
		final SelectorAvailability wrongAvail = wrongVer.checkAvailability();
		assertFalse(wrongAvail.available());
		assertEquals("9.9.9", wrongAvail.provenance().observedVersion());
		assertTrue(wrongAvail.unavailabilityReason().contains("mismatch"));
		final SelectionResult wrongSel = wrongVer.selectTests(req);
		assertFalse(wrongSel.available());
		assertTrue(wrongSel.unavailabilityReason().contains("mismatch"));

		// Missing VERSION line
		final ExternalProcessSelectorAdapter noVer = new ExternalProcessSelectorAdapter(
				config,
				(cmd, stdin,
						timeout) -> new ExternalProcessSelectorAdapter.CommandOutcome(
								0, "SELECTED=inv-1\n", "", false));
		assertFalse(noVer.checkAvailability().available());
		assertFalse(noVer.selectTests(req).available());

		// Non-zero exit code
		final ExternalProcessSelectorAdapter failExit = new ExternalProcessSelectorAdapter(
				config,
				(cmd, stdin,
						timeout) -> new ExternalProcessSelectorAdapter.CommandOutcome(
								2, "", "selector crashed", false));
		final SelectorAvailability failAvail = failExit.checkAvailability();
		assertFalse(failAvail.available());
		assertTrue(failAvail.unavailabilityReason().contains("exit code 2"));
		assertTrue(
				failAvail.unavailabilityReason().contains("selector crashed"));
		assertFalse(failExit.selectTests(req).available());

		// Timeout
		final ExternalProcessSelectorAdapter timedOut = new ExternalProcessSelectorAdapter(
				config,
				(cmd, stdin,
						timeout) -> new ExternalProcessSelectorAdapter.CommandOutcome(
								-1, "", "", true));
		assertTrue(timedOut.checkAvailability().unavailabilityReason()
				.contains("timed out"));
		assertTrue(timedOut.selectTests(req).unavailabilityReason()
				.contains("timed out"));

		// IOException (e.g. executable missing)
		final ExternalProcessSelectorAdapter ioErr = new ExternalProcessSelectorAdapter(
				config, (cmd, stdin, timeout) -> {
					throw new IOException("No such file");
				});
		assertTrue(ioErr.checkAvailability().unavailabilityReason()
				.contains("No such file"));
		assertTrue(ioErr.selectTests(req).unavailabilityReason()
				.contains("No such file"));

		// InterruptedException restores interrupt flag and reports unavailable
		final AtomicReference<Boolean> interruptedAfter = new AtomicReference<>();
		final ExternalProcessSelectorAdapter interrupted = new ExternalProcessSelectorAdapter(
				config, (cmd, stdin, timeout) -> {
					throw new InterruptedException("cancelled");
				});
		final SelectorAvailability intAvail = interrupted.checkAvailability();
		interruptedAfter.set(Boolean.valueOf(Thread.interrupted()));
		assertFalse(intAvail.available());
		assertTrue(interruptedAfter.get().booleanValue());
		assertTrue(intAvail.unavailabilityReason().contains("interrupted"));

		final SelectionResult intSel = interrupted.selectTests(req);
		assertTrue(Thread.interrupted());
		assertFalse(intSel.available());
		assertTrue(intSel.unavailabilityReason().contains("interrupted"));
	}

	@Test
	void default_process_executor_runs_real_subprocess_and_handles_missing_binary() {
		final String javaBin = new File(System.getProperty("java.home"),
				"bin/java").getAbsolutePath();
		final String cp = System.getProperty("java.class.path");
		final ExternalSelectorConfig config = new ExternalSelectorConfig(
				"echo-selector", "1.0.0",
				List.of(javaBin, "-cp", cp, EchoSelectorMain.class.getName()),
				Map.of("mode", "echo"), 10_000L);
		final ExternalProcessSelectorAdapter adapter = new ExternalProcessSelectorAdapter(
				config);

		final SelectorAvailability avail = adapter.checkAvailability();
		assertTrue(avail.available(), () -> "Expected available: " + avail);
		assertEquals("1.0.0", avail.provenance().observedVersion());

		final SelectionResult sel = adapter.selectTests(
				new SelectionRequest(CORPUS, sampleBaseline(), MUTANT));
		assertTrue(sel.available());
		assertEquals(Set.of("inv-1"), sel.selectedInvocations());

		// Real subprocess timeout kills hung process and reports unavailable
		final ExternalSelectorConfig slow = new ExternalSelectorConfig(
				"slow-selector", "1.0.0", List.of(javaBin, "-cp", cp,
						EchoSelectorMain.class.getName(), "--sleep"),
				Map.of(), 100L);
		final SelectorAvailability slowAvail = new ExternalProcessSelectorAdapter(
				slow).checkAvailability();
		assertFalse(slowAvail.available());
		assertTrue(slowAvail.unavailabilityReason().contains("timed out"));

		// Missing executable fails gracefully as unavailable
		final ExternalSelectorConfig missing = new ExternalSelectorConfig(
				"missing-selector", "1.0.0",
				List.of("/nonexistent/jacoco-tia-selector-binary"), Map.of(),
				5000L);
		final SelectorAvailability missingAvail = new ExternalProcessSelectorAdapter(
				missing).checkAvailability();
		assertFalse(missingAvail.available());
	}

	private static ReconciledRunEvidence sampleBaseline() {
		final ClassIdentity fooId = new ClassIdentity(1L, "pkg/Foo");
		final ClassIdentity sharedId = new ClassIdentity(2L, "pkg/Shared");
		final ClassIdentity lateId = new ClassIdentity(3L, "pkg/Late");
		final ClassIdentity implId = new ClassIdentity(4L, "pkg/Impl");

		final ClassEvidence directFoo = new ClassEvidence(fooId,
				Set.of(new MethodId("bar", "(I)I")), Set.of(10),
				Map.of("pkg/Callee", Set.of(20, 25)), Set.of(), true);
		final ClassEvidence shared = new ClassEvidence(sharedId,
				Set.of(new MethodId("init", "()V")), Set.of(), Map.of(),
				Set.of(), true);
		final ClassEvidence late = new ClassEvidence(lateId,
				Set.of(new MethodId("run", "()V")), Set.of(), Map.of(),
				Set.of(), true);
		final ClassEvidence entered = new ClassEvidence(implId, Set.of(),
				Set.of(), Map.of(), Set.of(new MethodId("boom", "()V")), true);

		final ReconciledInvocationEvidence inv = new ReconciledInvocationEvidence(
				"baseline-run", new ExpectedExecution("inv-1", "c1", "jvm-1"),
				List.of(), Map.of(fooId, directFoo, implId, entered),
				Map.of(sharedId, shared), Map.of(lateId, late),
				Map.of(fooId, directFoo, sharedId, shared, lateId, late, implId,
						entered),
				List.of(), List.of(), List.of(),
				TiaEvidenceCompleteness.COMPLETE, null, null, List.of());
		return new ReconciledRunEvidence("baseline-run", Map.of("inv-1", inv),
				List.of(), List.of(), List.of(), List.of(), List.of(),
				TiaEvidenceCompleteness.COMPLETE, null);
	}

	/**
	 * Minimal test subprocess implementing the protocol for real-process tests.
	 */
	public static final class EchoSelectorMain {
		public static void main(final String[] args) throws Exception {
			for (final String arg : args) {
				if ("--sleep".equals(arg)) {
					Thread.sleep(5_000L);
					return;
				}
			}
			boolean selectOp = false;
			final List<String> invocations = new ArrayList<>();
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					if ("OP=SELECT".equals(line)) {
						selectOp = true;
					} else if (line.startsWith("INVOCATION\t")) {
						final String[] parts = line.split("\t");
						if (parts.length >= 2) {
							invocations.add(parts[1]);
						}
					}
				}
			}
			System.out.println("VERSION=1.0.0");
			if (selectOp) {
				for (final String inv : invocations) {
					System.out.println("SELECTED=" + inv);
				}
			}
		}
	}

}
