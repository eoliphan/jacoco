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
import java.util.List;
import java.util.Set;

/**
 * Thrown when dynamic corpus discovery encounters an unexpected omission, such
 * as a missing required language group, an empty compiled validation module, a
 * missing JDK class, or an uncompiled validation module expected for the
 * configured bytecode level.
 */
public final class CorpusOmissionException extends IllegalStateException {

	private static final long serialVersionUID = 1L;

	private final Set<LanguageGroup> missingLanguageGroups;
	private final List<String> emptyCompiledModules;
	private final List<String> missingExpectedModules;
	private final List<String> missingJdkClasses;

	CorpusOmissionException(final String message,
			final Set<LanguageGroup> missingLanguageGroups,
			final List<String> emptyCompiledModules,
			final List<String> missingExpectedModules,
			final List<String> missingJdkClasses) {
		super(message);
		this.missingLanguageGroups = missingLanguageGroups.isEmpty() ? Set.of()
				: Collections
						.unmodifiableSet(EnumSet.copyOf(missingLanguageGroups));
		this.emptyCompiledModules = List.copyOf(emptyCompiledModules);
		this.missingExpectedModules = List.copyOf(missingExpectedModules);
		this.missingJdkClasses = List.copyOf(missingJdkClasses);
	}

	/**
	 * Returns the required language groups that produced zero fixtures.
	 *
	 * @return immutable set of missing language groups
	 */
	public Set<LanguageGroup> missingLanguageGroups() {
		return missingLanguageGroups;
	}

	/**
	 * Returns compiled validation modules whose {@code target/classes}
	 * directory contained zero target class files.
	 *
	 * @return immutable list of module names
	 */
	public List<String> emptyCompiledModules() {
		return emptyCompiledModules;
	}

	/**
	 * Returns validation modules expected for the configured bytecode version
	 * that were not compiled.
	 *
	 * @return immutable list of module names
	 */
	public List<String> missingExpectedModules() {
		return missingExpectedModules;
	}

	/**
	 * Returns requested JDK class internal names that could not be loaded from
	 * the running JVM.
	 *
	 * @return immutable list of internal class names
	 */
	public List<String> missingJdkClasses() {
		return missingJdkClasses;
	}

}
