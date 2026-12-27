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
package org.jacoco.tia.corpus;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Dynamically discovers compiled JaCoCo validation fixtures across Java,
 * Kotlin, Scala and Groovy modules plus representative JDK classes, failing
 * closed on unexpected omissions.
 */
public final class ValidationCorpusDiscovery {

	/**
	 * Optional system property pointing to the JaCoCo repository root.
	 */
	public static final String CORPUS_ROOT_PROPERTY = "tia.corpus.root";

	/**
	 * Optional system property specifying the directory where corpus manifests
	 * are written.
	 */
	public static final String CORPUS_REPORT_DIR_PROPERTY = "tia.corpus.report.dir";

	/**
	 * Optional system property specifying the target Java bytecode level for
	 * which all matching {@code org.jacoco.core.test.validation.java<N>}
	 * modules with {@code N <= expectedBytecodeVersion} must be compiled.
	 */
	public static final String EXPECTED_BYTECODE_VERSION_PROPERTY = "tia.corpus.expectedBytecodeVersion";

	/**
	 * Representative standard JDK classes spanning collections, concurrency,
	 * streams/lambdas, enums, I/O, formatting, interfaces with default/static
	 * methods, bridges and Java 17+ APIs.
	 */
	public static final List<String> DEFAULT_JDK_CLASSES = List.of(
			"java/io/BufferedInputStream", "java/io/ByteArrayOutputStream",
			"java/lang/StackTraceElement", "java/lang/StringBuilder",
			"java/nio/charset/Charset", "java/time/Duration",
			"java/time/LocalDate", "java/util/ArrayDeque",
			"java/util/ArrayList", "java/util/Base64", "java/util/BitSet",
			"java/util/Comparator", "java/util/HexFormat",
			"java/util/LinkedList", "java/util/Objects", "java/util/Optional",
			"java/util/PriorityQueue", "java/util/StringJoiner",
			"java/util/concurrent/TimeUnit",
			"java/util/concurrent/atomic/AtomicInteger");

	private static final String COMPILE_REMEDIATION = "./mvnw -B -e test-compile -Ptia-fork -Dbytecode.version=21 "
			+ "-pl 'org.jacoco.core.test,org.jacoco.core.test.validation,"
			+ "!org.jacoco.doc,!jacoco,!org.jacoco.benchmarks,"
			+ "!org.jacoco.agent.rt.test,!org.jacoco.ant.test' "
			+ "-am -amd -Djacoco.skip=true";

	private ValidationCorpusDiscovery() {
	}

	/**
	 * Discovers the full corpus using the configured repository root and
	 * default required language groups and JDK classes.
	 *
	 * @return discovered validation corpus
	 * @throws IOException
	 *             if reading class files fails
	 */
	public static ValidationCorpus discoverDefault() throws IOException {
		final Path repoRoot = resolveRepoRoot();
		final int expectedBytecodeVersion = parseExpectedBytecodeVersion();
		return discover(repoRoot, LanguageGroup.REQUIRED_GROUPS,
				DEFAULT_JDK_CLASSES, expectedBytecodeVersion);
	}

	/**
	 * Resolves the repository root from {@value #CORPUS_ROOT_PROPERTY} or by
	 * walking up from the current working directory.
	 *
	 * @return absolute normalized path to the repository root
	 */
	public static Path resolveRepoRoot() {
		final String configured = System.getProperty(CORPUS_ROOT_PROPERTY);
		if (configured != null && !configured.isBlank()) {
			return Path.of(configured).toAbsolutePath().normalize();
		}
		Path current = Path.of("").toAbsolutePath().normalize();
		while (current != null) {
			if (Files.isDirectory(
					current.resolve("org.jacoco.core.test.validation"))) {
				return current;
			}
			current = current.getParent();
		}
		throw new IllegalStateException(
				"Unable to locate JaCoCo repository root containing org.jacoco.core.test.validation; "
						+ "set -D" + CORPUS_ROOT_PROPERTY + "=<repoRoot>");
	}

	/**
	 * Resolves the configured report output directory for published corpus
	 * manifests.
	 *
	 * @return path to the corpus report directory
	 */
	public static Path resolveReportDir() {
		final String configured = System
				.getProperty(CORPUS_REPORT_DIR_PROPERTY);
		if (configured != null && !configured.isBlank()) {
			return Path.of(configured).toAbsolutePath().normalize();
		}
		return Path.of("target", "tia-corpus-report").toAbsolutePath()
				.normalize();
	}

