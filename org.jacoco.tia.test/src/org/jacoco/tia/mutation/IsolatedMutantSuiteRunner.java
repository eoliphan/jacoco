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

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.selector.MutantExecutionResult;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.util.CheckClassAdapter;

/**
 * Executes the full Java and Kotlin fixture suite independently of test
 * selection for each mutant on the declared revision inside a fresh isolated
 * child-first {@link ClassLoader}.
 */
public final class IsolatedMutantSuiteRunner {

	private static final String FIXTURE_PREFIX = "org.jacoco.tia.attribution.fixtures.";
	private static final String SUITE_PREFIX = FixtureCorpusTestSuite.class
			.getName();

	private IsolatedMutantSuiteRunner() {
	}

	/**
	 * Executes every mutant in {@code mutants} independently against the full
	 * fixture test suite on {@code revision}.
	 */
	public static List<MutantExecutionResult> runAllMutants(
			final String revision, final ClassBytesProvider classBytes,
			final List<FixtureCorpusMutants.DefinedMutant> mutants)
			throws IOException {
		final List<MutantExecutionResult> results = new ArrayList<>(
				mutants.size());
		for (final FixtureCorpusMutants.DefinedMutant mutant : mutants) {
			results.add(runSingleMutant(revision, classBytes, mutant));
		}
		return List.copyOf(results);
	}

	/**
	 * Runs the full fixture suite for one mutant in an isolated classloader,
	 * verifying bytecode validity first.
	 */
	public static MutantExecutionResult runSingleMutant(final String revision,
			final ClassBytesProvider classBytes,
			final FixtureCorpusMutants.DefinedMutant mutant)
			throws IOException {
		final Map<String, byte[]> mutatedClasses = new LinkedHashMap<>();
		for (final Map.Entry<String, UnaryOperator<byte[]>> entry : mutant
				.classTransforms().entrySet()) {
			final String vmClassName = entry.getKey();
			final byte[] original = classBytes.loadClassBytes(vmClassName);
			final byte[] mutated = entry.getValue().apply(original);
			final String verificationError = verifyBytecode(vmClassName,
					mutated);
			if (verificationError != null) {
				return MutantExecutionResult.invalid(mutant.descriptor(),
						revision, verificationError);
			}
			mutatedClasses.put(vmClassName.replace('/', '.'), mutated);
		}

		final ClassLoader parent = IsolatedMutantSuiteRunner.class
				.getClassLoader();
		final IsolatedFixtureClassLoader mutantLoader = new IsolatedFixtureClassLoader(
				parent, mutatedClasses);

		// Eagerly load and verify mutated classes inside the JVM (under
		// -Xverify:all) before running tests.
		for (final String binaryName : mutatedClasses.keySet()) {
			try {
				Class.forName(binaryName, false, mutantLoader);
			} catch (final LinkageError | ClassNotFoundException e) {
				return MutantExecutionResult.invalid(mutant.descriptor(),
						revision,
						e.getClass().getSimpleName() + ": " + e.getMessage());
			}
		}

		final Set<String> executed = new LinkedHashSet<>();
		final Set<String> killed = new LinkedHashSet<>();
		try {
			final Class<?> javaSharedSuite = mutantLoader.loadClass(
					FixtureCorpusTestSuite.JavaSharedInitSuite.class.getName());
			final Class<?> kotlinSharedSuite = mutantLoader.loadClass(
					FixtureCorpusTestSuite.KotlinSharedInitSuite.class
							.getName());
			final Class<?> coreSuite = mutantLoader.loadClass(
					FixtureCorpusTestSuite.CoreCorpusSuite.class.getName());

			final Launcher launcher = LauncherFactory.create();
			launcher.registerTestExecutionListeners(
					new TestExecutionListener() {
						@Override
						public void executionFinished(
								final TestIdentifier testIdentifier,
								final TestExecutionResult result) {
							if (!testIdentifier.isTest()) {
								return;
							}
							final String invId = testIdentifier.getUniqueId();
							executed.add(invId);
							if (result
									.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
								killed.add(invId);
							}
						}
					});
			final LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder
					.request().filters(includeEngines("junit-jupiter"))
					.selectors(selectClass(javaSharedSuite),
							selectClass(kotlinSharedSuite),
							selectClass(coreSuite))
					.build();
			launcher.execute(request);
		} catch (final LinkageError | ClassNotFoundException e) {
			return MutantExecutionResult.invalid(mutant.descriptor(), revision,
					e.getClass().getSimpleName() + ": " + e.getMessage());
		}

		if (mutant.declaredEquivalent()) {
			if (!killed.isEmpty()) {
				throw new IllegalStateException("Mutant "
						+ mutant.descriptor().mutantId()
						+ " claimed equivalence but was killed by: " + killed);
			}
			if (mutant.equivalenceVerifier() != null) {
				final IsolatedFixtureClassLoader baselineLoader = new IsolatedFixtureClassLoader(
						parent, Map.of());
				mutant.equivalenceVerifier().accept(baselineLoader,
						mutantLoader);
			}
			return MutantExecutionResult.demonstratedEquivalent(
					mutant.descriptor(), revision, executed,
					mutant.equivalenceProof());
		}

		if (!killed.isEmpty()) {
			return MutantExecutionResult.killed(mutant.descriptor(), revision,
					executed, killed);
		}
		return MutantExecutionResult.survived(mutant.descriptor(), revision,
				executed);
	}

