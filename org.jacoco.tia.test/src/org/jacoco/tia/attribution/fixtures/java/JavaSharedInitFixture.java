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
package org.jacoco.tia.attribution.fixtures.java;

import java.util.HashMap;
import java.util.Map;

/**
 * Java fixture exercising shared initialization ({@code <clinit>} and shared
 * container setup) separate from per-test methods.
 */
public final class JavaSharedInitFixture {

	private static final Map<Integer, String> SHARED_TABLE = buildInitialTable();

	private static int sharedSeed;

	private JavaSharedInitFixture() {
	}

	private static Map<Integer, String> buildInitialTable() {
		final Map<Integer, String> table = new HashMap<>();
		table.put(1, "alpha");
		table.put(2, "beta");
		return table;
	}

	public static void prepareContainerSetup(final int seed) {
		sharedSeed = seed * 10;
	}

	public static String lookupForConsumerA(final int key) {
		final String base = SHARED_TABLE.getOrDefault(key, "missing");
		return "A:" + base + ":" + sharedSeed;
	}

	public static String lookupForConsumerB(final int key) {
		final String base = SHARED_TABLE.getOrDefault(key, "missing");
		return "B:" + base + ":" + sharedSeed;
	}

}
