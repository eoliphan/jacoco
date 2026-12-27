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

import org.jacoco.agent.rt.internal.Agent;

/**
 * Entry point to access the unshaded in-JVM TIA SPI of the running JaCoCo
 * agent.
 */
public final class TiaRT {

	private TiaRT() {
	}

	/**
	 * Returns whether the JaCoCo agent runtime has been started in this JVM.
	 *
	 * @return <code>true</code> if {@link #getAgent()} can return an active
	 *         {@link ITiaAgent}
	 */
	public static boolean isAvailable() {
		return Agent.isStarted();
	}

	/**
	 * Returns the TIA SPI handle for the JaCoCo agent running in this JVM.
	 *
	 * @return TIA agent SPI instance
	 * @throws IllegalStateException
	 *             if no Agent has been started yet
	 */
	public static ITiaAgent getAgent() throws IllegalStateException {
		return Agent.getInstance().getTiaAgent();
	}

}
