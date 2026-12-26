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

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Dynamically discovers JaCoCo validation modules and suites, verifies
 * execution with strict JVM verification ({@code -Xverify:all}) with
 * method-entry probes both off and on, checks standard coverage equivalence,
 * fails closed on unexpected omissions, and publishes the exercised corpus
 * report.
 */
public final class ValidationCorpusVerifier {

	private static final String VALIDATION_AGGREGATOR = "org.jacoco.core.test.validation";
	private static final String VALIDATION_MODULE_PREFIX = VALIDATION_AGGREGATOR
			+ ".";
	private static final String FRAMES_TEST_CLASS = "org.jacoco.core.test.validation.java5.FramesTest";
	private static final String FRAMES_ENTRY_PROBE_METHOD = "entry_probes_preserve_computed_frames";
	private static final String COVERAGE_MARKER = "---COVERAGE---";

	private static final Pattern JAVA_MODULE_VERSION = Pattern
			.compile("^org\\.jacoco\\.core\\.test\\.validation\\.java(\\d+)$");
	private static final Pattern PACKAGE_DECL = Pattern
			.compile("(?m)^\\s*package\\s+([a-zA-Z0-9_.]+)\\s*;");
	private static final Pattern CLASS_DECL = Pattern.compile(
			"\\b(abstract\\s+)?class\\s+([A-Za-z0-9_$]+)(?:\\s+extends\\s+([A-Za-z0-9_$.]+))?");

	private ValidationCorpusVerifier() {
	}

	public record ExcludedModule(String moduleName, String reason) {
	}

	public record DiscoveredSuite(String moduleName, String className,
			boolean validationTestBase) {
	}

	public record DiscoveredModule(String moduleName,
			Integer declaredBytecodeVersion, List<DiscoveredSuite> suites) {
	}

	public record DiscoveryResult(int targetBytecodeVersion,
			List<DiscoveredModule> eligibleModules,
			List<ExcludedModule> excludedModules, List<String> failures) {

		public boolean isPassed() {
			return failures.isEmpty();
		}

		public List<String> eligibleModuleNames() {
			final List<String> names = new ArrayList<>();
			for (final DiscoveredModule module : eligibleModules) {
				names.add(module.moduleName());
			}
			return Collections.unmodifiableList(names);
		}

		public List<DiscoveredSuite> suites() {
			final List<DiscoveredSuite> all = new ArrayList<>();
			for (final DiscoveredModule module : eligibleModules) {
				all.addAll(module.suites());
			}
			return Collections.unmodifiableList(all);
		}
	}

	public record SuiteVerification(DiscoveredSuite suite, int offTests,
			int onTests, int offClasses, int onClasses, int entryProbeSlots,
			String coverageStatus) {
	}

	public record VerificationResult(DiscoveryResult discovery,
			List<SuiteVerification> suiteResults, int totalOffTests,
			int totalOnTests, int totalEntryProbeSlots,
			boolean framesEntryProbesVerified, List<String> failures) {

		public boolean isPassed() {
			return failures.isEmpty();
		}

		public String formatSummary() {
			final StringBuilder sb = new StringBuilder();
			sb.append(
					"### Validation corpus with method-entry probes (bytecode ")
					.append(discovery.targetBytecodeVersion()).append(")\n\n");
			sb.append("- Status: **").append(isPassed() ? "PASS" : "FAIL")
					.append("**\n");
			sb.append("- Bytecode version: `")
					.append(discovery.targetBytecodeVersion()).append("`\n");
			sb.append("- JVM verifier: `-Xverify:all`\n");
			sb.append("- Discovered eligible modules: `")
					.append(discovery.eligibleModules().size()).append("`\n");
			sb.append("- Exercised validation suites: `")
					.append(suiteResults.size()).append("`\n");
			sb.append("- JUnit tests executed (entryProbes=false / true): `")
					.append(totalOffTests).append("` / `").append(totalOnTests)
					.append("`\n");
			sb.append("- Tail-appended entry-probe slots observed: `")
					.append(totalEntryProbeSlots).append("`\n");
			sb.append("- `FramesTest` (`").append(FRAMES_ENTRY_PROBE_METHOD)
					.append("`): `")
					.append(framesEntryProbesVerified ? "PASS" : "MISSING")
					.append("`\n\n");

			sb.append(
					"| Module | Suites | Tests (off / on) | Entry-probe slots | Standard coverage |\n");
			sb.append("| --- | ---: | ---: | ---: | --- |\n");
			final Map<String, List<SuiteVerification>> byModule = groupByModule(
					suiteResults);
			for (final DiscoveredModule module : discovery.eligibleModules()) {
				final List<SuiteVerification> modSuites = byModule
						.getOrDefault(module.moduleName(), List.of());
				int off = 0;
				int on = 0;
				int slots = 0;
				boolean allMatched = true;
				for (final SuiteVerification sv : modSuites) {
					off += sv.offTests();
					on += sv.onTests();
					slots += sv.entryProbeSlots();
					if (sv.coverageStatus().startsWith("MISMATCH")
							|| sv.coverageStatus().startsWith("MISSING")) {
						allMatched = false;
					}
				}
				sb.append("| `").append(module.moduleName()).append("` | ")
						.append(modSuites.size()).append(" | ").append(off)
						.append(" / ").append(on).append(" | ").append(slots)
						.append(" | ")
						.append(allMatched ? "identical" : "mismatch")
						.append(" |\n");
			}

			if (!discovery.excludedModules().isEmpty()) {
				sb.append("\nExcluded modules (expected for bytecode ")
						.append(discovery.targetBytecodeVersion())
						.append("):\n");
				for (final ExcludedModule excluded : discovery
						.excludedModules()) {
					sb.append("- `").append(excluded.moduleName()).append("`: ")
							.append(excluded.reason()).append('\n');
				}
			}

			if (!failures.isEmpty()) {
				sb.append("\nFailures:\n");
				for (final String failure : failures) {
					sb.append("- ").append(failure).append('\n');
				}
			}
			return sb.toString();
		}

		public String formatCorpusReport() {
			final StringBuilder sb = new StringBuilder();
			sb.append(formatSummary());
			sb.append("\n#### Exercised validation suites\n\n");
			sb.append(
					"| Module | Suite | Tests (off / on) | Entry-probe slots | Standard coverage |\n");
			sb.append("| --- | --- | ---: | ---: | --- |\n");
			for (final SuiteVerification sv : suiteResults) {
				sb.append("| `").append(sv.suite().moduleName()).append("` | `")
						.append(sv.suite().className()).append("` | ")
						.append(sv.offTests()).append(" / ")
						.append(sv.onTests()).append(" | ")
						.append(sv.entryProbeSlots()).append(" | ")
						.append(sv.coverageStatus()).append(" |\n");
			}
			return sb.toString();
		}
	}

