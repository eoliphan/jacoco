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
 * Outcome of delivering a captured {@link TiaEvidenceSnapshot} to a listener or
 * downstream consumer, reported separately from collection.
 */
public enum TiaDeliveryOutcome {

	/**
	 * Delivery was not attempted because collection failed before capturing a
	 * snapshot.
	 */
	NOT_ATTEMPTED,

	/**
	 * The snapshot was delivered and acknowledged by the consumer.
	 */
	DELIVERED,

	/**
	 * Delivery failed with known loss of the snapshot.
	 */
	FAILED_KNOWN_LOSS,

	/**
	 * Delivery failed with an uncertain outcome where partial or complete
	 * receipt cannot be established.
	 */
	FAILED_UNCERTAIN

}
