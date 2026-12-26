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
package org.jacoco.core.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationTargetException;

import org.junit.Test;

/**
 * Unit tests for {@link ProbeScanner} initialization and fallback behavior.
 */
public class ProbeScannerTest {

	@Test
	public void should_fall_back_to_loop_scanner_when_class_is_absent() {
		final ProbeScanner scanner = ProbeScanner
				.create("org.jacoco.core.data.NonExistentProbeScanner");
		assertEquals(ProbeScanner.class, scanner.getClass());
		assertFalse(scanner.hasHits(new boolean[0]));
		assertFalse(scanner.hasHits(new boolean[32]));
		final boolean[] probes = new boolean[32];
		probes[31] = true;
		assertTrue(scanner.hasHits(probes));
	}

	@Test
	public void should_fail_visibly_when_scanner_instantiation_fails() {
		try {
			ProbeScanner.create(FailingProbeScanner.class.getName());
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertTrue(e.getCause() instanceof InvocationTargetException);
		}
	}

	@Test
	public void should_fail_visibly_when_scanner_class_has_wrong_type() {
		try {
			ProbeScanner.create(String.class.getName());
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertTrue(e.getCause() instanceof ClassCastException);
		}
	}

	static final class FailingProbeScanner extends ProbeScanner {
		FailingProbeScanner() {
			throw new RuntimeException("boom");
		}
	}

}
