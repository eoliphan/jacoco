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

import org.jacoco.core.runtime.ExecutionDataSnapshot;
import org.jacoco.core.runtime.RuntimeData;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

/**
 * Verifies that when {@link RuntimeData#captureHitsAndReset(boolean)} observes
 * a session ID published by {@link RuntimeData#setSessionId(String)}, it also
 * observes probe writes sequenced before that session ID update.
 */
@JCStressTest
@Outcome(id = "0, 0", expect = Expect.ACCEPTABLE, desc = "Collector captured initial session ID before probe write became visible.")
@Outcome(id = "0, 1", expect = Expect.ACCEPTABLE, desc = "Collector captured initial session ID after probe write became visible but before setSessionId.")
@Outcome(id = "1, 1", expect = Expect.ACCEPTABLE, desc = "Collector observed published session ID via volatile read and captured the preceding probe hit.")
@Outcome(id = "1, 0", expect = Expect.FORBIDDEN, desc = "Volatile sessionId read precedes probe scanning; observing published session ID cannot miss the preceding probe write.")
@State
public class SessionIdCollectVisibilityStress {

	private static final String PUBLISHED_SESSION = "s1";

	private final RuntimeData data;
	private final boolean[] probes;

	public SessionIdCollectVisibilityStress() {
		data = new RuntimeData();
		probes = data.getExecutionData(Long.valueOf(1L),
				"com/example/SessionCollectTarget", 32).getProbes();
	}

	@Actor
	public void writer() {
		probes[17] = true;
		data.setSessionId(PUBLISHED_SESSION);
	}

	@Actor
	public void collector(final II_Result r) {
		final ExecutionDataSnapshot snap = data.captureHitsAndReset(false);
		r.r1 = PUBLISHED_SESSION.equals(snap.getSessionInfo().getId()) ? 1 : 0;
		r.r2 = snap.hasHits() ? 1 : 0;
	}

}
