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

/**
 * Policy controlling whether tail-appended method-entry probes are present in a
 * class probe layout.
 */
public enum EntryProbePolicy {

	/**
	 * Standard probes only; no method-entry tail is present.
	 */
	NONE,

	/**
	 * Standard probes followed by tail-appended method-entry probes for
	 * eligible executable methods in non-module classes and interfaces,
	 * skipping proven-safe straight-line constant or empty returns.
	 */
	SELECTIVE;

	org.jacoco.core.internal.flow.EntryProbePolicy toCorePolicy() {
		return switch (this) {
		case NONE -> org.jacoco.core.internal.flow.EntryProbePolicy.NONE;
		case SELECTIVE ->
			org.jacoco.core.internal.flow.EntryProbePolicy.SELECTIVE;
		};
	}

}
