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
package org.jacoco.tia.attribution;

import java.util.Objects;
import java.util.Set;

import org.jacoco.tia.MethodId;

/**
 * Independently declared runtime dependency expected for a single test
 * invocation.
 *
 * @param kind
 *            attribution bucket and evidence kind expected for this dependency
 * @param targetClassName
 *            VM internal class name of the expected dependency (or declaring VM
 *            class name for Kotlin inline fragments)
 * @param methodId
 *            expected method identity, or {@code null} for
 *            {@link Kind#KOTLIN_INLINE_FRAGMENT}
 * @param expectedFragmentLines
 *            expected original source lines for
 *            {@link Kind#KOTLIN_INLINE_FRAGMENT}, empty for method kinds
 */
public record ExpectedDependency(Kind kind, String targetClassName,
		MethodId methodId, Set<Integer> expectedFragmentLines) {

	/**
	 * Classification of how a runtime dependency must appear in reconciled TIA
	 * evidence.
	 */
	public enum Kind {
		DIRECT_METHOD, SHARED_METHOD, UNRESOLVED_METHOD, ENTERED_METHOD, KOTLIN_INLINE_FRAGMENT
	}

	public ExpectedDependency {
		Objects.requireNonNull(kind, "kind must not be null");
		Objects.requireNonNull(targetClassName,
				"targetClassName must not be null");
		if (targetClassName.isBlank()) {
			throw new IllegalArgumentException(
					"targetClassName must not be blank");
		}
		Objects.requireNonNull(expectedFragmentLines,
				"expectedFragmentLines must not be null");
		expectedFragmentLines = Set.copyOf(expectedFragmentLines);
		if (kind == Kind.KOTLIN_INLINE_FRAGMENT) {
			if (methodId != null) {
				throw new IllegalArgumentException(
						"methodId must be null for KOTLIN_INLINE_FRAGMENT");
			}
			if (expectedFragmentLines.isEmpty()) {
				throw new IllegalArgumentException(
						"expectedFragmentLines must not be empty for KOTLIN_INLINE_FRAGMENT");
			}
		} else {
			Objects.requireNonNull(methodId,
					"methodId must not be null for " + kind);
			if (!expectedFragmentLines.isEmpty()) {
				throw new IllegalArgumentException(
						"expectedFragmentLines must be empty for " + kind);
			}
		}
	}

	public static ExpectedDependency directMethod(final String vmClassName,
			final MethodId methodId) {
		return new ExpectedDependency(Kind.DIRECT_METHOD, vmClassName, methodId,
				Set.of());
	}

	public static ExpectedDependency sharedMethod(final String vmClassName,
			final MethodId methodId) {
		return new ExpectedDependency(Kind.SHARED_METHOD, vmClassName, methodId,
				Set.of());
	}

	public static ExpectedDependency unresolvedMethod(final String vmClassName,
			final MethodId methodId) {
		return new ExpectedDependency(Kind.UNRESOLVED_METHOD, vmClassName,
				methodId, Set.of());
	}

	public static ExpectedDependency enteredMethod(final String vmClassName,
			final MethodId methodId) {
		return new ExpectedDependency(Kind.ENTERED_METHOD, vmClassName,
				methodId, Set.of());
	}

	public static ExpectedDependency kotlinInlineFragment(
			final String declaringVmClassName,
			final Set<Integer> originalLines) {
		return new ExpectedDependency(Kind.KOTLIN_INLINE_FRAGMENT,
				declaringVmClassName, null, originalLines);
	}

	public String describe() {
		if (kind == Kind.KOTLIN_INLINE_FRAGMENT) {
			return kind + ":" + targetClassName + " lines="
					+ expectedFragmentLines;
		}
		return kind + ":" + targetClassName + "#" + methodId.name()
				+ methodId.descriptor();
	}

}
