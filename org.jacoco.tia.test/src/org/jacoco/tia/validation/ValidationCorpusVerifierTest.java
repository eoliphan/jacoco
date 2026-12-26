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
package org.jacoco.tia.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link ValidationCorpusVerifier}.
 */
class ValidationCorpusVerifierTest {

	@TempDir
	Path tempDir;

	@Test
	void discovers_modules_and_suites_dynamically_without_fixed_count()
			throws Exception {
		final Path repo = createSyntheticRepo(true);

		final ValidationCorpusVerifier.DiscoveryResult initial = ValidationCorpusVerifier
				.discover(repo, 25);

		assertTrue(initial.isPassed(), initial.failures().toString());
		assertEquals(
				List.of("org.jacoco.core.test.validation.java5",
						"org.jacoco.core.test.validation.kotlin"),
				initial.eligibleModuleNames());
		assertEquals(1, initial.excludedModules().size());
		assertEquals("org.jacoco.core.test.validation.java28",
				initial.excludedModules().get(0).moduleName());
		assertTrue(initial.excludedModules().get(0).reason().contains("28"));
		assertEquals(3, initial.suites().size());

		// Dynamically add a brand-new validation module and suite; discovery
		// picks it up automatically without any fixed count.
		addValidationModule(repo, "org.jacoco.core.test.validation.java25",
				"25", "org.jacoco.core.test.validation.java25",
				"FlexibleConstructorBodiesTest",
				"public class FlexibleConstructorBodiesTest extends ValidationTestBase {}");
		writeValidationAggregatorPom(repo,
				List.of("org.jacoco.core.test.validation.kotlin",
						"org.jacoco.core.test.validation.java25"));

		final ValidationCorpusVerifier.DiscoveryResult expanded = ValidationCorpusVerifier
				.discover(repo, 25);

		assertTrue(expanded.isPassed(), expanded.failures().toString());
		assertEquals(
				List.of("org.jacoco.core.test.validation.java25",
						"org.jacoco.core.test.validation.java5",
						"org.jacoco.core.test.validation.kotlin"),
				expanded.eligibleModuleNames());
		assertEquals(4, expanded.suites().size());
		assertTrue(expanded.suites().stream()
				.anyMatch(s -> s.className().equals(
						"org.jacoco.core.test.validation.java25.FlexibleConstructorBodiesTest")
						&& s.validationTestBase()));
	}