	/**
	 * Discovers compiled validation fixtures under {@code repoRoot} and loads
	 * {@link #DEFAULT_JDK_CLASSES}, requiring all
	 * {@link LanguageGroup#REQUIRED_GROUPS}.
	 *
	 * @param repoRoot
	 *            workspace root containing
	 *            {@code org.jacoco.core.test.validation.*} module directories
	 * @return discovered corpus
	 * @throws IOException
	 *             if reading class files fails
	 */
	public static ValidationCorpus discover(final Path repoRoot)
			throws IOException {
		return discover(repoRoot, LanguageGroup.REQUIRED_GROUPS,
				DEFAULT_JDK_CLASSES, -1);
	}

	/**
	 * Dynamically discovers compiled validation fixtures and JDK classes,
	 * enforcing fail-closed omission checks.
	 *
	 * @param repoRoot
	 *            workspace root containing
	 *            {@code org.jacoco.core.test.validation.*} module directories
	 * @param requiredGroups
	 *            language groups that must each contribute at least one class
	 * @param jdkClassNames
	 *            internal names of representative JDK classes to include
	 * @param expectedBytecodeVersion
	 *            if positive, every discovered
	 *            {@code org.jacoco.core.test.validation.java<N>} directory with
	 *            {@code N <= expectedBytecodeVersion} must be compiled
	 * @return discovered corpus
	 * @throws IOException
	 *             if reading class files fails
	 */
	public static ValidationCorpus discover(final Path repoRoot,
			final Set<LanguageGroup> requiredGroups,
			final List<String> jdkClassNames, final int expectedBytecodeVersion)
			throws IOException {
		Objects.requireNonNull(repoRoot, "repoRoot must not be null");
		Objects.requireNonNull(requiredGroups,
				"requiredGroups must not be null");
		Objects.requireNonNull(jdkClassNames, "jdkClassNames must not be null");

		final Path normalizedRoot = repoRoot.toAbsolutePath().normalize();
		if (!Files.isDirectory(normalizedRoot)) {
			throw new IllegalArgumentException(
					"Corpus repository root is not a directory: "
							+ normalizedRoot);
		}

		final List<Path> moduleDirs = findValidationModuleDirectories(
				normalizedRoot);
		final List<CorpusEntry> entries = new ArrayList<>();
		final Map<LanguageGroup, List<CorpusEntry>> entriesByGroup = new EnumMap<>(
				LanguageGroup.class);
		final Map<String, Integer> compiledModuleCounts = new TreeMap<>();
		final List<String> uncompiledModules = new ArrayList<>();
		final List<String> emptyCompiledModules = new ArrayList<>();
		final List<String> missingExpectedModules = new ArrayList<>();
		final List<String> missingJdkClasses = new ArrayList<>();

		for (final Path moduleDir : moduleDirs) {
			final String moduleName = moduleDir.getFileName().toString();
			final LanguageGroup group = LanguageGroup
					.fromValidationModuleName(moduleName);
			final Path classesDir = moduleDir.resolve("target")
					.resolve("classes");
			if (!Files.isDirectory(classesDir)) {
				uncompiledModules.add(moduleName);
				final int javaVer = LanguageGroup.javaModuleVersion(moduleName);
				if (expectedBytecodeVersion > 0 && javaVer > 0
						&& javaVer <= expectedBytecodeVersion) {
					missingExpectedModules.add(moduleName);
				}
				continue;
			}

			final List<Path> targetClassFiles = findTargetClassFiles(
					classesDir);
			if (targetClassFiles.isEmpty()) {
				emptyCompiledModules.add(moduleName);
				continue;
			}

			compiledModuleCounts.put(moduleName,
					Integer.valueOf(targetClassFiles.size()));
			for (final Path classFile : targetClassFiles) {
				final byte[] bytes = Files.readAllBytes(classFile);
				final CorpusEntry entry = CorpusEntry.fromBytes(group,
						moduleName, bytes);
				entries.add(entry);
				entriesByGroup.computeIfAbsent(group, k -> new ArrayList<>())
						.add(entry);
			}
		}

		for (final String internalName : jdkClassNames) {
			final byte[] bytes = readJdkClassBytes(internalName);
			if (bytes == null) {
				missingJdkClasses.add(internalName);
				continue;
			}
			final String moduleLabel = resolveJdkModuleLabel(internalName);
			final CorpusEntry entry = CorpusEntry.fromBytes(LanguageGroup.JDK,
					moduleLabel, bytes);
			entries.add(entry);
			entriesByGroup
					.computeIfAbsent(LanguageGroup.JDK, k -> new ArrayList<>())
					.add(entry);
		}

		final EnumSet<LanguageGroup> missingGroups = EnumSet
				.noneOf(LanguageGroup.class);
		for (final LanguageGroup required : requiredGroups) {
			final List<CorpusEntry> groupEntries = entriesByGroup.get(required);
			if (groupEntries == null || groupEntries.isEmpty()) {
				missingGroups.add(required);
			}
		}

		if (!missingGroups.isEmpty() || !emptyCompiledModules.isEmpty()
				|| !missingExpectedModules.isEmpty()
				|| !missingJdkClasses.isEmpty()) {
			throw new CorpusOmissionException(
					buildOmissionMessage(normalizedRoot, missingGroups,
							emptyCompiledModules, missingExpectedModules,
							missingJdkClasses, uncompiledModules),
					missingGroups, emptyCompiledModules, missingExpectedModules,
					missingJdkClasses);
		}

		final Comparator<CorpusEntry> entryOrder = Comparator
				.comparing(CorpusEntry::languageGroup)
				.thenComparing(CorpusEntry::sourceModule)
				.thenComparing(CorpusEntry::className);
		entries.sort(entryOrder);
		for (final List<CorpusEntry> groupList : entriesByGroup.values()) {
			groupList.sort(entryOrder);
		}

		return new ValidationCorpus(normalizedRoot, entries, entriesByGroup,
				compiledModuleCounts, uncompiledModules);
	}

