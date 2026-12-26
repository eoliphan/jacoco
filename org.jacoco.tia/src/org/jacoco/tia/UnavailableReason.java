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
 * Reason why TIA evidence could not be reconstructed for a class lookup.
 */
public enum UnavailableReason {

	/**
	 * Original class bytes were empty, truncated, or malformed.
	 */
	INVALID_CLASS_BYTES,

	/**
	 * Supplied class bytes were already instrumented instead of original
	 * bytecode.
	 */
	INSTRUMENTED_CLASS_BYTES,

	/**
	 * Evidence did not carry a versioned probe layout fingerprint.
	 */
	MISSING_LAYOUT_FINGERPRINT,

	/**
	 * Evidence class ID did not match the class ID of the original class bytes.
	 */
	CLASS_ID_MISMATCH,

	/**
	 * Evidence class name did not match the VM name of the original class
	 * bytes.
	 */
	CLASS_NAME_MISMATCH,

	/**
	 * Evidence probe count did not match the probe layout of the original class
	 * bytes.
	 */
	PROBE_COUNT_MISMATCH,

	/**
	 * Evidence probe layout fingerprint did not match the computed fingerprint
	 * of the original class bytes.
	 */
	LAYOUT_FINGERPRINT_MISMATCH,

	/**
	 * Evidence contained a probe ID outside the valid probe range.
	 */
	INVALID_PROBE_ID,

	/**
	 * Requested filter policy is not supported by this cache implementation.
	 */
	UNSUPPORTED_FILTER_POLICY,

	/**
	 * Static probe mapping is not supported for this class (for example due to
	 * a chaining filter composition) and safe fallback to stock analysis could
	 * not be performed.
	 */
	STOCK_FALLBACK_UNAVAILABLE

}