	private record SurefireSuiteData(String name, int tests, int errors,
			int failures, int skipped, Map<String, String> properties,
			Map<String, Boolean> passedTestCases) {
	}

	private record CoverageSnapshotData(String testClass, boolean entryProbes,
			Map<String, Integer> probeCounts, String canonicalCoverage) {
	}

	public static DiscoveryResult discover(final Path repoRoot,
			final int targetBytecodeVersion) throws IOException {
		final List<String> failures = new ArrayList<>();
		final List<DiscoveredModule> eligibleModules = new ArrayList<>();
		final List<ExcludedModule> excludedModules = new ArrayList<>();

		if (targetBytecodeVersion <= 0) {
			failures.add("Invalid target bytecode version: "
					+ targetBytecodeVersion);
			return new DiscoveryResult(targetBytecodeVersion, List.of(),
					List.of(), Collections.unmodifiableList(failures));
		}

		final List<Path> moduleDirs = findValidationModuleDirs(repoRoot);
		if (moduleDirs.isEmpty()) {
			failures.add("No validation modules matching '"
					+ VALIDATION_MODULE_PREFIX + "*' found under " + repoRoot);
			return new DiscoveryResult(targetBytecodeVersion, List.of(),
					List.of(), Collections.unmodifiableList(failures));
		}

		final Path aggregatorPom = repoRoot.resolve(VALIDATION_AGGREGATOR)
				.resolve("pom.xml");
		final Set<String> activeInAggregator = readActiveValidationModules(
				aggregatorPom, targetBytecodeVersion, failures);

		final Set<String> diskModuleNames = new TreeSet<>();
		for (final Path moduleDir : moduleDirs) {
			final String moduleName = moduleDir.getFileName().toString();
			diskModuleNames.add(moduleName);
			final Integer requiredBytecode = readRequiredBytecodeVersion(
					moduleDir, moduleName, failures);

			if (requiredBytecode != null
					&& requiredBytecode.intValue() > targetBytecodeVersion) {
				if (activeInAggregator.contains(moduleName)) {
					failures.add("Incompatible validation module " + moduleName
							+ " (requires bytecode " + requiredBytecode
							+ ") is unexpectedly active in "
							+ VALIDATION_AGGREGATOR + "/pom.xml for bytecode "
							+ targetBytecodeVersion);
				} else {
					excludedModules.add(new ExcludedModule(moduleName,
							"requires bytecode version " + requiredBytecode
									+ " > target " + targetBytecodeVersion));
				}
				continue;
			}

			if (!activeInAggregator.isEmpty()
					&& !activeInAggregator.contains(moduleName)) {
				failures.add("Unexpected omission: eligible validation module "
						+ moduleName + " is not active in "
						+ VALIDATION_AGGREGATOR
						+ "/pom.xml for bytecode.version="
						+ targetBytecodeVersion);
				continue;
			}

			final List<DiscoveredSuite> suites = discoverSuitesInModule(
					moduleDir, moduleName, failures);
			if (suites.isEmpty()) {
				failures.add("Unexpected omission: eligible validation module "
						+ moduleName + " contains zero discovered test suites");
			}
			eligibleModules.add(new DiscoveredModule(moduleName,
					requiredBytecode, Collections.unmodifiableList(suites)));
		}

		for (final String activeModule : activeInAggregator) {
			if (!diskModuleNames.contains(activeModule)) {
				failures.add("Validation module " + activeModule
						+ " declared in " + VALIDATION_AGGREGATOR
						+ "/pom.xml does not exist on disk");
			}
		}

		if (eligibleModules.isEmpty()) {
			failures.add(
					"Zero eligible validation modules discovered for bytecode.version="
							+ targetBytecodeVersion);
		}

		return new DiscoveryResult(targetBytecodeVersion,
				Collections.unmodifiableList(eligibleModules),
				Collections.unmodifiableList(excludedModules),
				Collections.unmodifiableList(failures));
	}

