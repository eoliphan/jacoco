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
package org.jacoco.agent.rt.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;

import org.jacoco.agent.rt.IAgent;
import org.jacoco.agent.rt.RT;
import org.jacoco.core.tools.ExecFileLoader;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Unit tests for {@link Offline}.
 */
public class OfflineTest {

	@Rule
	public final AgentRuntimeIsolationRule isolation = new AgentRuntimeIsolationRule();

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	@Test
	public void getProbes_should_initialize_agent_and_return_stable_probe_array()
			throws Exception {
		System.setProperty("jacoco-agent.output", "none");
		System.setProperty("jacoco-agent.dumponexit", "false");
		System.setProperty("jacoco-agent.jmx", "false");
		System.setProperty("jacoco-agent.sessionid", "offline-session");

		final boolean[] probes1 = Offline.getProbes(0x12345678L,
				"org/example/OfflineTarget", 3);
		assertEquals(3, probes1.length);
		assertFalse(probes1[0]);
		assertFalse(probes1[1]);
		assertFalse(probes1[2]);

		probes1[1] = true;
		final boolean[] probes2 = Offline.getProbes(0x12345678L,
				"org/example/OfflineTarget", 3);
		assertSame(probes1, probes2);

		final IAgent agent = RT.getAgent();
		assertEquals("offline-session", agent.getSessionId());

		final ExecFileLoader firstLoader = new ExecFileLoader();
		firstLoader
				.load(new ByteArrayInputStream(agent.getExecutionData(true)));
		assertEquals("org/example/OfflineTarget",
				firstLoader.getExecutionDataStore().get(0x12345678L).getName());
		assertTrue(firstLoader.getExecutionDataStore().get(0x12345678L)
				.getProbes()[1]);
		assertEquals("offline-session",
				firstLoader.getSessionInfoStore().getInfos().get(0).getId());
		assertFalse(probes1[1]);

		final ExecFileLoader secondLoader = new ExecFileLoader();
		secondLoader
				.load(new ByteArrayInputStream(agent.getExecutionData(false)));
		assertTrue(
				secondLoader.getExecutionDataStore().getContents().isEmpty());
	}

	@Test
	public void getProbes_should_wrap_agent_initialization_failure()
			throws Exception {
		final File invalidDest = folder.newFolder("not-a-file");
		System.setProperty("jacoco-agent.output", "file");
		System.setProperty("jacoco-agent.destfile",
				invalidDest.getAbsolutePath());
		System.setProperty("jacoco-agent.dumponexit", "false");
		System.setProperty("jacoco-agent.jmx", "false");
		System.setProperty("jacoco-agent.sessionid", "offline-fail");

		final PrintStream originalErr = System.err;
		final ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
		System.setErr(new PrintStream(capturedErr, true, "UTF-8"));
		Throwable cause = null;
		try {
			Offline.getProbes(1L, "org/example/OfflineFail", 1);
			fail("RuntimeException expected");
		} catch (final RuntimeException e) {
			assertEquals("Failed to initialize JaCoCo.", e.getMessage());
			cause = e.getCause();
			assertTrue(cause instanceof IOException);
		} finally {
			System.setErr(originalErr);
		}

		assertTrue(capturedErr.toString("UTF-8")
				.contains(cause.getClass().getName()));
		try {
			RT.getAgent();
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertEquals("JaCoCo agent not started.", e.getMessage());
		}
	}

}
