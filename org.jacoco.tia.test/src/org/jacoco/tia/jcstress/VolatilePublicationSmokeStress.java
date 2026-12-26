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
package org.jacoco.tia.jcstress;

import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

/**
 * Smoke jcstress case verifying volatile release-acquire publication across
 * threads on both x86_64 and arm64 memory models.
 */
@JCStressTest
@Outcome(id = "0, 0", expect = Expect.ACCEPTABLE, desc = "Reader observed initial state before writer published.")
@Outcome(id = "0, 1", expect = Expect.ACCEPTABLE, desc = "Reader saw flag unset while payload was already written.")
@Outcome(id = "1, 1", expect = Expect.ACCEPTABLE, desc = "Reader observed published flag and payload.")
@Outcome(id = "1, 0", expect = Expect.FORBIDDEN, desc = "Volatile publication must not reorder payload after flag.")
@State
public class VolatilePublicationSmokeStress {

	private int payload;
	private volatile int ready;

	@Actor
	public void writer() {
		payload = 1;
		ready = 1;
	}

	@Actor
	public void reader(final II_Result r) {
		final int flag = ready;
		final int value = payload;
		r.r1 = flag;
		r.r2 = value;
	}

}