	public static VerificationResult verify(final Path repoRoot,
			final int targetBytecodeVersion, final Path offSurefireRoot,
			final Path onSurefireRoot, final Path offCoverageDir,
			final Path onCoverageDir) throws IOException {
		final DiscoveryResult discovery = discover(repoRoot,
				targetBytecodeVersion);
		final List<String> failures = new ArrayList<>(discovery.failures());
		final List<SuiteVerification> suiteResults = new ArrayList<>();

		int totalOffTests = 0;
		int totalOnTests = 0;
		int totalEntryProbeSlots = 0;
		boolean framesDiscovered = false;
		boolean framesEntryProbesVerified = false;
		int validationTestBaseCount = 0;

		final String expectedBytecode = String.valueOf(targetBytecodeVersion);

		for (final DiscoveredModule module : discovery.eligibleModules()) {
			final Set<String> expectedSuiteNames = new TreeSet<>();
			for (final DiscoveredSuite suite : module.suites()) {
				expectedSuiteNames.add(suite.className());
				if (FRAMES_TEST_CLASS.equals(suite.className())) {
					framesDiscovered = true;
				}

				final SurefireSuiteData offReport = verifySurefireReport(
						offSurefireRoot, suite, expectedBytecode, false,
						failures);
				final SurefireSuiteData onReport = verifySurefireReport(
						onSurefireRoot, suite, expectedBytecode, true,
						failures);

				final int offTests = offReport == null ? 0 : offReport.tests();
				final int onTests = onReport == null ? 0 : onReport.tests();
				totalOffTests += offTests;
				totalOnTests += onTests;

				if (offReport != null && onReport != null
						&& offTests != onTests) {
					failures.add("Test count mismatch for " + suite.className()
							+ ": entryProbes=false ran " + offTests
							+ ", entryProbes=true ran " + onTests);
				}

				if (FRAMES_TEST_CLASS.equals(suite.className())) {
					final boolean offFramesOk = offReport != null
							&& Boolean.TRUE.equals(offReport.passedTestCases()
									.get(FRAMES_ENTRY_PROBE_METHOD));
					final boolean onFramesOk = onReport != null
							&& Boolean.TRUE.equals(onReport.passedTestCases()
									.get(FRAMES_ENTRY_PROBE_METHOD));
					if (offFramesOk && onFramesOk) {
						framesEntryProbesVerified = true;
					} else {
						failures.add(FRAMES_TEST_CLASS
								+ " did not record passing testcase "
								+ FRAMES_ENTRY_PROBE_METHOD
								+ " in both off and on runs");
					}
				}

				int offClasses = 0;
				int onClasses = 0;
				int suiteEntrySlots = 0;
				final String coverageStatus;
				if (suite.validationTestBase()) {
					validationTestBaseCount++;
					final CoverageSnapshotData offSnap = readCoverageSnapshot(
							offCoverageDir, suite.className(), false, failures);
					final CoverageSnapshotData onSnap = readCoverageSnapshot(
							onCoverageDir, suite.className(), true, failures);
					if (offSnap == null || onSnap == null) {
						coverageStatus = "MISSING";
					} else {
						offClasses = offSnap.probeCounts().size();
						onClasses = onSnap.probeCounts().size();
						suiteEntrySlots = compareProbeCounts(suite.className(),
								offSnap.probeCounts(), onSnap.probeCounts(),
								failures);
						totalEntryProbeSlots += suiteEntrySlots;
						final String diff = findFirstDifference(
								offSnap.canonicalCoverage(),
								onSnap.canonicalCoverage());
						if (diff != null) {
							failures.add("Standard coverage mismatch for "
									+ suite.className() + ": " + diff);
							coverageStatus = "MISMATCH";
						} else {
							coverageStatus = "identical";
						}
					}
				} else {
					coverageStatus = "n/a (standalone)";
				}

				suiteResults.add(new SuiteVerification(suite, offTests, onTests,
						offClasses, onClasses, suiteEntrySlots,
						coverageStatus));
			}

			checkNoUnexpectedExtraReports(offSurefireRoot, module.moduleName(),
					expectedSuiteNames, "entryProbes=false", failures);
			checkNoUnexpectedExtraReports(onSurefireRoot, module.moduleName(),
					expectedSuiteNames, "entryProbes=true", failures);
		}

		if (!framesDiscovered) {
			failures.add("Required frame test suite " + FRAMES_TEST_CLASS
					+ " was not discovered in the validation corpus");
		}
		if (validationTestBaseCount > 0 && totalEntryProbeSlots <= 0) {
			failures.add(
					"entryProbes=true run appended zero entry-probe slots across "
							+ validationTestBaseCount
							+ " ValidationTestBase suites");
		}

		return new VerificationResult(discovery,
				Collections.unmodifiableList(suiteResults), totalOffTests,
				totalOnTests, totalEntryProbeSlots, framesEntryProbesVerified,
				Collections.unmodifiableList(failures));
	}

