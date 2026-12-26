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
package org.jacoco.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.After;
import org.junit.Test;

/**
 * Verifies that in {@code -Ptia-fork} mode the shaded {@code jacocoagent.jar}
 * retains and relocates {@code ProbeScannerJava21} and activates it at runtime.
 */
public class AgentJarProbeScannerJava21Test {

	private File file;

	@After
	public void teardown() {
		if (file != null) {
			file.delete();
		}
	}

	@Test
	public void shaded_agent_jar_should_retain_relocate_and_activate_java21_probe_scanner()
			throws Exception {
		file = AgentJar.extractToTempLocation();

		String scannerEntry = null;
		String java21Entry = null;
		boolean hasUnrelocatedServiceEntry = false;

		try (final ZipInputStream zip = new ZipInputStream(
				new FileInputStream(file))) {
			ZipEntry entry;
			while ((entry = zip.getNextEntry()) != null) {
				final String name = entry.getName();
				if (name.endsWith("/core/data/ProbeScanner.class")) {
					scannerEntry = name;
				} else if (name
						.endsWith("/core/data/ProbeScannerJava21.class")) {
					java21Entry = name;
				} else if ("META-INF/services/org.jacoco.core.data.ProbeScanner"
						.equals(name)) {
					hasUnrelocatedServiceEntry = true;
				}
			}
		}

		assertNotNull(
				"Relocated ProbeScanner.class missing from jacocoagent.jar",
				scannerEntry);
		assertNotNull(
				"Relocated ProbeScannerJava21.class missing from jacocoagent.jar",
				java21Entry);
		assertFalse(
				"Unrelocated META-INF/services entry should be excluded from jacocoagent.jar",
				hasUnrelocatedServiceEntry);

		final String scannerClassName = toClassName(scannerEntry);
		final String java21ClassName = toClassName(java21Entry);
		assertEquals(scannerClassName + "Java21", java21ClassName);

		try (final URLClassLoader loader = new URLClassLoader(
				new URL[] { file.toURI().toURL() }, null)) {
			final Class<?> scannerClass = Class.forName(scannerClassName, true,
					loader);
			final Field instanceField = scannerClass
					.getDeclaredField("INSTANCE");
			instanceField.setAccessible(true);
			final Object instance = instanceField.get(null);
			assertNotNull(instance);
			assertEquals(java21ClassName, instance.getClass().getName());

			final Method hasHits = scannerClass.getDeclaredMethod("hasHits",
					boolean[].class);
			hasHits.setAccessible(true);
			final int[] lengths = new int[] { 0, 15, 16, 4096, 4097 };
			for (final int len : lengths) {
				final boolean[] probes = new boolean[len];
				assertFalse(((Boolean) hasHits.invoke(instance,
						new Object[] { probes })).booleanValue());
				if (len > 0) {
					probes[len - 1] = true;
					assertTrue(((Boolean) hasHits.invoke(instance,
							new Object[] { probes })).booleanValue());
				}
			}
		}
	}

	private static String toClassName(final String entryName) {
		return entryName.substring(0, entryName.length() - ".class".length())
				.replace('/', '.');
	}

}
