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

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compiler and source language groups exercised by the differential corpus
 * parity suite.
 */
public enum LanguageGroup {

	/**
	 * Java validation fixtures ({@code org.jacoco.core.test.validation.java*}).
	 */
	JAVA,

	/**
	 * Kotlin validation fixtures
	 * ({@code org.jacoco.core.test.validation.kotlin}).
	 */
	KOTLIN,

	/**
	 * Scala validation fixtures
	 * ({@code org.jacoco.core.test.validation.scala}).
	 */
	SCALA,

	/**
	 * Groovy validation fixtures
	 * ({@code org.jacoco.core.test.validation.groovy}).
	 */
	GROOVY,

	/** Representative standard library classes loaded from the running JDK. */
	JDK,

	/** Any additional validation module added upstream in the future. */
	OTHER;

	/**
	 * Prefix shared by all JaCoCo compiler validation module directories.
	 */
	public static final String VALIDATION_MODULE_PREFIX = "org.jacoco.core.test.validation.";

	/**
	 * Language groups required for every corpus parity run.
	 */
	public static final Set<LanguageGroup> REQUIRED_GROUPS = Collections
			.unmodifiableSet(EnumSet.of(JAVA, KOTLIN, SCALA, GROOVY, JDK));

	private static final Pattern JAVA_MODULE_SUFFIX = Pattern
			.compile("java(\\d+)");

	/**
	 * Classifies a validation module directory name into a
	 * {@link LanguageGroup}.
	 *
	 * @param moduleName
	 *            directory name such as
	 *            {@code org.jacoco.core.test.validation.kotlin}
	 * @return classified language group
	 */
	public static LanguageGroup fromValidationModuleName(
			final String moduleName) {
		if (!moduleName.startsWith(VALIDATION_MODULE_PREFIX)) {
			throw new IllegalArgumentException(
					"Not a validation module directory: " + moduleName);
		}
		final String suffix = moduleName
				.substring(VALIDATION_MODULE_PREFIX.length());
		if ("kotlin".equals(suffix)) {
			return KOTLIN;
		}
		if ("scala".equals(suffix)) {
			return SCALA;
		}
		if ("groovy".equals(suffix)) {
			return GROOVY;
		}
		if (JAVA_MODULE_SUFFIX.matcher(suffix).matches()) {
			return JAVA;
		}
		return OTHER;
	}

	/**
	 * Extracts the Java bytecode version suffix from a Java validation module
	 * name, or {@code -1} if the module is not a numbered Java validation
	 * module.
	 *
	 * @param moduleName
	 *            directory name such as
	 *            {@code org.jacoco.core.test.validation.java21}
	 * @return parsed Java version number, or {@code -1}
	 */
	public static int javaModuleVersion(final String moduleName) {
		if (!moduleName.startsWith(VALIDATION_MODULE_PREFIX)) {
			return -1;
		}
		final String suffix = moduleName
				.substring(VALIDATION_MODULE_PREFIX.length());
		final java.util.regex.Matcher matcher = JAVA_MODULE_SUFFIX
				.matcher(suffix);
		if (!matcher.matches()) {
			return -1;
		}
		return Integer.parseInt(matcher.group(1));
	}

}
