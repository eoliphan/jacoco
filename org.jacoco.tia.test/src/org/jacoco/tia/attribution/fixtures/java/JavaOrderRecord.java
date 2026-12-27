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
package org.jacoco.tia.attribution.fixtures.java;

/**
 * Java record fixture exercising compiler-generated record methods (filtered by
 * {@code STANDARD}, retained by {@code TIA_SAFE}) alongside custom methods.
 */
public record JavaOrderRecord(String sku, int quantity) {

	public int totalCents(final int unitCents) {
		if (quantity <= 0) {
			return 0;
		}
		return quantity * unitCents;
	}

	public String untouchedSummary() {
		return sku + " x" + quantity;
	}

}
