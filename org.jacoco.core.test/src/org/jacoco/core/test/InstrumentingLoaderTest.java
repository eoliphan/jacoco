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
package org.jacoco.core.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.junit.Test;

/**
 * Unit test for {@link InstrumentingLoader}.
 */
public class InstrumentingLoaderTest {

	public static class SampleTarget {
		public static int run(final boolean flag) {
			if (flag) {
				return 1;
			}
			return 2;
		}
	}

	@Test
	public void should_use_findLoadedClass() throws Exception {
		final InstrumentingLoader loader = new InstrumentingLoader(
				InstrumentingLoaderTest.class);
		final Class<?> c1 = loader
				.loadClass(InstrumentingLoaderTest.class.getName());
		final Class<?> c2 = loader
				.loadClass(InstrumentingLoaderTest.class.getName());
		assertSame(c1, c2);
	}

	@Test
	public void should_instrument_with_opt_in_entry_probes() throws Exception {
		final String vmName = SampleTarget.class.getName().replace('.', '/');

		final InstrumentingLoader offLoader = new InstrumentingLoader(
				SampleTarget.class, false);
		final Class<?> offClass = offLoader
				.loadClass(SampleTarget.class.getName());
		assertEquals(Integer.valueOf(1), offClass
				.getMethod("run", boolean.class).invoke(null, Boolean.TRUE));
		final ExecutionDataStore offStore = offLoader.collect();
		final ExecutionData offData = findByName(offStore, vmName);
		assertNotNull(offData);

		final InstrumentingLoader onLoader = new InstrumentingLoader(
				SampleTarget.class, true);
		final Class<?> onClass = onLoader
				.loadClass(SampleTarget.class.getName());
		assertEquals(Integer.valueOf(1), onClass.getMethod("run", boolean.class)
				.invoke(null, Boolean.TRUE));
		final ExecutionDataStore onStore = onLoader.collect();
		final ExecutionData onData = findByName(onStore, vmName);
		assertNotNull(onData);

		assertFalse(offLoader.isEntryProbes());
		assertTrue(onLoader.isEntryProbes());
		assertTrue(
				"Expected tail-appended entry probes to increase probe count",
				onData.getProbes().length > offData.getProbes().length);
		for (int i = 0; i < offData.getProbes().length; i++) {
			assertEquals("Standard probe " + i + " should match",
					offData.getProbes()[i], onData.getProbes()[i]);
		}
	}

	private static ExecutionData findByName(final ExecutionDataStore store,
			final String vmName) {
		for (final ExecutionData data : store.getContents()) {
			if (vmName.equals(data.getName())) {
				return data;
			}
		}
		return null;
	}

}
