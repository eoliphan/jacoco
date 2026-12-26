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
import org.openjdk.jcstress.infra.results.III_Result;

/**
 * Verifies ADR-0013 detached snapshot stability under concurrent live probe
 * writes and {@link RuntimeData#reset()}.
 */
@JCStressTest
@Outcome(id = "1, 0, 1", expect = Expect.ACCEPTABLE, desc = "Collector inspected detached snapshot before mutator observed publication; snapshot stayed intact.")
@Outcome(id = "1, 1, 1", expect = Expect.ACCEPTABLE, desc = "Mutator overwrote live probes and reset RuntimeData concurrently with snapshot inspection; detached snapshot stayed immutable.")
@Outcome(id = "0, .*, .*", expect = Expect.FORBIDDEN, desc = "Detached snapshot must not reflect live probe writes or reset during concurrent inspection.")
@Outcome(id = "1, .*, 0", expect = Expect.FORBIDDEN, desc = "Detached snapshot must remain unchanged after concurrent live probe writes and RuntimeData.reset().")
@State
public class SnapshotStabilityUnderProbeWritesStress {

	private final RuntimeData data;
	private final boolean[] probes;
	private volatile ExecutionDataSnapshot published;

	public SnapshotStabilityUnderProbeWritesStress() {
		data = new RuntimeData();
		probes = data.getExecutionData(Long.valueOf(1L),
				"com/example/SnapshotTarget", 32).getProbes();
		probes[0] = true;
		probes[31] = true;
	}

	@Actor
	public void collector(final III_Result r) {
		final ExecutionDataSnapshot snap = data.captureHitsAndReset(false);
		published = snap;
		final List<ExecutionData> entries = snap.getExecutionData();
		final boolean[] copy = entries.isEmpty() ? null
				: entries.get(0).getProbes();
		r.r1 = (copy != null && copy != probes && copy[0] && copy[31]
				&& !copy[5]) ? 1 : 0;
	}

	@Actor
	public void mutator(final III_Result r) {
		final ExecutionDataSnapshot snap = published;
		if (snap != null) {
			probes[0] = false;
			probes[5] = true;
			probes[31] = false;
			data.reset();
			r.r2 = 1;
		} else {
			r.r2 = 0;
		}
	}

	@Arbiter
	public void arbiter(final III_Result r) {
		final List<ExecutionData> entries = published.getExecutionData();
		final boolean[] copy = entries.isEmpty() ? null
				: entries.get(0).getProbes();
		r.r3 = (copy != null && copy != probes && copy[0] && copy[31]
				&& !copy[5]) ? 1 : 0;
	}

}