	public static int run(final String[] args, final PrintStream out,
			final PrintStream err) throws IOException {
		if (args.length == 0) {
			err.println(
					"Usage: ValidationCorpusVerifier <discover|verify> [--key=value ...]");
			return 2;
		}
		final String command = args[0];
		final Map<String, String> options = parseOptions(args, 1, err);
		if (options == null) {
			return 2;
		}

		if ("discover".equals(command)) {
			final Path repoRoot = requirePath(options, "repo-root", err);
			final Integer bytecodeVersion = requireInt(options,
					"bytecode-version", err);
			if (repoRoot == null || bytecodeVersion == null) {
				return 2;
			}
			final DiscoveryResult result = discover(repoRoot,
					bytecodeVersion.intValue());
			if (!result.isPassed()) {
				for (final String failure : result.failures()) {
					err.println("ERROR: " + failure);
				}
				return 1;
			}
			out.println(String.join(",", result.eligibleModuleNames()));
			return 0;
		}

		if ("verify".equals(command)) {
			final Path repoRoot = requirePath(options, "repo-root", err);
			final Integer bytecodeVersion = requireInt(options,
					"bytecode-version", err);
			final Path offSurefire = requirePath(options, "off-surefire-root",
					err);
			final Path onSurefire = requirePath(options, "on-surefire-root",
					err);
			final Path offCoverage = requirePath(options, "off-coverage-dir",
					err);
			final Path onCoverage = requirePath(options, "on-coverage-dir",
					err);
			if (repoRoot == null || bytecodeVersion == null
					|| offSurefire == null || onSurefire == null
					|| offCoverage == null || onCoverage == null) {
				return 2;
			}

			final VerificationResult result = verify(repoRoot,
					bytecodeVersion.intValue(), offSurefire, onSurefire,
					offCoverage, onCoverage);

			final String reportOut = options.get("report-out");
			if (reportOut != null && !reportOut.isEmpty()) {
				writeTextFile(Path.of(reportOut), result.formatCorpusReport());
			}
			final String summaryOut = options.get("summary-out");
			if (summaryOut != null && !summaryOut.isEmpty()) {
				writeTextFile(Path.of(summaryOut), result.formatSummary());
			}

			out.print(result.formatSummary());
			if (!result.isPassed()) {
				for (final String failure : result.failures()) {
					err.println("ERROR: " + failure);
				}
				return 1;
			}
			return 0;
		}

		err.println("Unknown command: " + command);
		return 2;
	}

	public static void main(final String[] args) throws IOException {
		final int exitCode = run(args, System.out, System.err);
		if (exitCode != 0) {
			System.exit(exitCode);
		}
	}

	private static List<Path> findValidationModuleDirs(final Path repoRoot)
			throws IOException {
		final List<Path> dirs = new ArrayList<>();
		try (Stream<Path> entries = Files.list(repoRoot)) {
			entries.filter(Files::isDirectory).filter(p -> {
				final String name = p.getFileName().toString();
				return name.startsWith(VALIDATION_MODULE_PREFIX)
						&& Files.isRegularFile(p.resolve("pom.xml"));
			}).sorted(Comparator.comparing(p -> p.getFileName().toString()))
					.forEach(dirs::add);
		}
		return dirs;
	}

