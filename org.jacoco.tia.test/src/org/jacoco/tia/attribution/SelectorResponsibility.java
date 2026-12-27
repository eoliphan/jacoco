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

/**
 * Dependency that runtime execution evidence cannot observe (for example a
 * compile-time inlined constant, source-retention annotation, or implicit
 * exception when entry probes are disabled). Recorded explicitly as an external
 * selector responsibility and never counted as an attribution pass (ADR-0005,
 * issue #52).
 *
 * @param targetClassName
 *            VM internal class name of the unobservable dependency
 * @param symbolName
 *            constant, annotation, or method symbol name
 * @param reason
 *            classification explaining why runtime probes cannot observe this
 *            dependency
 * @param rationale
 *            human-readable explanation
 */
public record SelectorResponsibility(String targetClassName, String symbolName,
		Reason reason, String rationale) {

	/**
	 * Machine-readable reason why runtime attribution cannot observe the
	 * dependency.
	 */
	public enum Reason {
		COMPILE_TIME_INLINED_CONSTANT, SOURCE_RETENTION_ANNOTATION, ENTRY_PROBES_DISABLED
	}

	public SelectorResponsibility {
		Objects.requireNonNull(targetClassName,
				"targetClassName must not be null");
		Objects.requireNonNull(symbolName, "symbolName must not be null");
		Objects.requireNonNull(reason, "reason must not be null");
		Objects.requireNonNull(rationale, "rationale must not be null");
		if (targetClassName.isBlank() || symbolName.isBlank()
				|| rationale.isBlank()) {
			throw new IllegalArgumentException(
					"SelectorResponsibility fields must not be blank");
		}
	}

	public String describe() {
		return reason + ":" + targetClassName + "#" + symbolName;
	}

}
