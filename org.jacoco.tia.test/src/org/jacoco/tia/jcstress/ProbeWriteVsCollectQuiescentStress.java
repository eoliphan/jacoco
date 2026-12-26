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

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.runtime.CollectionOutcome;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.UncertaintyScope;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.IIII_Result;

/**
 * Verifies ADR-0011 lossless collection at a quiescent boundary: once the
 * writer stops, publishes its writes via a happens-before edge, and stays
 * stopped through reset, collection captures every hit, resets the live array
 * cleanly, and reports complete evidence.
 */
@JCStressTest
@Outcome(id = "0, 0, 0, 0", expect = Expect.ACCEPTABLE, desc = "Collector checked before writer reached the quiescent boundary and deferred collection.")
@Outcome(id = "1, 1, 1, 1", expect = Expect.ACCEPTABLE, desc = "At the quiescent boundary (ADR-0011), collector captured all probe writes losslessly, reset the live array, and reported COMPLETE.")
@Outcome(id = "1, 0, .*, .*", expect = Expect.FORBIDDEN, desc = "ADR-0011 forbids losing any probe hit once writers have stopped with visible writes before collection.")
@Outcome(id = "1, 1, 0, .*", expect = Expect.FORBIDDEN, desc = "Quiescent collection must leave all live probes cleared when writers stay stopped through reset.")
@Outcome(id = "1, 1, 1, 0", expect = Expect.FORBIDDEN, desc = "Delivered quiescent collection from a clean interval must report COMPLETE with null affected scope.")
@State
public class ProbeWriteVsCollectQuiescentStress {

	private final RuntimeData data;
	private final boolean[] probes;
	private volatile boolean quiescentBoundary;

	public ProbeWriteVsCollectQuiescentStress() {
		data = new RuntimeData();
		probes = data.getExecutionData(Long.valueOf(1L),
				"com/example/QuiescentTarget", 32).getProbes();
	}

	@Actor
	public void writer() {
		probes[0] = true;
		probes[17] = true;
		quiescentBoundary = true;
	}

	@Actor
	public void collector(final IIII_Result r) {
		if (!quiescentBoundary) {
			r.r1 = 0;
			r.r2 = 0;
			r.r3 = 0;
			r.r4 = 0;
			return;
		}
		final ExecutionDataStore delivered = new ExecutionDataStore();
		final CollectionOutcome outcome = data.collectHitsAndReset(delivered,
				new SessionInfoStore(), true, UncertaintyScope.INVOCATION);
		final ExecutionData ed = delivered.get(1L);
		final boolean capturedAll = ed != null && ed.getProbes()[0]
				&& ed.getProbes()[17];
		final boolean liveClean = !probes[0] && !probes[17];
		final boolean complete = outcome.isDelivered() && outcome.isComplete()
				&& outcome.getAffectedScope() == null;
		r.r1 = 1;
		r.r2 = capturedAll ? 1 : 0;
		r.r3 = liveClean ? 1 : 0;
		r.r4 = complete ? 1 : 0;
	}

}