	private static Set<String> readActiveValidationModules(
			final Path aggregatorPom, final int targetBytecodeVersion,
			final List<String> failures) throws IOException {
		final Set<String> active = new LinkedHashSet<>();
		if (!Files.isRegularFile(aggregatorPom)) {
			failures.add(
					"Validation aggregator POM not found: " + aggregatorPom);
			return active;
		}
		final Document doc = parseXml(aggregatorPom, failures);
		if (doc == null) {
			return active;
		}
		final Element project = doc.getDocumentElement();
		collectValidationModulesFromElement(project, active);

		final String targetStr = String.valueOf(targetBytecodeVersion);
		boolean matchedProfile = false;
		final Element profilesEl = directChildElement(project, "profiles");
		if (profilesEl != null) {
			for (final Element profile : directChildElements(profilesEl,
					"profile")) {
				if (isBytecodeProfile(profile, targetStr)) {
					matchedProfile = true;
					collectValidationModulesFromElement(profile, active);
				}
			}
		}
		if (!matchedProfile) {
			failures.add("No bytecode.version=" + targetStr
					+ " profile found in " + aggregatorPom);
		}
		return active;
	}

	private static boolean isBytecodeProfile(final Element profile,
			final String targetBytecode) {
		final Element activation = directChildElement(profile, "activation");
		if (activation == null) {
			return false;
		}
		for (final Element prop : directChildElements(activation, "property")) {
			final String name = directChildText(prop, "name");
			final String value = directChildText(prop, "value");
			if ("bytecode.version".equals(name)
					&& targetBytecode.equals(value)) {
				return true;
			}
		}
		return false;
	}

	private static void collectValidationModulesFromElement(
			final Element parent, final Set<String> out) {
		final Element modulesEl = directChildElement(parent, "modules");
		if (modulesEl == null) {
			return;
		}
		for (final Element mod : directChildElements(modulesEl, "module")) {
			String raw = mod.getTextContent().trim();
			while (raw.startsWith("../")) {
				raw = raw.substring(3);
			}
			if (raw.startsWith(VALIDATION_MODULE_PREFIX)) {
				out.add(raw);
			}
		}
	}

	private static Integer readRequiredBytecodeVersion(final Path moduleDir,
			final String moduleName, final List<String> failures)
			throws IOException {
		final Path pom = moduleDir.resolve("pom.xml");
		final Document doc = parseXml(pom, failures);
		if (doc != null) {
			final Element properties = directChildElement(
					doc.getDocumentElement(), "properties");
			if (properties != null) {
				final String raw = directChildText(properties,
						"bytecode.version");
				if (raw != null && !raw.isEmpty()) {
					try {
						return Integer.valueOf(parseJavaVersionNumber(raw));
					} catch (final NumberFormatException e) {
						failures.add("Invalid bytecode.version '" + raw
								+ "' in " + pom);
						return null;
					}
				}
			}
		}
		final Matcher m = JAVA_MODULE_VERSION.matcher(moduleName);
		if (m.matches()) {
			return Integer.valueOf(Integer.parseInt(m.group(1)));
		}
		return null;
	}

	private static int parseJavaVersionNumber(final String raw) {
		if (raw.startsWith("1.")) {
			return Integer.parseInt(raw.substring(2));
		}
		return Integer.parseInt(raw);
	}

	private static List<DiscoveredSuite> discoverSuitesInModule(
			final Path moduleDir, final String moduleName,
			final List<String> failures) throws IOException {
		final Path srcDir = moduleDir.resolve("src");
		if (!Files.isDirectory(srcDir)) {
			failures.add("Source directory missing for module " + moduleName
					+ ": " + srcDir);
			return List.of();
		}

		final Map<String, String> superClassBySimpleName = new HashMap<>();
		final Map<String, String> fqcnByFile = new TreeMap<>();
		final Map<String, String> simpleNameByFqcn = new HashMap<>();

		try (Stream<Path> paths = Files.walk(srcDir)) {
			final List<Path> javaFiles = paths
					.filter(p -> Files.isRegularFile(p)
							&& p.getFileName().toString().endsWith(".java"))
					.sorted().toList();
			for (final Path javaFile : javaFiles) {
				final String content = Files.readString(javaFile,
						StandardCharsets.UTF_8);
				final String fileName = javaFile.getFileName().toString();
				final String stem = fileName.substring(0,
						fileName.length() - ".java".length());
				final Matcher pkgMatcher = PACKAGE_DECL.matcher(content);
				final String pkg = pkgMatcher.find() ? pkgMatcher.group(1) : "";
				final String fqcn = pkg.isEmpty() ? stem : pkg + "." + stem;

				final Matcher clsMatcher = CLASS_DECL.matcher(content);
				boolean isAbstract = false;
				String superName = null;
				while (clsMatcher.find()) {
					if (stem.equals(clsMatcher.group(2))) {
						isAbstract = clsMatcher.group(1) != null;
						superName = clsMatcher.group(3);
						break;
					}
				}
				if (superName != null) {
					final int dot = superName.lastIndexOf('.');
					final String superSimple = dot >= 0
							? superName.substring(dot + 1)
							: superName;
					superClassBySimpleName.put(stem, superSimple);
				}
				if (matchesSurefireTestPattern(stem) && !isAbstract) {
					fqcnByFile.put(fqcn, stem);
					simpleNameByFqcn.put(fqcn, stem);
				}
			}
		}

		final List<DiscoveredSuite> suites = new ArrayList<>();
		for (final String fqcn : fqcnByFile.keySet()) {
			final String stem = simpleNameByFqcn.get(fqcn);
			final boolean isValidationBase = extendsValidationTestBase(stem,
					superClassBySimpleName);
			suites.add(new DiscoveredSuite(moduleName, fqcn, isValidationBase));
		}
		return suites;
	}

