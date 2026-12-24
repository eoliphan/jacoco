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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;

import org.jacoco.agent.rt.RT;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Unit tests for {@link PreMain}.
 */
public class PreMainTest {

	@Rule
	public final AgentRuntimeIsolationRule isolation = new AgentRuntimeIsolationRule();

	@Rule
	public final TemporaryFolder folder = new TemporaryFolder();

	@Test
	public void premain_should_start_agent_and_configure_runtime_with_isolated_instrumentation()
			throws Exception {
		final RecordingInstrumentationHandler handler = new RecordingInstrumentationHandler();
		final Instrumentation inst = newInstrumentationProxy(handler);
		final String options = "output=none,dumponexit=false,jmx=false,sessionid=premain-session";

		if (AgentModule.isSupported()) {
			try {
				PreMain.premain(options, inst);
				fail("InvocationTargetException expected");
			} catch (final InvocationTargetException e) {
				assertTrue(e.getCause() instanceof IllegalAccessException);
			}

			assertEquals("premain-session", RT.getAgent().getSessionId());
			assertEquals(1, handler.redefineModuleCalls);
			assertEquals(0, handler.addTransformerCalls);
			assertEquals(getModule(Object.class), handler.redefinedModule);
			assertTrue(handler.extraOpens.containsKey("java.lang"));
			final Set<?> openedTo = handler.extraOpens.get("java.lang");
			assertEquals(1, openedTo.size());
			assertNotSame(getModule(AgentModule.class),
					openedTo.iterator().next());
		} else {
			try {
				PreMain.premain(options, inst);
				fail("RuntimeException expected");
			} catch (final RuntimeException e) {
				// expected without real JVM class retransformation
			}

			assertEquals("premain-session", RT.getAgent().getSessionId());
			assertEquals(1, handler.addTransformerCalls);
			assertEquals(1, handler.removeTransformerCalls);
		}
	}

	@Test
	public void premain_should_propagate_agent_startup_failure_before_instrumentation()
			throws Exception {
		final File invalidDest = folder.newFolder("not-a-file");
		final RecordingInstrumentationHandler handler = new RecordingInstrumentationHandler();
		final Instrumentation inst = newInstrumentationProxy(handler);
		final String options = "output=file,destfile="
				+ invalidDest.getAbsolutePath()
				+ ",dumponexit=false,jmx=false,sessionid=premain-fail";

		final PrintStream originalErr = System.err;
		final ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
		System.setErr(new PrintStream(capturedErr, true, "UTF-8"));
		try {
			PreMain.premain(options, inst);
			fail("IOException expected");
		} catch (final IOException e) {
			// expected
		} finally {
			System.setErr(originalErr);
		}

		assertEquals(0, handler.redefineModuleCalls);
		assertEquals(0, handler.addTransformerCalls);
		assertEquals(0, handler.removeTransformerCalls);
		try {
			RT.getAgent();
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertEquals("JaCoCo agent not started.", e.getMessage());
		}
	}

	private static Instrumentation newInstrumentationProxy(
			final InvocationHandler handler) {
		return (Instrumentation) Proxy.newProxyInstance(
				PreMainTest.class.getClassLoader(),
				new Class<?>[] { Instrumentation.class }, handler);
	}

	private static Object getModule(final Class<?> type) throws Exception {
		return Class.class.getMethod("getModule").invoke(type);
	}

	private static class RecordingInstrumentationHandler
			implements InvocationHandler {

		int redefineModuleCalls;
		int addTransformerCalls;
		int removeTransformerCalls;
		Object redefinedModule;
		Map<?, Set<?>> extraOpens;

		@SuppressWarnings("unchecked")
		public Object invoke(final Object proxy, final Method method,
				final Object[] args) {
			final String name = method.getName();
			if ("redefineModule".equals(name)) {
				redefineModuleCalls++;
				redefinedModule = args[0];
				extraOpens = (Map<?, Set<?>>) args[3];
				return null;
			}
			if ("addTransformer".equals(name)) {
				addTransformerCalls++;
				return null;
			}
			if ("removeTransformer".equals(name)) {
				removeTransformerCalls++;
				return Boolean.TRUE;
			}
			throw new AssertionError(
					"Unexpected Instrumentation call: " + name);
		}
	}

}
