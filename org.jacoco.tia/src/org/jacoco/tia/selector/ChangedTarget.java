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
package org.jacoco.tia.selector;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Identifies a changed class, member, or source lines introduced by a fixture
 * mutant, supplied to an {@link ExternalSelectorAdapter} alongside baseline
 * reconciled TIA evidence.
 *
 * @param className
 *            VM internal class name of the changed fixture
 * @param memberName
 *            changed method, field, annotation, or symbol name (empty when
 *            line-addressed only)
 * @param memberDescriptor
 *            JVM descriptor for a method or field (empty when not applicable)
 * @param changedLines
 *            immutable ordered set of changed source line numbers (may be empty
 *            for symbol-level changes)
 */
public record ChangedTarget(String className, String memberName,
		String memberDescriptor, Set<Integer> changedLines) {

	/**
	 * Validates fields and copies the line set defensively.
	 */
	public ChangedTarget {
		Objects.requireNonNull(className, "className must not be null");
		Objects.requireNonNull(memberName, "memberName must not be null");
		Objects.requireNonNull(memberDescriptor,
				"memberDescriptor must not be null");
		Objects.requireNonNull(changedLines, "changedLines must not be null");
		if (className.isBlank()) {
			throw new IllegalArgumentException("className must not be blank");
		}
		final Set<Integer> copy = new LinkedHashSet<>();
		for (final Integer line : changedLines) {
			Objects.requireNonNull(line, "changedLines must not contain null");
			if (line.intValue() <= 0) {
				throw new IllegalArgumentException(
						"changedLines must contain positive line numbers: "
								+ line);
			}
			copy.add(line);
		}
		changedLines = Collections.unmodifiableSet(copy);
	}

	/**
	 * Creates a method-level changed target.
	 *
	 * @param className
	 *            VM internal class name
	 * @param methodName
	 *            JVM method name
	 * @param methodDescriptor
	 *            JVM method descriptor
	 * @return method-level changed target
	 */
	public static ChangedTarget ofMethod(final String className,
			final String methodName, final String methodDescriptor) {
		if (methodName == null || methodName.isBlank()) {
			throw new IllegalArgumentException("methodName must not be blank");
		}
		if (methodDescriptor == null || methodDescriptor.isBlank()) {
			throw new IllegalArgumentException(
					"methodDescriptor must not be blank");
		}
		return new ChangedTarget(className, methodName, methodDescriptor,
				Set.of());
	}

	/**
	 * Creates a symbol-level changed target such as a constant field or
	 * annotation.
	 *
	 * @param className
	 *            VM internal class name
	 * @param symbolName
	 *            changed symbol name
	 * @return symbol-level changed target
	 */
	public static ChangedTarget ofSymbol(final String className,
			final String symbolName) {
		if (symbolName == null || symbolName.isBlank()) {
			throw new IllegalArgumentException("symbolName must not be blank");
		}
		return new ChangedTarget(className, symbolName, "", Set.of());
	}

	/**
	 * Creates a source-line changed target (for example an original Kotlin
	 * inline source file and line numbers).
	 *
	 * @param className
	 *            VM internal class name owning the source lines
	 * @param lines
	 *            changed source line numbers (must be non-empty)
	 * @return line-addressed changed target
	 */
	public static ChangedTarget ofLines(final String className,
			final Set<Integer> lines) {
		Objects.requireNonNull(lines, "lines must not be null");
		if (lines.isEmpty()) {
			throw new IllegalArgumentException("lines must not be empty");
		}
		return new ChangedTarget(className, "", "", lines);
	}

}
