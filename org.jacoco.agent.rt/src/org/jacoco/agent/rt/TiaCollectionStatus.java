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
package org.jacoco.agent.rt;

/**
 * Status of the runtime collection phase, reported separately from listener
 * delivery.
 */
public enum TiaCollectionStatus {

	/**
	 * Snapshot capture succeeded at a caller-established quiescent boundary
	 * following a clean recording interval.
	 */
	COMPLETE,

	/**
	 * Snapshot capture succeeded at a caller-established quiescent boundary,
	 * but the preceding collection boundary was non-quiescent so residual
	 * uncertainty spans the JVM.
	 */
	COMPLETE_UNCLEAN_INTERVAL,

	/**
	 * Snapshot capture succeeded without a caller-established quiescent
	 * boundary, so concurrent probe writes may have raced with collection.
	 */
	NON_QUIESCENT,

	/**
	 * Snapshot capture failed before a detached snapshot could be created.
	 */
	FAILED

}