	private static String verifyBytecode(final String vmClassName,
			final byte[] bytecode) {
		final StringWriter errors = new StringWriter();
		try {
			final ClassReader reader = new ClassReader(bytecode);
			CheckClassAdapter.verify(reader,
					IsolatedMutantSuiteRunner.class.getClassLoader(), false,
					new PrintWriter(errors));
		} catch (final Throwable t) {
			return "ASM verification exception for " + vmClassName + ": "
					+ t.getClass().getSimpleName() + ": " + t.getMessage();
		}
		final String output = errors.toString().trim();
		if (!output.isEmpty()) {
			final String firstLine = output.split("\\R", 2)[0];
			return "ASM CheckClassAdapter rejected " + vmClassName + ": "
					+ firstLine;
		}
		return null;
	}

	/**
	 * Child-first classloader isolating fixture classes and test suites so each
	 * mutant runs with fresh static initialization and mutated bytecode.
	 */
	private static final class IsolatedFixtureClassLoader extends ClassLoader {

		private final Map<String, byte[]> overrides;

		IsolatedFixtureClassLoader(final ClassLoader parent,
				final Map<String, byte[]> overrides) {
			super(parent);
			this.overrides = overrides;
		}

		@Override
		protected Class<?> loadClass(final String name, final boolean resolve)
				throws ClassNotFoundException {
			synchronized (getClassLoadingLock(name)) {
				Class<?> loaded = findLoadedClass(name);
				if (loaded == null) {
					if (overrides.containsKey(name)
							|| name.startsWith(FIXTURE_PREFIX)
							|| name.startsWith(SUITE_PREFIX)) {
						loaded = findClass(name);
					} else {
						loaded = super.loadClass(name, false);
					}
				}
				if (resolve) {
					resolveClass(loaded);
				}
				return loaded;
			}
		}

		@Override
		protected Class<?> findClass(final String name)
				throws ClassNotFoundException {
			final byte[] overridden = overrides.get(name);
			if (overridden != null) {
				return defineClass(name, overridden, 0, overridden.length);
			}
			final String resource = name.replace('.', '/') + ".class";
			try (InputStream in = getParent().getResourceAsStream(resource)) {
				if (in == null) {
					throw new ClassNotFoundException(name);
				}
				final byte[] bytes = in.readAllBytes();
				return defineClass(name, bytes, 0, bytes.length);
			} catch (final IOException e) {
				throw new ClassNotFoundException(name, e);
			}
		}

	}

}
