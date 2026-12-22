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
package org.jacoco.doc.coverage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AggregateCoverageVerifierTest {

	@Rule
	public final TemporaryFolder temp = new TemporaryFolder();

	@Test
	public void should_pass_when_all_packages_meet_thresholds_and_record_branchless_package()
			throws Exception {
		Path report = writeFile("jacoco.xml",
				"<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
						+ "<!DOCTYPE report PUBLIC \"-//JACOCO//DTD Report 1.1//EN\" \"report.dtd\">"
						+ "<report name=\"JaCoCo\">"
						+ "<group name=\"org.jacoco.core\">"
						+ "<package name=\"org/jacoco/core/data\">"
						+ "<class name=\"org/jacoco/core/data/Dummy\">"
						+ "<counter type=\"LINE\" missed=\"50\" covered=\"50\"/>"
						+ "</class>"
						+ "<counter type=\"LINE\" missed=\"2\" covered=\"207\"/>"
						+ "<counter type=\"BRANCH\" missed=\"0\" covered=\"60\"/>"
						+ "</package>" + "</group>"
						+ "<group name=\"org.jacoco.agent.rt\">"
						+ "<package name=\"org/jacoco/agent/rt\">"
						+ "<counter type=\"LINE\" missed=\"1\" covered=\"0\"/>"
						+ "</package>" + "</group>" + "</report>");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data,org.jacoco.agent.rt\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=90.0\n"
						+ "package.org.jacoco.agent.rt.LINE=record\n"
						+ "package.org.jacoco.agent.rt.BRANCH=branchless\n");

		AggregateCoverageVerifier.VerificationResult result = AggregateCoverageVerifier
				.verify(report, config, Collections.<String> emptyList());

		assertTrue("Expected passing result: " + result.formatSummary(),
				result.isPassed());
		assertEquals(0, result.getFailures().size());
		String summary = result.formatSummary();
		assertTrue(summary.contains("org.jacoco.core.data"));
		assertTrue(summary.contains("99.04%"));
		assertTrue(summary.contains("org.jacoco.agent.rt"));
		assertTrue(summary.contains("0.00%"));
		assertTrue(summary.contains("N/A (branchless)"));
	}

	@Test
	public void should_fail_when_threshold_or_override_exceeds_observed_coverage()
			throws Exception {
		Path report = writeFile("jacoco.xml",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
						+ "<report name=\"JaCoCo\">"
						+ "<group name=\"org.jacoco.core\">"
						+ "<package name=\"org/jacoco/core/data\">"
						+ "<counter type=\"LINE\" missed=\"10\" covered=\"90\"/>"
						+ "<counter type=\"BRANCH\" missed=\"15\" covered=\"85\"/>"
						+ "</package>" + "</group>" + "</report>");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=80.0\n");

		AggregateCoverageVerifier.VerificationResult result = AggregateCoverageVerifier
				.verify(report, config, Collections
						.singletonList("org.jacoco.core.data:BRANCH=90.0"));

		assertTrue(!result.isPassed());
		assertEquals(2, result.getFailures().size());
		String summary = result.formatSummary();
		assertTrue(summary.contains("org.jacoco.core.data"));
		assertTrue(summary.contains("LINE"));
		assertTrue(summary.contains("90.00%"));
		assertTrue(summary.contains("95.0%"));
		assertTrue(summary.contains("BRANCH"));
		assertTrue(summary.contains("85.00%"));
		assertTrue(summary.contains("90.0%"));
	}

	@Test
	public void should_fail_when_report_file_is_missing_or_malformed()
			throws Exception {
		Path missingReport = temp.getRoot().toPath()
				.resolve("does-not-exist.xml");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=90.0\n");

		AggregateCoverageVerifier.VerificationResult missingResult = AggregateCoverageVerifier
				.verify(missingReport, config,
						Collections.<String> emptyList());
		assertTrue(!missingResult.isPassed());
		assertTrue(
				missingResult.formatSummary().contains("does-not-exist.xml"));

		Path malformedReport = writeFile("malformed.xml",
				"<report><broken></report>");
		AggregateCoverageVerifier.VerificationResult malformedResult = AggregateCoverageVerifier
				.verify(malformedReport, config,
						Collections.<String> emptyList());
		assertTrue(!malformedResult.isPassed());
		assertTrue(malformedResult.formatSummary().contains("malformed.xml"));
	}

	@Test
	public void should_fail_when_expected_package_is_missing_from_report()
			throws Exception {
		Path report = writeFile("jacoco.xml",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
						+ "<report name=\"JaCoCo\">"
						+ "<group name=\"org.jacoco.core\">"
						+ "<package name=\"org/jacoco/core/data\">"
						+ "<counter type=\"LINE\" missed=\"0\" covered=\"100\"/>"
						+ "<counter type=\"BRANCH\" missed=\"0\" covered=\"50\"/>"
						+ "</package>" + "</group>" + "</report>");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data,org.jacoco.core.runtime\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=90.0\n"
						+ "package.org.jacoco.core.runtime.LINE=95.0\n"
						+ "package.org.jacoco.core.runtime.BRANCH=90.0\n");

		AggregateCoverageVerifier.VerificationResult result = AggregateCoverageVerifier
				.verify(report, config, Collections.<String> emptyList());

		assertTrue(!result.isPassed());
		assertEquals(1, result.getFailures().size());
		assertTrue(result.getFailures().get(0)
				.contains("org.jacoco.core.runtime"));
		assertTrue(result.getFailures().get(0).contains("missing"));
	}

	@Test
	public void should_fail_when_required_line_or_branch_counter_is_missing()
			throws Exception {
		Path report = writeFile("jacoco.xml",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
						+ "<report name=\"JaCoCo\">"
						+ "<group name=\"org.jacoco.core\">"
						+ "<package name=\"org/jacoco/core/data\">"
						+ "<counter type=\"LINE\" missed=\"0\" covered=\"100\"/>"
						+ "</package>"
						+ "<package name=\"org/jacoco/core/runtime\">"
						+ "<counter type=\"BRANCH\" missed=\"0\" covered=\"50\"/>"
						+ "</package>" + "</group>"
						+ "<group name=\"org.jacoco.agent.rt\">"
						+ "<package name=\"org/jacoco/agent/rt\"/>" + "</group>"
						+ "</report>");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data,org.jacoco.core.runtime,org.jacoco.agent.rt\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=90.0\n"
						+ "package.org.jacoco.core.runtime.LINE=95.0\n"
						+ "package.org.jacoco.core.runtime.BRANCH=90.0\n"
						+ "package.org.jacoco.agent.rt.LINE=record\n"
						+ "package.org.jacoco.agent.rt.BRANCH=branchless\n");

		AggregateCoverageVerifier.VerificationResult result = AggregateCoverageVerifier
				.verify(report, config, Collections.<String> emptyList());

		assertTrue(!result.isPassed());
		assertEquals(3, result.getFailures().size());
		String summary = result.formatSummary();
		assertTrue(summary.contains("org.jacoco.core.data BRANCH: missing"));
		assertTrue(summary.contains("org.jacoco.core.runtime LINE: missing"));
		assertTrue(summary.contains("org.jacoco.agent.rt LINE: missing"));
	}

	@Test
	public void should_run_cli_write_summary_and_return_nonzero_on_failure()
			throws Exception {
		Path report = writeFile("jacoco.xml",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
						+ "<report name=\"JaCoCo\">"
						+ "<group name=\"org.jacoco.core\">"
						+ "<package name=\"org/jacoco/core/data\">"
						+ "<counter type=\"LINE\" missed=\"2\" covered=\"98\"/>"
						+ "<counter type=\"BRANCH\" missed=\"5\" covered=\"95\"/>"
						+ "</package>" + "</group>" + "</report>");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=90.0\n");
		Path summaryOut = temp.getRoot().toPath().resolve("out/summary.txt");

		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		ByteArrayOutputStream stderr = new ByteArrayOutputStream();
		int passCode = AggregateCoverageVerifier.run(
				new String[] { "--report", report.toString(), "--config",
						config.toString(), "--summary-out",
						summaryOut.toString() },
				new PrintStream(stdout, true, "UTF-8"),
				new PrintStream(stderr, true, "UTF-8"));
		assertEquals(0, passCode);
		assertTrue(Files.isRegularFile(summaryOut));
		String written = new String(Files.readAllBytes(summaryOut),
				StandardCharsets.UTF_8);
		assertTrue(written.contains("org.jacoco.core.data"));
		assertTrue(written.contains("98.00%"));

		ByteArrayOutputStream failOut = new ByteArrayOutputStream();
		ByteArrayOutputStream failErr = new ByteArrayOutputStream();
		int failCode = AggregateCoverageVerifier.run(
				new String[] { "--report", report.toString(), "--config",
						config.toString(), "--override",
						"org.jacoco.core.data:LINE=99.5" },
				new PrintStream(failOut, true, "UTF-8"),
				new PrintStream(failErr, true, "UTF-8"));
		assertEquals(1, failCode);
		assertTrue(failErr.toString("UTF-8")
				.contains("org.jacoco.core.data LINE"));
	}

	@Test
	public void should_reject_unknown_package_or_counter_in_override()
			throws Exception {
		Path report = writeFile("jacoco.xml",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
						+ "<report name=\"JaCoCo\">"
						+ "<group name=\"org.jacoco.core\">"
						+ "<package name=\"org/jacoco/core/data\">"
						+ "<counter type=\"LINE\" missed=\"0\" covered=\"100\"/>"
						+ "<counter type=\"BRANCH\" missed=\"0\" covered=\"50\"/>"
						+ "</package>" + "</group>" + "</report>");
		Path config = writeFile("thresholds.properties",
				"packages=org.jacoco.core.data\n"
						+ "package.org.jacoco.core.data.LINE=95.0\n"
						+ "package.org.jacoco.core.data.BRANCH=90.0\n");

		ByteArrayOutputStream out1 = new ByteArrayOutputStream();
		ByteArrayOutputStream err1 = new ByteArrayOutputStream();
		int unknownPkgCode = AggregateCoverageVerifier.run(
				new String[] { "--report=" + report, "--config=" + config,
						"--override=org.jacoco.core.typo:LINE=99.0" },
				new PrintStream(out1, true, "UTF-8"),
				new PrintStream(err1, true, "UTF-8"));
		assertEquals(1, unknownPkgCode);
		assertTrue(err1.toString("UTF-8").contains("Unknown package"));

		ByteArrayOutputStream out2 = new ByteArrayOutputStream();
		ByteArrayOutputStream err2 = new ByteArrayOutputStream();
		int badCounterCode = AggregateCoverageVerifier.run(
				new String[] { "--report=" + report, "--config=" + config,
						"--override=org.jacoco.core.data:INSTRUCTION=99.0" },
				new PrintStream(out2, true, "UTF-8"),
				new PrintStream(err2, true, "UTF-8"));
		assertEquals(1, badCounterCode);
		assertTrue(err2.toString("UTF-8").contains("Unsupported counter type"));
	}

	private Path writeFile(final String name, final String content)
			throws Exception {
		Path path = temp.newFile(name).toPath();
		Files.write(path, content.getBytes(StandardCharsets.UTF_8));
		return path;
	}

}
