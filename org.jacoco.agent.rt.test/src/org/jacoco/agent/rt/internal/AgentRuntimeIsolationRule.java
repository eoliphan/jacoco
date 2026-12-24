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

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.jacoco.core.runtime.RuntimeData;
import org.junit.rules.ExternalResource;

/**
 * Isolates global static state held by {@link Agent}, {@link Offline}, and
 * {@code jacoco-agent.*} system properties around each test without touching
 * the shaded JaCoCo agent that measures self-coverage.
 */
public class AgentRuntimeIsolationRule extends ExternalResource {

	private static final String SYS_PREFIX = "jacoco-agent.";

	private Agent previousAgent;
	private RuntimeData previousOfflineData;
	private Map<String, String> previousProperties;

	@Override
	protected void before() throws Throwable {
		previousAgent = getAgentSingleton();
		previousOfflineData = getOfflineData();
		previousProperties = snapshotAgentSystemProperties();

		clearAgentSystemProperties();
		setAgentSingleton(null);
		setOfflineData(null);
	}

	@Override
	protected void after() {
		try {
			setAgentSingleton(previousAgent);
			setOfflineData(previousOfflineData);
		} catch (final Exception e) {
			throw new RuntimeException(
					"Failed to restore isolated agent runtime state.", e);
		} finally {
			restoreAgentSystemProperties(previousProperties);
		}
	}

	private static Agent getAgentSingleton() throws Exception {
		return (Agent) getStaticField(Agent.class, "singleton").get(null);
	}

	private static void setAgentSingleton(final Agent agent) throws Exception {
		getStaticField(Agent.class, "singleton").set(null, agent);
	}

	private static RuntimeData getOfflineData() throws Exception {
		return (RuntimeData) getStaticField(Offline.class, "data").get(null);
	}

	private static void setOfflineData(final RuntimeData data)
			throws Exception {
		getStaticField(Offline.class, "data").set(null, data);
	}

	private static Field getStaticField(final Class<?> type, final String name)
			throws Exception {
		final Field field = type.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static Map<String, String> snapshotAgentSystemProperties() {
		final Map<String, String> snapshot = new HashMap<String, String>();
		final Properties system = System.getProperties();
		for (final String name : system.stringPropertyNames()) {
			if (name.startsWith(SYS_PREFIX)) {
				snapshot.put(name, system.getProperty(name));
			}
		}
		return snapshot;
	}

	private static void clearAgentSystemProperties() {
		final Properties system = System.getProperties();
		final List<String> toRemove = new ArrayList<String>();
		for (final String name : system.stringPropertyNames()) {
			if (name.startsWith(SYS_PREFIX)) {
				toRemove.add(name);
			}
		}
		for (final String name : toRemove) {
			System.clearProperty(name);
		}
	}

	private static void restoreAgentSystemProperties(
			final Map<String, String> snapshot) {
		clearAgentSystemProperties();
		if (snapshot != null) {
			for (final Map.Entry<String, String> entry : snapshot.entrySet()) {
				System.setProperty(entry.getKey(), entry.getValue());
			}
		}
	}

}
