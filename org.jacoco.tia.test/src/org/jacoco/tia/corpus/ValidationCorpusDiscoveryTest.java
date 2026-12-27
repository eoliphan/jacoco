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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Verifies dynamic corpus discovery, manifest publication, and fail-closed
 * behavior when any required language group or expected validation module is
 * omitted.
 */
class ValidationCorpusDiscoveryTest {

	@Test
	void discovers_all_required_language_groups_dynamically_and_publishes_manifest(
			@TempDir final Path reportDir) throws IOException {
		final ValidationCorpus corpus = ValidationCorpusDiscovery
				.discoverDefault();

		assertFalse(corpus.entries().isEmpty());
		for (final LanguageGroup group : LanguageGroup.REQUIRED_GROUPS) {
			assertFalse(corpus.entriesFor(group).isEmpty(),
					"Expected dynamically discovered entries for language group "
							+ group);
		}
		assertFalse(corpus.compiledModuleCounts().isEmpty());

		final Path textManifest = corpus.publishManifest(reportDir);
		final Path jsonManifest = reportDir
				.resolve(ValidationCorpus.JSON_MANIFEST_FILE);
		assertTrue(Files.isRegularFile(textManifest));
		assertTrue(Files.isRegularFile(jsonManifest));

		final String textContent = Files.readString(textManifest,
				StandardCharsets.UTF_8);
		final String jsonContent = Files.readString(jsonManifest,
				StandardCharsets.UTF_8);

		for (final LanguageGroup group : LanguageGroup.REQUIRED_GROUPS) {
			assertTrue(textContent.contains(group.name()),
					"Text manifest must report group " + group);
			assertTrue(jsonContent.contains("\"" + group.name() + "\""),
					"JSON manifest must report group " + group);
		}
		for (final CorpusEntry entry : corpus.entries()) {
			assertTrue(textContent.contains(entry.className()),
					"Text manifest must list exercised class "
							+ entry.className());
			assertTrue(jsonContent.contains("\"" + entry.className() + "\""),
					"JSON manifest must list exercised class "
							+ entry.className());
		}
	}

	@ParameterizedTest
	@EnumSource(value = LanguageGroup.class, names = { "JAVA", "KOTLIN",
			"SCALA", "GROOVY" })
	void removing_any_validation_language_group_fails_discovery(
			final LanguageGroup removedGroup, @TempDir final Path tempWorkspace)
			throws IOException {
		final Path realRepoRoot = ValidationCorpusDiscovery.resolveRepoRoot();
		mirrorValidationModulesExcludingGroup(realRepoRoot, tempWorkspace,
				removedGroup);

		final CorpusOmissionException error = assertThrows(
				CorpusOmissionException.class,
				() -> ValidationCorpusDiscovery.discover(tempWorkspace),
				"Expected discovery to fail when language group " + removedGroup
						+ " is removed");

		assertTrue(error.missingLanguageGroups().contains(removedGroup),
				"Missing groups should include " + removedGroup + " but was "
						+ error.missingLanguageGroups());
		assertTrue(error.getMessage().contains(removedGroup.name()),
				"Error message should name removed language group "
						+ removedGroup + ": " + error.getMessage());
	}

	@Test
	void removing_jdk_language_group_fails_discovery() {
		final Path realRepoRoot = ValidationCorpusDiscovery.resolveRepoRoot();

		final CorpusOmissionException error = assertThrows(
				CorpusOmissionException.class,
				() -> ValidationCorpusDiscovery.discover(realRepoRoot,
						LanguageGroup.REQUIRED_GROUPS, List.of(), -1));

		assertTrue(error.missingLanguageGroups().contains(LanguageGroup.JDK));
		assertTrue(error.getMessage().contains("JDK"));
	}

	@Test
	void empty_compiled_validation_module_fails_discovery(
			@TempDir final Path tempWorkspace) throws IOException {
		final Path realRepoRoot = ValidationCorpusDiscovery.resolveRepoRoot();
		mirrorAllValidationModules(realRepoRoot, tempWorkspace);

		final String emptyModule = LanguageGroup.VALIDATION_MODULE_PREFIX
				+ "empty";
		Files.createDirectories(tempWorkspace.resolve(emptyModule)
				.resolve("target").resolve("classes"));

		final CorpusOmissionException error = assertThrows(
				CorpusOmissionException.class,
				() -> ValidationCorpusDiscovery.discover(tempWorkspace));

		assertEquals(List.of(emptyModule), error.emptyCompiledModules());
		assertTrue(error.getMessage().contains(emptyModule));
	}

