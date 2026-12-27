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

import java.util.Objects;

import org.jacoco.agent.rt.TiaClassLayoutProvenance;

/**
 * Diagnostic record for a hit-bearing class whose runtime hits could not be
 * safely mapped to methods and lines (for example due to missing or mismatched
 * layout provenance, missing original class bytes, or cache unavailability).
 *
 * @param classId
 *            CRC64 class identifier reported by the runtime
 * @param className
 *            VM class name reported by the runtime
 * @param reason
 *            machine-readable unavailability classification
 * @param detail
 *            human-readable diagnostic explanation
 * @param layoutProvenance
 *            per-class layout provenance delivered by the runtime, or
 *            {@code null} if none was supplied
 */
public record UnresolvedClassEvidence(long classId, String className,
		UnavailableReason reason, String detail,
		TiaClassLayoutProvenance layoutProvenance) {

	/**
	 * Validates non-null class name, reason, and detail.
	 */
	public UnresolvedClassEvidence {
		Objects.requireNonNull(className, "className must not be null");
		Objects.requireNonNull(reason, "reason must not be null");
		Objects.requireNonNull(detail, "detail must not be null");
	}

}
