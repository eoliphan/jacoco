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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;

import org.jacoco.agent.rt.internal.Agent;
import org.jacoco.agent.rt.internal.AgentRuntimeIsolationRule;
import org.jacoco.core.JaCoCo;
import org.jacoco.core.runtime.AgentOptions;
import org.jacoco.core.runtime.AgentOptions.OutputMode;
import org.jacoco.core.tools.ExecFileLoader;
import org.junit.Rule;
import org.junit.Test;

/**
 * Unit tests for {@link RT}.
 */
public class RTTest {

	@Rule
	public final AgentRuntimeIsolationRule isolation = new AgentRuntimeIsolationRule();

	@Test
	public void getAgent_should_throw_when_agent_not_started() {
		try {
			RT.getAgent();
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertEquals("JaCoCo agent not started.", e.getMessage());
		}
	}

	@Test
	public void getAgent_should_return_started_singleton_and_dump_with_reset()
			throws Exception {
		final AgentOptions options = new AgentOptions();
		options.setOutput(OutputMode.none);
		options.setDumpOnExit(false);
		options.setJmx(false);
		options.setSessionId("rt-session");

		final Agent started = Agent.getInstance(options);
		final IAgent agent = RT.getAgent();
		assertSame(started, agent);
		assertEquals(JaCoCo.VERSION, agent.getVersion());
		assertEquals("rt-session", agent.getSessionId());

		final AgentOptions secondOptions = new AgentOptions();
		secondOptions.setOutput(OutputMode.none);
		secondOptions.setDumpOnExit(false);
		secondOptions.setSessionId("ignored-session");
		assertSame(started, Agent.getInstance(secondOptions));
		assertEquals("rt-session", agent.getSessionId());

		final boolean[] probes = started.getData()
				.getExecutionData(Long.valueOf(0x12345678L), "Foo", 1)
				.getProbes();
		probes[0] = true;

		final ExecFileLoader firstLoader = new ExecFileLoader();
		firstLoader
				.load(new ByteArrayInputStream(agent.getExecutionData(true)));
		assertTrue(firstLoader.getExecutionDataStore().get(0x12345678L)
				.getProbes()[0]);
		assertFalse(probes[0]);

		final ExecFileLoader secondLoader = new ExecFileLoader();
		secondLoader
				.load(new ByteArrayInputStream(agent.getExecutionData(false)));
		assertTrue(
				secondLoader.getExecutionDataStore().getContents().isEmpty());
	}

}