	@Test
	void uncompiled_java_module_within_expected_bytecode_version_fails_discovery(
			@TempDir final Path tempWorkspace) throws IOException {
		final Path realRepoRoot = ValidationCorpusDiscovery.resolveRepoRoot();
		mirrorAllValidationModules(realRepoRoot, tempWorkspace);

		final String uncompiledJavaModule = LanguageGroup.VALIDATION_MODULE_PREFIX
				+ "java8";
		final Path java8Path = tempWorkspace.resolve(uncompiledJavaModule);
		deleteRecursively(java8Path);
		// Leave the module directory on disk without target/classes to simulate
		// a skipped or missing compilation for an expected Java version.
		Files.createDirectories(java8Path);

		final CorpusOmissionException error = assertThrows(
				CorpusOmissionException.class,
				() -> ValidationCorpusDiscovery.discover(tempWorkspace,
						LanguageGroup.REQUIRED_GROUPS,
						ValidationCorpusDiscovery.DEFAULT_JDK_CLASSES, 8));

		assertEquals(List.of(uncompiledJavaModule),
				error.missingExpectedModules(),
				"Expected missingExpectedModules to contain only "
						+ uncompiledJavaModule + " but was "
						+ error.missingExpectedModules());
		assertTrue(error.getMessage().contains(uncompiledJavaModule));
	}

	private static void mirrorAllValidationModules(final Path sourceRepoRoot,
			final Path targetWorkspace) throws IOException {
		mirrorValidationModulesExcludingGroup(sourceRepoRoot, targetWorkspace,
				null);
	}

	private static void mirrorValidationModulesExcludingGroup(
			final Path sourceRepoRoot, final Path targetWorkspace,
			final LanguageGroup excludedGroup) throws IOException {
		try (Stream<Path> children = Files.list(sourceRepoRoot)) {
			final List<Path> moduleDirs = children.filter(Files::isDirectory)
					.filter(p -> p.getFileName().toString()
							.startsWith(LanguageGroup.VALIDATION_MODULE_PREFIX))
					.toList();
			for (final Path moduleDir : moduleDirs) {
				final String moduleName = moduleDir.getFileName().toString();
				final LanguageGroup group = LanguageGroup
						.fromValidationModuleName(moduleName);
				if (group == excludedGroup) {
					continue;
				}
				final Path dest = targetWorkspace.resolve(moduleName);
				copyCompiledTargets(moduleDir, dest);
			}
		}
	}

	private static void copyCompiledTargets(final Path sourceModule,
			final Path targetModule) throws IOException {
		Files.createDirectories(targetModule);
		final Path sourceClasses = sourceModule.resolve("target")
				.resolve("classes");
		if (!Files.isDirectory(sourceClasses)) {
			return;
		}
		final Path targetClasses = targetModule.resolve("target")
				.resolve("classes");
		try (Stream<Path> walk = Files.walk(sourceClasses)) {
			for (final Path src : walk.toList()) {
				final Path dst = targetClasses
						.resolve(sourceClasses.relativize(src));
				if (Files.isDirectory(src)) {
					Files.createDirectories(dst);
				} else {
					Files.createDirectories(dst.getParent());
					Files.copy(src, dst);
				}
			}
		}
	}

	private static void deleteRecursively(final Path path) throws IOException {
		if (!Files.exists(path) && !Files.isSymbolicLink(path)) {
			return;
		}
		if (Files.isSymbolicLink(path) || !Files.isDirectory(path)) {
			Files.deleteIfExists(path);
			return;
		}
		try (Stream<Path> walk = Files.walk(path)) {
			final List<Path> paths = walk.sorted((a, b) -> b.compareTo(a))
					.toList();
			for (final Path p : paths) {
				Files.deleteIfExists(p);
			}
		}
	}

}
