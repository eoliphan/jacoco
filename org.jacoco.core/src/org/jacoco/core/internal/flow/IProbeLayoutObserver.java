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
package org.jacoco.core.internal.flow;

/**
 * Callback notified when class instrumentation produces a probe layout and its
 * versioned layout fingerprint.
 */
public interface IProbeLayoutObserver {

	/**
	 * Receives the computed probe layout metadata for an instrumented class.
	 *
	 * @param layout
	 *            computed probe layout metadata
	 */
	void onProbeLayout(ProbeLayoutInfo layout);

}