	private static boolean matchesSurefireTestPattern(final String simpleName) {
		return simpleName.startsWith("Test") || simpleName.endsWith("Test")
				|| simpleName.endsWith("Tests")
				|| simpleName.endsWith("TestCase");
	}

	private static boolean extendsValidationTestBase(final String simpleName,
			final Map<String, String> superClassBySimpleName) {
		String current = simpleName;
		final Set<String> visited = new HashSet<>();
		while (current != null && visited.add(current)) {
			final String parent = superClassBySimpleName.get(current);
			if ("ValidationTestBase".equals(parent)) {
				return true;
			}
			current = parent;
		}
		return false;
	}

	private static SurefireSuiteData verifySurefireReport(
			final Path surefireRoot, final DiscoveredSuite suite,
			final String expectedBytecode, final boolean expectedEntryProbes,
			final List<String> failures) throws IOException {
		final String modeLabel = "entryProbes=" + expectedEntryProbes;
		final Path reportFile = surefireRoot.resolve(suite.moduleName())
				.resolve("TEST-" + suite.className() + ".xml");
		if (!Files.isRegularFile(reportFile)) {
			failures.add("Missing Surefire report for " + suite.className()
					+ " (" + modeLabel + "): " + reportFile);
			return null;
		}

		final Document doc = parseXml(reportFile, failures);
		if (doc == null) {
			return null;
		}
		final Element root = doc.getDocumentElement();
		if (!"testsuite".equals(root.getTagName())) {
			failures.add("Malformed Surefire report (expected <testsuite>) at "
					+ reportFile);
			return null;
		}

		final String reportedName = root.getAttribute("name");
		if (!suite.className().equals(reportedName)) {
			failures.add("Surefire report name mismatch in " + reportFile
					+ ": expected " + suite.className() + ", found "
					+ reportedName);
		}
		final int tests = parseNonNegativeAttr(root, "tests", reportFile,
				failures);
		final int errors = parseNonNegativeAttr(root, "errors", reportFile,
				failures);
		final int failuresAttr = parseNonNegativeAttr(root, "failures",
				reportFile, failures);
		final int skipped = parseNonNegativeAttr(root, "skipped", reportFile,
				failures);

		if (tests < 1) {
			failures.add("Surefire report for " + suite.className() + " ("
					+ modeLabel + ") executed zero tests (tests=" + tests
					+ ")");
		}
		if (errors > 0 || failuresAttr > 0 || skipped > 0) {
			failures.add("Surefire report for " + suite.className() + " ("
					+ modeLabel + ") did not pass cleanly: tests=" + tests
					+ ", errors=" + errors + ", failures=" + failuresAttr
					+ ", skipped=" + skipped);
		}

		final Map<String, String> properties = new HashMap<>();
		final Element propsEl = directChildElement(root, "properties");
		if (propsEl != null) {
			for (final Element prop : directChildElements(propsEl,
					"property")) {
				properties.put(prop.getAttribute("name"),
						prop.getAttribute("value"));
			}
		}

		final String jvmArgs = properties.getOrDefault("jvm.args", "");
		if (!containsToken(jvmArgs, "-Xverify:all")) {
			failures.add("Strict JVM verification flag -Xverify:all missing "
					+ "from jvm.args for " + suite.className() + " ("
					+ modeLabel + "): '" + jvmArgs + "'");
		}
		final String actualBytecode = properties.get("bytecode.version");
		if (!expectedBytecode.equals(actualBytecode)) {
			failures.add("Unexpected bytecode.version for " + suite.className()
					+ " (" + modeLabel + "): expected '" + expectedBytecode
					+ "', found '" + actualBytecode + "'");
		}
		final String expectedFlag = String.valueOf(expectedEntryProbes);
		final String actualFlag = properties
				.get("jacoco.validation.entryprobes");
		if (!expectedFlag.equals(actualFlag)) {
			failures.add("Unexpected jacoco.validation.entryprobes for "
					+ suite.className() + " (" + modeLabel + "): expected '"
					+ expectedFlag + "', found '" + actualFlag + "'");
		}

		final Map<String, Boolean> passedCases = new HashMap<>();
		for (final Element tc : directChildElements(root, "testcase")) {
			final String tcName = tc.getAttribute("name");
			final boolean failedOrSkipped = directChildElement(tc,
					"failure") != null
					|| directChildElement(tc, "error") != null
					|| directChildElement(tc, "skipped") != null;
			passedCases.put(tcName, Boolean.valueOf(!failedOrSkipped));
		}

		return new SurefireSuiteData(reportedName, tests, errors, failuresAttr,
				skipped, properties, passedCases);
	}