	@Test
	void fails_when_eligible_module_on_disk_is_omitted_from_aggregator_profile()
			throws Exception {
		final Path repo = createSyntheticRepo(false);

		final ValidationCorpusVerifier.DiscoveryResult result = ValidationCorpusVerifier
				.discover(repo, 25);

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream().anyMatch(
				msg -> msg.contains("org.jacoco.core.test.validation.kotlin")
						&& msg.contains("not active")));
	}

	@Test
	void verifies_matching_off_and_on_runs_and_publishes_corpus_report()
			throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertTrue(result.isPassed(), result.failures().toString());
		assertEquals(2, result.discovery().eligibleModules().size());
		assertEquals(3, result.suiteResults().size());
		assertTrue(result.totalEntryProbeSlots() > 0);

		final String fullReport = result.formatCorpusReport();
		assertTrue(fullReport.contains("Bytecode version: `25`"));
		assertTrue(fullReport.contains("-Xverify:all"));
		assertTrue(fullReport
				.contains("org.jacoco.core.test.validation.java5.FramesTest"));
		assertTrue(fullReport.contains(
				"org.jacoco.core.test.validation.java5.ExceptionsTest"));
		assertTrue(fullReport.contains(
				"org.jacoco.core.test.validation.kotlin.KotlinSampleTest"));
		assertTrue(
				fullReport.contains("org.jacoco.core.test.validation.java28"));

		final String summary = result.formatSummary();
		assertTrue(summary.contains("org.jacoco.core.test.validation.java5"));
		assertTrue(summary.contains("org.jacoco.core.test.validation.kotlin"));
		assertTrue(summary.contains("entry_probes_preserve_computed_frames"));
	}

	@Test
	void fails_on_unexpected_omission_of_surefire_report() throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);
		Files.delete(artifacts.resolve(
				"on-surefire/org.jacoco.core.test.validation.kotlin/TEST-org.jacoco.core.test.validation.kotlin.KotlinSampleTest.xml"));

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("KotlinSampleTest")
						&& msg.contains("entryProbes=true")));
	}

	@Test
	void fails_on_skipped_test_or_missing_strict_verifier_flag()
			throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);
		writeSurefireReport(artifacts.resolve(
				"on-surefire/org.jacoco.core.test.validation.java5/TEST-org.jacoco.core.test.validation.java5.ExceptionsTest.xml"),
				"org.jacoco.core.test.validation.java5.ExceptionsTest", 6, 0, 0,
				1, "", "25", "true", List.of("execute_assertions_in_comments"));

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("skipped=1")));
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("-Xverify:all")));
	}

	@Test
	void fails_when_standard_coverage_differs_between_off_and_on()
			throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);
		writeCoverageSnapshot(artifacts.resolve(
				"on-coverage/org.jacoco.core.test.validation.java5.ExceptionsTest.txt"),
				"org.jacoco.core.test.validation.java5.ExceptionsTest", true,
				"org/jacoco/core/test/validation/java5/targets/ExceptionsTarget",
				14,
				"bundle ExceptionsTest insn=1/19 branch=0/2 line=0/5 complexity=0/2 method=0/2 class=0/1\n");

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("ExceptionsTest")
						&& msg.contains("Standard coverage mismatch")));
	}

	@Test
	void fails_when_on_run_appends_zero_entry_probe_slots() throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);
		// Set ON probe counts equal to OFF probe counts (no entry probes
		// inserted).
		writeCoverageSnapshot(artifacts.resolve(
				"on-coverage/org.jacoco.core.test.validation.java5.ExceptionsTest.txt"),
				"org.jacoco.core.test.validation.java5.ExceptionsTest", true,
				"org/jacoco/core/test/validation/java5/targets/ExceptionsTarget",
				10,
				"bundle ExceptionsTest insn=0/20 branch=0/2 line=0/5 complexity=0/2 method=0/2 class=0/1\n");
		writeCoverageSnapshot(artifacts.resolve(
				"on-coverage/org.jacoco.core.test.validation.kotlin.KotlinSampleTest.txt"),
				"org.jacoco.core.test.validation.kotlin.KotlinSampleTest", true,
				"org/jacoco/core/test/validation/kotlin/targets/KotlinSampleTarget",
				8,
				"bundle KotlinSampleTest insn=0/12 branch=0/0 line=0/3 complexity=0/1 method=0/1 class=0/1\n");

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("zero entry-probe slots")));
	}

	@Test
	void fails_when_frames_test_entry_probe_case_is_missing() throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);
		writeSurefireReport(artifacts.resolve(
				"on-surefire/org.jacoco.core.test.validation.java5/TEST-org.jacoco.core.test.validation.java5.FramesTest.xml"),
				"org.jacoco.core.test.validation.java5.FramesTest", 11, 0, 0, 0,
				"-Xverify:all", "25", "true",
				List.of("boolean_expressions", "constructors"));

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream().anyMatch(
				msg -> msg.contains("entry_probes_preserve_computed_frames")));
	}

	@Test
	void fails_when_coverage_snapshot_has_invalid_entry_probes_flag_or_no_probe_counts()
			throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);

		writeFile(artifacts.resolve(
				"off-coverage/org.jacoco.core.test.validation.java5.ExceptionsTest.txt"),
				"testClass=org.jacoco.core.test.validation.java5.ExceptionsTest\n"
						+ "entryProbes=invalid\n"
						+ "probeCount.org/jacoco/core/test/validation/java5/targets/ExceptionsTarget=10\n"
						+ "---COVERAGE---\n"
						+ "bundle ExceptionsTest insn=0/20 branch=0/2 line=0/5 complexity=0/2 method=0/2 class=0/1\n");
		writeFile(artifacts.resolve(
				"off-coverage/org.jacoco.core.test.validation.kotlin.KotlinSampleTest.txt"),
				"testClass=org.jacoco.core.test.validation.kotlin.KotlinSampleTest\n"
						+ "entryProbes=false\n" + "---COVERAGE---\n"
						+ "bundle KotlinSampleTest insn=0/12 branch=0/0 line=0/3 complexity=0/1 method=0/1 class=0/1\n");

		final ValidationCorpusVerifier.VerificationResult result = ValidationCorpusVerifier
				.verify(repo, 25, artifacts.resolve("off-surefire"),
						artifacts.resolve("on-surefire"),
						artifacts.resolve("off-coverage"),
						artifacts.resolve("on-coverage"));

		assertFalse(result.isPassed());
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("Invalid entryProbes value")));
		assertTrue(result.failures().stream()
				.anyMatch(msg -> msg.contains("No instrumented classes")));
	}

	@Test
	void cli_discover_and_verify_write_expected_outputs() throws Exception {
		final Path repo = createSyntheticRepo(true);
		final Path artifacts = tempDir.resolve("artifacts");
		populatePassingArtifacts(artifacts, 25);

		final ByteArrayOutputStream discoverOut = new ByteArrayOutputStream();
		final ByteArrayOutputStream discoverErr = new ByteArrayOutputStream();
		final int discoverExit = ValidationCorpusVerifier.run(
				new String[] { "discover", "--repo-root=" + repo,
						"--bytecode-version=25" },
				new PrintStream(discoverOut, true, StandardCharsets.UTF_8),
				new PrintStream(discoverErr, true, StandardCharsets.UTF_8));
		assertEquals(0, discoverExit,
				discoverErr.toString(StandardCharsets.UTF_8));
		assertEquals(
				"org.jacoco.core.test.validation.java5,org.jacoco.core.test.validation.kotlin",
				discoverOut.toString(StandardCharsets.UTF_8).trim());

		final Path reportOut = tempDir.resolve("out/corpus-report.md");
		final Path summaryOut = tempDir.resolve("out/corpus-summary.md");
		final ByteArrayOutputStream verifyOut = new ByteArrayOutputStream();
		final ByteArrayOutputStream verifyErr = new ByteArrayOutputStream();
		final int verifyExit = ValidationCorpusVerifier.run(new String[] {
				"verify", "--repo-root=" + repo, "--bytecode-version=25",
				"--off-surefire-root=" + artifacts.resolve("off-surefire"),
				"--on-surefire-root=" + artifacts.resolve("on-surefire"),
				"--off-coverage-dir=" + artifacts.resolve("off-coverage"),
				"--on-coverage-dir=" + artifacts.resolve("on-coverage"),
				"--report-out=" + reportOut, "--summary-out=" + summaryOut },
				new PrintStream(verifyOut, true, StandardCharsets.UTF_8),
				new PrintStream(verifyErr, true, StandardCharsets.UTF_8));
		assertEquals(0, verifyExit, verifyErr.toString(StandardCharsets.UTF_8));
		assertTrue(Files.isRegularFile(reportOut));
		assertTrue(Files.isRegularFile(summaryOut));
		assertTrue(Files.readString(reportOut, StandardCharsets.UTF_8)
				.contains("KotlinSampleTest"));
	}

	private Path createSyntheticRepo(final boolean includeKotlinInProfile)
			throws IOException {
		final Path repo = tempDir.resolve("repo-" + includeKotlinInProfile);
		Files.createDirectories(repo);

		addValidationModule(repo, "org.jacoco.core.test.validation.java5", null,
				"org.jacoco.core.test.validation.java5", "FramesTest",
				"public class FramesTest {}");
		writeJavaFile(repo,
				"org.jacoco.core.test.validation.java5/src/org/jacoco/core/test/validation/java5/ExceptionsTest.java",
				"package org.jacoco.core.test.validation.java5;\n"
						+ "import org.jacoco.core.test.validation.ValidationTestBase;\n"
						+ "public class ExceptionsTest extends ValidationTestBase {}\n");

		addValidationModule(repo, "org.jacoco.core.test.validation.kotlin",
				null, "org.jacoco.core.test.validation.kotlin",
				"KotlinSampleTest",
				"public class KotlinSampleTest extends KotlinValidationTestBase {}");
		writeJavaFile(repo,
				"org.jacoco.core.test.validation.kotlin/src/org/jacoco/core/test/validation/kotlin/KotlinValidationTestBase.java",
				"package org.jacoco.core.test.validation.kotlin;\n"
						+ "import org.jacoco.core.test.validation.ValidationTestBase;\n"
						+ "public abstract class KotlinValidationTestBase extends ValidationTestBase {}\n");

		addValidationModule(repo, "org.jacoco.core.test.validation.java28",
				"28", "org.jacoco.core.test.validation.java28",
				"ValueClassTest",
				"public class ValueClassTest extends ValidationTestBase {}");

		writeValidationAggregatorPom(repo,
				includeKotlinInProfile
						? List.of("org.jacoco.core.test.validation.kotlin")
						: List.of());
		return repo;
	}

	private void addValidationModule(final Path repo, final String moduleName,
			final String bytecodeVersion, final String pkg,
			final String testClassName, final String classDecl)
			throws IOException {
		final String props = bytecodeVersion == null ? ""
				: "  <properties><bytecode.version>" + bytecodeVersion
						+ "</bytecode.version></properties>\n";
		final String pom = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<project>\n" + "  <artifactId>" + moduleName
				+ "</artifactId>\n" + props + "</project>\n";
		writeFile(repo.resolve(moduleName).resolve("pom.xml"), pom);
		writeJavaFile(repo,
				moduleName + "/src/" + pkg.replace('.', '/') + "/"
						+ testClassName + ".java",
				"package " + pkg + ";\n" + classDecl + "\n");
	}

	private void writeValidationAggregatorPom(final Path repo,
			final List<String> profileModules) throws IOException {
		final StringBuilder modulesXml = new StringBuilder();
		modulesXml
				.append("        <module>../org.jacoco.benchmarks</module>\n");
		for (final String mod : profileModules) {
			modulesXml.append("        <module>../").append(mod)
					.append("</module>\n");
		}
		final String pom = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<project>\n"
				+ "  <artifactId>org.jacoco.core.test.validation</artifactId>\n"
				+ "  <modules>\n"
				+ "    <module>../org.jacoco.core.test.validation.java5</module>\n"
				+ "  </modules>\n" + "  <profiles>\n" + "    <profile>\n"
				+ "      <id>java25-bytecode</id>\n" + "      <activation>\n"
				+ "        <property>\n"
				+ "          <name>bytecode.version</name>\n"
				+ "          <value>25</value>\n" + "        </property>\n"
				+ "      </activation>\n" + "      <modules>\n" + modulesXml
				+ "      </modules>\n" + "    </profile>\n" + "  </profiles>\n"
				+ "</project>\n";
		writeFile(repo.resolve("org.jacoco.core.test.validation/pom.xml"), pom);
	}

	private void populatePassingArtifacts(final Path root,
			final int bytecodeVersion) throws IOException {
		final String bc = String.valueOf(bytecodeVersion);
		for (final boolean entryProbes : new boolean[] { false, true }) {
			final String prefix = entryProbes ? "on" : "off";
			final String flag = String.valueOf(entryProbes);
			writeSurefireReport(root.resolve(prefix
					+ "-surefire/org.jacoco.core.test.validation.java5/TEST-org.jacoco.core.test.validation.java5.FramesTest.xml"),
					"org.jacoco.core.test.validation.java5.FramesTest", 12, 0,
					0, 0, "-Xverify:all", bc, flag,
					List.of("boolean_expressions",
							"entry_probes_preserve_computed_frames"));
			writeSurefireReport(root.resolve(prefix
					+ "-surefire/org.jacoco.core.test.validation.java5/TEST-org.jacoco.core.test.validation.java5.ExceptionsTest.xml"),
					"org.jacoco.core.test.validation.java5.ExceptionsTest", 6,
					0, 0, 0, "-Xverify:all", bc, flag,
					List.of("execute_assertions_in_comments"));
			writeSurefireReport(root.resolve(prefix
					+ "-surefire/org.jacoco.core.test.validation.kotlin/TEST-org.jacoco.core.test.validation.kotlin.KotlinSampleTest.xml"),
					"org.jacoco.core.test.validation.kotlin.KotlinSampleTest",
					6, 0, 0, 0, "-Xverify:all", bc, flag,
					List.of("execute_assertions_in_comments"));

			writeCoverageSnapshot(root.resolve(prefix
					+ "-coverage/org.jacoco.core.test.validation.java5.ExceptionsTest.txt"),
					"org.jacoco.core.test.validation.java5.ExceptionsTest",
					entryProbes,
					"org/jacoco/core/test/validation/java5/targets/ExceptionsTarget",
					entryProbes ? 14 : 10,
					"bundle ExceptionsTest insn=0/20 branch=0/2 line=0/5 complexity=0/2 method=0/2 class=0/1\n");
			writeCoverageSnapshot(root.resolve(prefix
					+ "-coverage/org.jacoco.core.test.validation.kotlin.KotlinSampleTest.txt"),
					"org.jacoco.core.test.validation.kotlin.KotlinSampleTest",
					entryProbes,
					"org/jacoco/core/test/validation/kotlin/targets/KotlinSampleTarget",
					entryProbes ? 11 : 8,
					"bundle KotlinSampleTest insn=0/12 branch=0/0 line=0/3 complexity=0/1 method=0/1 class=0/1\n");
		}
	}

	private void writeSurefireReport(final Path file, final String className,
			final int tests, final int errors, final int failures,
			final int skipped, final String jvmArgs,
			final String bytecodeVersion, final String entryProbes,
			final List<String> testCases) throws IOException {
		final StringBuilder cases = new StringBuilder();
		for (final String tc : testCases) {
			cases.append("  <testcase name=\"").append(tc)
					.append("\" classname=\"").append(className)
					.append("\" time=\"0.001\"/>\n");
		}
		final String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<testsuite name=\"" + className + "\" tests=\"" + tests
				+ "\" errors=\"" + errors + "\" failures=\"" + failures
				+ "\" skipped=\"" + skipped + "\">\n" + "  <properties>\n"
				+ "    <property name=\"jvm.args\" value=\"" + jvmArgs
				+ "\"/>\n" + "    <property name=\"bytecode.version\" value=\""
				+ bytecodeVersion + "\"/>\n"
				+ "    <property name=\"jacoco.validation.entryprobes\" value=\""
				+ entryProbes + "\"/>\n" + "  </properties>\n" + cases
				+ "</testsuite>\n";
		writeFile(file, xml);
	}

	private void writeCoverageSnapshot(final Path file, final String testClass,
			final boolean entryProbes, final String targetClass,
			final int probeCount, final String coverageBody)
			throws IOException {
		final String content = "testClass=" + testClass + "\n" + "entryProbes="
				+ entryProbes + "\n" + "probeCount." + targetClass + "="
				+ probeCount + "\n" + "---COVERAGE---\n" + coverageBody;
		writeFile(file, content);
	}

	private void writeJavaFile(final Path repo, final String relativePath,
			final String content) throws IOException {
		writeFile(repo.resolve(relativePath), content);
	}

	private void writeFile(final Path file, final String content)
			throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}

}
