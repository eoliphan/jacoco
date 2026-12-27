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

import org.jacoco.core.runtime.AgentOptions;
import org.jacoco.core.runtime.AgentOptions.OutputMode;

/**
 * Benchmark-only factory creating isolated {@link Agent} instances backed by
 * fresh {@link org.jacoco.core.runtime.RuntimeData} and {@link TiaAgent}
 * handles without mutating the global {@link Agent} singleton or registering
 * JVM shutdown hooks.
 */
public final class BenchmarkAgentFactory {

	private BenchmarkAgentFactory() {
	}

	/**
	 * Creates and starts an isolated {@link Agent} configured with
	 * {@link OutputMode#none}, {@code dumponexit=false}, and {@code jmx=false}.
	 *
	 * @param sessionId
	 *            initial session identifier
	 * @param entryProbes
	 *            whether selective method-entry probes are configured
	 * @return started isolated {@link Agent} instance
	 * @throws Exception
	 *             if agent startup fails
	 */
	public static Agent createIsolatedAgent(final String sessionId,
			final boolean entryProbes) throws Exception {
		final AgentOptions options = new AgentOptions();
		options.setOutput(OutputMode.none);
		options.setDumpOnExit(false);
		options.setJmx(false);
		options.setSessionId(sessionId);
		options.setEntryProbes(entryProbes);
		final Agent agent = new Agent(options, IExceptionLogger.SYSTEM_ERR);
		agent.startup();
		return agent;
	}

}
