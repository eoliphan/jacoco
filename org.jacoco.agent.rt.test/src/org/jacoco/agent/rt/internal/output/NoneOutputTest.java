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
package org.jacoco.agent.rt.internal.output;

import static org.junit.Assert.assertTrue;

import org.jacoco.core.runtime.AgentOptions;
import org.jacoco.core.runtime.RuntimeData;
import org.junit.Test;

/**
 * Unit tests for {@link NoneOutput}.
 */
public class NoneOutputTest {

	@Test
	public void writeExecutionData_with_reset_should_remain_noop() {
		final RuntimeData data = new RuntimeData();
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(0x12345678L), "Foo", 1)
				.getProbes();
		probes[0] = true;

		final NoneOutput output = new NoneOutput();
		output.startup(new AgentOptions(), data);
		output.writeExecutionData(true);
		assertTrue(probes[0]);

		output.writeExecutionData(false);
		assertTrue(probes[0]);

		output.shutdown();
		assertTrue(probes[0]);
	}

}