	private static void checkNoUnexpectedExtraReports(final Path surefireRoot,
			final String moduleName, final Set<String> expectedSuiteNames,
			final String modeLabel, final List<String> failures)
			throws IOException {
		final Path moduleReportDir = surefireRoot.resolve(moduleName);
		if (!Files.isDirectory(moduleReportDir)) {
			return;
		}
		try (Stream<Path> entries = Files.list(moduleReportDir)) {
			entries.filter(Files::isRegularFile).forEach(file -> {
				final String name = file.getFileName().toString();
				if (name.startsWith("TEST-") && name.endsWith(".xml")) {
					final String className = name.substring("TEST-".length(),
							name.length() - ".xml".length());
					if (!expectedSuiteNames.contains(className)) {
						failures.add(
								"Undiscovered Surefire report in " + moduleName
										+ " (" + modeLabel + "): " + className);
					}
				}
			});
		}
	}

	private static CoverageSnapshotData readCoverageSnapshot(
			final Path coverageDir, final String suiteClassName,
			final boolean expectedEntryProbes, final List<String> failures)
			throws IOException {
		final String modeLabel = "entryProbes=" + expectedEntryProbes;
		final Path file = coverageDir.resolve(suiteClassName + ".txt");
		if (!Files.isRegularFile(file)) {
			failures.add("Missing coverage snapshot for " + suiteClassName
					+ " (" + modeLabel + "): " + file);
			return null;
		}
		final List<String> lines = Files.readAllLines(file,
				StandardCharsets.UTF_8);
		String testClass = null;
		Boolean entryProbes = null;
		final Map<String, Integer> probeCounts = new TreeMap<>();
		int coverageIdx = -1;

		for (int i = 0; i < lines.size(); i++) {
			final String line = lines.get(i);
			if (COVERAGE_MARKER.equals(line)) {
				coverageIdx = i + 1;
				break;
			}
			if (line.startsWith("testClass=")) {
				testClass = line.substring("testClass=".length());
			} else if (line.startsWith("entryProbes=")) {
				final String rawFlag = line.substring("entryProbes=".length());
				if ("true".equals(rawFlag)) {
					entryProbes = Boolean.TRUE;
				} else if ("false".equals(rawFlag)) {
					entryProbes = Boolean.FALSE;
				} else {
					failures.add("Invalid entryProbes value '" + rawFlag
							+ "' in " + file);
					return null;
				}
			} else if (line.startsWith("probeCount.")) {
				final int eq = line.indexOf('=');
				if (eq > "probeCount.".length()) {
					final String cls = line.substring("probeCount.".length(),
							eq);
					final String rawCount = line.substring(eq + 1);
					try {
						final int count = Integer.parseInt(rawCount);
						probeCounts.put(cls, Integer.valueOf(count));
					} catch (final NumberFormatException e) {
						failures.add("Invalid probeCount '" + rawCount
								+ "' for " + cls + " in " + file);
						return null;
					}
				}
			}
		}

		if (!suiteClassName.equals(testClass)) {
			failures.add("Coverage snapshot testClass mismatch in " + file
					+ ": expected " + suiteClassName + ", found " + testClass);
			return null;
		}
		if (entryProbes == null
				|| entryProbes.booleanValue() != expectedEntryProbes) {
			failures.add("Coverage snapshot entryProbes mismatch for "
					+ suiteClassName + ": expected " + expectedEntryProbes
					+ ", found " + entryProbes);
			return null;
		}
		if (coverageIdx < 0 || coverageIdx >= lines.size()) {
			failures.add("Coverage snapshot missing coverage section: " + file);
			return null;
		}

		final StringBuilder body = new StringBuilder();
		for (int i = coverageIdx; i < lines.size(); i++) {
			body.append(lines.get(i)).append('\n');
		}
		return new CoverageSnapshotData(testClass, entryProbes.booleanValue(),
				probeCounts, body.toString());
	}

	private static int compareProbeCounts(final String suiteClassName,
			final Map<String, Integer> offProbes,
			final Map<String, Integer> onProbes, final List<String> failures) {
		if (offProbes.isEmpty()) {
			failures.add("No instrumented classes recorded in " + suiteClassName
					+ " coverage snapshot (entryProbes=false)");
			return 0;
		}
		int entrySlots = 0;
		for (final Map.Entry<String, Integer> entry : offProbes.entrySet()) {
			final String cls = entry.getKey();
			final int offCount = entry.getValue().intValue();
			final Integer onCountObj = onProbes.get(cls);
			if (onCountObj == null) {
				failures.add("Class " + cls + " instrumented in "
						+ suiteClassName
						+ " with entryProbes=false is missing with entryProbes=true");
				continue;
			}
			final int onCount = onCountObj.intValue();
			if (onCount < offCount) {
				failures.add("Probe count shrank for " + cls + " in "
						+ suiteClassName + ": off=" + offCount + ", on="
						+ onCount);
			} else {
				entrySlots += (onCount - offCount);
			}
		}
		return entrySlots;
	}

