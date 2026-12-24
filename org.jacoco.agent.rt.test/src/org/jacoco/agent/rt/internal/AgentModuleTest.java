/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Evgeny Mandrikov - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.agent.rt.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;

import org.jacoco.core.test.validation.JavaVersion;
import org.junit.Assume;
import org.junit.Test;

/**
 * Unit tests for {@link AgentModule}.
 */
public class AgentModuleTest {

	@Test
	public void isSupported_should_return_false_before_Java9() {
		Boolean expected = Boolean
				.valueOf(!JavaVersion.current().isBefore("9"));
		Boolean supported = Boolean.valueOf(AgentModule.isSupported());
		assertEquals(expected, supported);
	}

	@Test
	public void should_only_load_classes_in_scope() throws Exception {
		AgentModule am = new AgentModule();
		Class<? extends Target> targetclass = am
				.loadClassInModule(TargetImpl.class);
		Target t = targetclass.getDeclaredConstructor().newInstance();

		assertNotSame(this.getClass().getClassLoader(),
				t.getClass().getClassLoader());
		assertSame(AgentModule.class.getProtectionDomain(),
				t.getClass().getProtectionDomain());
		assertSame(t.getClass().getClassLoader(),
				t.getInnerClassInstance().getClass().getClassLoader());
		assertNotSame(this.getClass().getClassLoader(),
				t.getInnerClassInstance().getClass().getClassLoader());
		assertSame(this.getClass().getClassLoader(),
				t.getOtherClassInstance().getClass().getClassLoader());
	}

	@Test
	public void openPackage_should_redefine_target_module_for_isolated_unnamed_module()
			throws Exception {
		Assume.assumeTrue(AgentModule.isSupported());

		final Object[] captured = new Object[6];
		final Instrumentation inst = (Instrumentation) Proxy.newProxyInstance(
				getClass().getClassLoader(),
				new Class<?>[] { Instrumentation.class },
				new InvocationHandler() {
					public Object invoke(final Object proxy,
							final Method method, final Object[] args) {
						assertEquals("redefineModule", method.getName());
						System.arraycopy(args, 0, captured, 0, args.length);
						return null;
					}
				});

		final AgentModule am = new AgentModule();
		am.openPackage(inst, Object.class);

		final Method getModule = Class.class.getMethod("getModule");
		assertEquals(getModule.invoke(Object.class), captured[0]);
		assertTrue(((Set<?>) captured[1]).isEmpty());
		assertTrue(((Map<?, ?>) captured[2]).isEmpty());
		@SuppressWarnings("unchecked")
		final Map<String, Set<?>> extraOpens = (Map<String, Set<?>>) captured[3];
		assertEquals(1, extraOpens.size());
		assertTrue(extraOpens.containsKey("java.lang"));
		assertEquals(1, extraOpens.get("java.lang").size());
		assertNotSame(getModule.invoke(AgentModule.class),
				extraOpens.get("java.lang").iterator().next());
		assertTrue(((Set<?>) captured[4]).isEmpty());
		assertTrue(((Map<?, ?>) captured[5]).isEmpty());
	}

	public interface Target {

		Object getInnerClassInstance();

		Object getOtherClassInstance();

	}

	public static class TargetImpl implements Target {

		static class Inner {
		}

		public Object getInnerClassInstance() {
			return new Inner();
		}

		public Object getOtherClassInstance() {
			return new Other();
		}
	}

	public static class Other {
	}

}
