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

import org.jacoco.core.runtime.RuntimeData;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

/**
 * Verifies volatile release-acquire publication semantics of
 * {@link RuntimeData#setSessionId(String)} and
 * {@link RuntimeData#getSessionId()} with respect to preceding probe writes on
 * x86_64 and arm64.
 */
@JCStressTest
@Outcome(id = "0, 0", expect = Expect.ACCEPTABLE, desc = "Reader observed initial session ID before writer published probe or session ID.")
@Outcome(id = "0, 1", expect = Expect.ACCEPTABLE, desc = "Reader observed initial session ID after probe write but before session ID publication.")
@Outcome(id = "1, 1", expect = Expect.ACCEPTABLE, desc = "Reader observed published session ID and the preceding probe write via volatile happens-before.")
@Outcome(id = "1, 0", expect = Expect.FORBIDDEN, desc = "Volatile RuntimeData.sessionId must not reorder a preceding probe write after session ID publication.")
@State
public class SessionIdPublicationStress {

	private static final String PUBLISHED_SESSION = "s1";

	private final RuntimeData data;
	private final boolean[] probes;

	public SessionIdPublicationStress() {
		data = new RuntimeData();
		probes = data.getExecutionData(Long.valueOf(1L),
				"com/example/SessionPubTarget", 4).getProbes();
	}

	@Actor
	public void writer() {
		probes[0] = true;
		data.setSessionId(PUBLISHED_SESSION);
	}

	@Actor
	public void reader(final II_Result r) {
		final String id = data.getSessionId();
		final boolean hit = probes[0];
		r.r1 = PUBLISHED_SESSION.equals(id) ? 1 : 0;
		r.r2 = hit ? 1 : 0;
	}

}