	private static String findFirstDifference(final String offCoverage,
			final String onCoverage) {
		if (offCoverage.equals(onCoverage)) {
			return null;
		}
		final String[] offLines = offCoverage.split("\n", -1);
		final String[] onLines = onCoverage.split("\n", -1);
		final int max = Math.max(offLines.length, onLines.length);
		for (int i = 0; i < max; i++) {
			final String left = i < offLines.length ? offLines[i] : "<EOF>";
			final String right = i < onLines.length ? onLines[i] : "<EOF>";
			if (!left.equals(right)) {
				return "line " + (i + 1) + " off='" + left + "' vs on='" + right
						+ "'";
			}
		}
		return "coverage content differs";
	}

	private static boolean containsToken(final String text,
			final String token) {
		if (text == null || text.isBlank()) {
			return false;
		}
		return Arrays.asList(text.trim().split("\\s+")).contains(token);
	}

	private static int parseNonNegativeAttr(final Element el, final String attr,
			final Path file, final List<String> failures) {
		final String raw = el.getAttribute(attr);
		try {
			final int value = Integer.parseInt(raw);
			if (value < 0) {
				failures.add("Negative attribute '" + attr + "'=" + value
						+ " in " + file);
			}
			return value;
		} catch (final NumberFormatException e) {
			failures.add("Invalid integer attribute '" + attr + "'='" + raw
					+ "' in " + file);
			return -1;
		}
	}

	private static Document parseXml(final Path file,
			final List<String> failures) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			final DocumentBuilderFactory factory = DocumentBuilderFactory
					.newInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature(
					"http://apache.org/xml/features/disallow-doctype-decl",
					true);
			factory.setXIncludeAware(false);
			factory.setExpandEntityReferences(false);
			final DocumentBuilder builder = factory.newDocumentBuilder();
			return builder.parse(in);
		} catch (final ParserConfigurationException | SAXException e) {
			failures.add("Failed to parse XML " + file + ": " + e.getMessage());
			return null;
		}
	}

	private static Element directChildElement(final Element parent,
			final String tagName) {
		final NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			final Node node = children.item(i);
			if (node instanceof Element el && tagName.equals(el.getTagName())) {
				return el;
			}
		}
		return null;
	}

	private static List<Element> directChildElements(final Element parent,
			final String tagName) {
		final List<Element> result = new ArrayList<>();
		final NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			final Node node = children.item(i);
			if (node instanceof Element el && tagName.equals(el.getTagName())) {
				result.add(el);
			}
		}
		return result;
	}

	private static String directChildText(final Element parent,
			final String tagName) {
		final Element child = directChildElement(parent, tagName);
		return child == null ? null : child.getTextContent().trim();
	}

	private static Map<String, List<SuiteVerification>> groupByModule(
			final List<SuiteVerification> suiteResults) {
		final Map<String, List<SuiteVerification>> byModule = new LinkedHashMap<>();
		for (final SuiteVerification sv : suiteResults) {
			byModule.computeIfAbsent(sv.suite().moduleName(),
					k -> new ArrayList<>()).add(sv);
		}
		return byModule;
	}

	private static Map<String, String> parseOptions(final String[] args,
			final int startIdx, final PrintStream err) {
		final Map<String, String> options = new HashMap<>();
		for (int i = startIdx; i < args.length; i++) {
			final String arg = args[i];
			if (!arg.startsWith("--") || !arg.contains("=")) {
				err.println("Invalid option (expected --key=value): " + arg);
				return null;
			}
			final int eq = arg.indexOf('=');
			final String key = arg.substring(2, eq);
			final String value = arg.substring(eq + 1);
			options.put(key, value);
		}
		return options;
	}

	private static Path requirePath(final Map<String, String> options,
			final String key, final PrintStream err) {
		final String value = options.get(key);
		if (value == null || value.isBlank()) {
			err.println("Missing required option: --" + key + "=...");
			return null;
		}
		return Path.of(value);
	}

	private static Integer requireInt(final Map<String, String> options,
			final String key, final PrintStream err) {
		final String value = options.get(key);
		if (value == null || value.isBlank()) {
			err.println("Missing required option: --" + key + "=...");
			return null;
		}
		try {
			return Integer.valueOf(Integer.parseInt(value.trim()));
		} catch (final NumberFormatException e) {
			err.println("Invalid integer for --" + key + ": " + value);
			return null;
		}
	}

	private static void writeTextFile(final Path path, final String content)
			throws IOException {
		final Path parent = path.toAbsolutePath().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.writeString(path, content, StandardCharsets.UTF_8);
	}

}
