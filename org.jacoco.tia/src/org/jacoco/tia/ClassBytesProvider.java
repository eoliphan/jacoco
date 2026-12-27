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

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.jacoco.core.internal.InputStreams;

/**
 * Loads original uninstrumented class file bytes for a VM class name so
 * {@link ProbeMappingCache} can validate layout provenance and resolve probe
 * hits.
 */
@FunctionalInterface
public interface ClassBytesProvider {

	/**
	 * Loads the original uninstrumented class file bytes for the given VM class
	 * name (for example {@code com/example/Foo}).
	 *
	 * @param vmClassName
	 *            VM internal class name
	 * @return original class bytes, or {@code null} if the class cannot be
	 *         located
	 * @throws IOException
	 *             if reading the class bytes fails
	 */
	byte[] loadClassBytes(String vmClassName) throws IOException;

	/**
	 * Returns a provider backed by the given {@link ClassLoader}. Resources
	 * loaded from the classpath remain uninstrumented even when the JaCoCo
	 * agent transforms classes on the fly.
	 *
	 * @param classLoader
	 *            class loader to load {@code .class} resources from, or
	 *            {@code null} to fall back to the system class loader
	 * @return class-loader-backed provider
	 */
	static ClassBytesProvider fromClassLoader(final ClassLoader classLoader) {
		final ClassLoader effective = classLoader != null ? classLoader
				: ClassLoader.getSystemClassLoader();
		return vmClassName -> {
			validateVmClassName(vmClassName);
			final String resource = vmClassName + ".class";
			try (InputStream in = effective.getResourceAsStream(resource)) {
				if (in == null) {
					return null;
				}
				return InputStreams.readFully(in);
			}
		};
	}

	/**
	 * Returns a provider that resolves class bytes from the current thread
	 * context class loader, falling back to this interface's class loader.
	 *
	 * @return context-class-loader-backed provider
	 */
	static ClassBytesProvider fromContextClassLoader() {
		return vmClassName -> {
			validateVmClassName(vmClassName);
			final ClassLoader context = Thread.currentThread()
					.getContextClassLoader();
			if (context != null) {
				final byte[] bytes = fromClassLoader(context)
						.loadClassBytes(vmClassName);
				if (bytes != null) {
					return bytes;
				}
			}
			return fromClassLoader(ClassBytesProvider.class.getClassLoader())
					.loadClassBytes(vmClassName);
		};
	}

	/**
	 * Returns a provider that reads {@code .class} files from a directory root.
	 *
	 * @param rootDirectory
	 *            root directory containing compiled class files
	 * @return directory-backed provider
	 */
	static ClassBytesProvider fromDirectory(final Path rootDirectory) {
		Objects.requireNonNull(rootDirectory, "rootDirectory must not be null");
		final Path normalizedRoot = rootDirectory.toAbsolutePath().normalize();
		return vmClassName -> {
			validateVmClassName(vmClassName);
			final Path candidate = normalizedRoot
					.resolve(vmClassName + ".class").normalize();
			if (!candidate.startsWith(normalizedRoot)
					|| !Files.isRegularFile(candidate)) {
				return null;
			}
			return Files.readAllBytes(candidate);
		};
	}

	/**
	 * Returns a provider backed by an in-memory map of VM class names to
	 * original class bytes.
	 *
	 * @param classBytesByVmName
	 *            map from VM class name to original class bytes
	 * @return map-backed provider
	 */
	static ClassBytesProvider fromMap(
			final Map<String, byte[]> classBytesByVmName) {
		Objects.requireNonNull(classBytesByVmName,
				"classBytesByVmName must not be null");
		final Map<String, byte[]> copy = new LinkedHashMap<>();
		for (final Map.Entry<String, byte[]> entry : classBytesByVmName
				.entrySet()) {
			validateVmClassName(entry.getKey());
			Objects.requireNonNull(entry.getValue(),
					"classBytes value must not be null for " + entry.getKey());
			copy.put(entry.getKey(), entry.getValue().clone());
		}
		return vmClassName -> {
			validateVmClassName(vmClassName);
			final byte[] bytes = copy.get(vmClassName);
			return bytes == null ? null : bytes.clone();
		};
	}

	/**
	 * Returns a composite provider that queries the given providers in order
	 * until one returns non-null class bytes.
	 *
	 * @param providers
	 *            ordered providers to query
	 * @return composite provider
	 */
	static ClassBytesProvider composite(final ClassBytesProvider... providers) {
		Objects.requireNonNull(providers, "providers must not be null");
		final List<ClassBytesProvider> list = List.of(providers);
		return vmClassName -> {
			validateVmClassName(vmClassName);
			for (final ClassBytesProvider provider : list) {
				final byte[] bytes = provider.loadClassBytes(vmClassName);
				if (bytes != null) {
					return bytes;
				}
			}
			return null;
		};
	}

	private static void validateVmClassName(final String vmClassName) {
		Objects.requireNonNull(vmClassName, "vmClassName must not be null");
		if (vmClassName.isBlank()) {
			throw new IllegalArgumentException("vmClassName must not be blank");
		}
	}

}
