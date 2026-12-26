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

import java.util.List;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.runtime.ExecutionDataSnapshot;
import org.jacoco.core.runtime.RuntimeData;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

/**
 * Verifies that skipping {@code Arrays.fill} on cold classes preserves a single
 * racing probe write on an initially unhit class: the write is either captured
 * in the snapshot and cleared, or left intact in the live array.
 */
@JCStressTest
@Outcome(id = "1, 0", expect = Expect.ACCEPTABLE, desc = "Probe write became visible before scan and clone; hit captured in snapshot and cleared from live array.")
@Outcome(id = "0, 1", expect = Expect.ACCEPTABLE, desc = "Collector observed a cold array and skipped reset, leaving the racing probe write in the live array.")
@Outcome(id = "0, 0", expect = Expect.FORBIDDEN, desc = "Cold-class collection must not clear a probe array without capturing the racing write.")
@Outcome(id = "1, 1", expect = Expect.FORBIDDEN, desc = "Coherence forbids clone capturing the single write while Arrays.fill leaves it set.")
@State
public class ProbeWriteVsCollectColdClassStress {

	private final RuntimeData data;
	private final boolean[] probes;
	private ExecutionDataSnapshot snapshot;

	public ProbeWriteVsCollectColdClassStress() {
		data = new RuntimeData();
		probes = data.getExecutionData(Long.valueOf(1L),
				"com/example/ColdRaceTarget", 32).getProbes();
	}

	@Actor
	public void writer() {
		probes[20] = true;
	}

	@Actor
	public void collector() {
		snapshot = data.captureHitsAndReset(false);
	}

	@Arbiter
	public void arbiter(final II_Result r) {
		final List<ExecutionData> entries = snapshot.getExecutionData();
		final boolean captured = !entries.isEmpty()
				&& entries.get(0).getProbes()[20];
		r.r1 = captured ? 1 : 0;
		r.r2 = probes[20] ? 1 : 0;
	}

}
