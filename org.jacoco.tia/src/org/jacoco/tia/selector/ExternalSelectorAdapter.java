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

/**
 * Adapter boundary connecting JaCoCo TIA execution evidence to an external test
 * selector with a pinned version and recorded configuration (ADR-0005).
 *
 * <p>
 * Implementations do not implement test selection inside JaCoCo; they bridge to
 * an external selector and report unavailability explicitly so an unavailable
 * selector produces a visible skip rather than a passing result.
 * </p>
 */
public interface ExternalSelectorAdapter {

	/**
	 * Checks whether the configured external selector is available and matches
	 * its pinned version.
	 *
	 * @return availability result with recorded provenance
	 */
	SelectorAvailability checkAvailability();

	/**
	 * Queries the external selector for the test invocations selected for a
	 * single fixture mutant.
	 *
	 * @param request
	 *            selection request carrying corpus scope, baseline TIA
	 *            evidence, and mutant target metadata
	 * @return selection result with recorded provenance
	 */
	SelectionResult selectTests(SelectionRequest request);

}