	private static List<Path> findValidationModuleDirectories(
			final Path repoRoot) throws IOException {
		try (Stream<Path> children = Files.list(repoRoot)) {
			return children.filter(Files::isDirectory).filter(p -> {
				final Path fileName = p.getFileName();
				return fileName != null && fileName.toString()
						.startsWith(LanguageGroup.VALIDATION_MODULE_PREFIX);
			}).sorted(Comparator.comparing(p -> p.getFileName().toString()))
					.toList();
		}
	}

	private static List<Path> findTargetClassFiles(final Path classesDir)
			throws IOException {
		try (Stream<Path> walk = Files.walk(classesDir)) {
			return walk.filter(Files::isRegularFile).filter(path -> {
				final String rel = classesDir.relativize(path).toString()
						.replace('\\', '/');
				return rel.endsWith(".class") && (rel.contains("/targets/")
						|| rel.startsWith("targets/"));
			}).sorted(Comparator.comparing(p -> classesDir.relativize(p)
					.toString().replace('\\', '/'))).toList();
		}
	}

	private static byte[] readJdkClassBytes(final String internalName)
			throws IOException {
		final String resource = internalName + ".class";
		try (InputStream in = ClassLoader.getSystemResourceAsStream(resource)) {
			if (in == null) {
				return null;
			}
			return in.readAllBytes();
		}
	}

	private static String resolveJdkModuleLabel(final String internalName) {
		try {
			final Class<?> loaded = Class.forName(
					internalName.replace('/', '.'), false,
					ClassLoader.getPlatformClassLoader());
			final Module module = loaded.getModule();
			if (module != null && module.isNamed()) {
				return "jdk:" + module.getName();
			}
		} catch (final ClassNotFoundException ignored) {
			// Fall back to generic jdk label
		}
		return "jdk:runtime";
	}

	private static int parseExpectedBytecodeVersion() {
		final String value = System
				.getProperty(EXPECTED_BYTECODE_VERSION_PROPERTY);
		if (value == null || value.isBlank()) {
			return -1;
		}
		try {
			return Integer.parseInt(value.trim());
		} catch (final NumberFormatException e) {
			throw new IllegalArgumentException("Invalid "
					+ EXPECTED_BYTECODE_VERSION_PROPERTY + " value: " + value,
					e);
		}
	}

	private static String buildOmissionMessage(final Path repoRoot,
			final Set<LanguageGroup> missingGroups,
			final List<String> emptyCompiledModules,
			final List<String> missingExpectedModules,
			final List<String> missingJdkClasses,
			final List<String> uncompiledModules) {
		final StringBuilder sb = new StringBuilder();
		sb.append(
				"Corpus discovery failed closed due to unexpected omission under ")
				.append(repoRoot).append(':');
		if (!missingGroups.isEmpty()) {
			sb.append("\n  Missing required language groups: ")
					.append(missingGroups);
		}
		if (!missingExpectedModules.isEmpty()) {
			sb.append(
					"\n  Uncompiled Java validation modules expected for configured bytecode version: ")
					.append(missingExpectedModules);
		}
		if (!emptyCompiledModules.isEmpty()) {
			sb.append(
					"\n  Compiled validation modules with zero target classes: ")
					.append(emptyCompiledModules);
		}
		if (!missingJdkClasses.isEmpty()) {
			sb.append("\n  Missing representative JDK classes: ")
					.append(missingJdkClasses);
		}
		if (!uncompiledModules.isEmpty()) {
			sb.append("\n  Uncompiled validation modules on disk: ")
					.append(uncompiledModules);
		}
		sb.append("\nCompile validation modules beforehand with:\n  ")
				.append(COMPILE_REMEDIATION);
		return sb.toString();
	}

}
