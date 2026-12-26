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
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.runtime.CollectionOutcome;
import org.jacoco.core.runtime.EvidenceCompleteness;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.UncertaintyScope;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.IIII_Result;

/**
 * Exercises a concurrent probe write on a cached array against non-quiescent
 * {@link RuntimeData#collectHitsAndReset(org.jacoco.core.data.IExecutionDataVisitor, org.jacoco.core.data.ISessionInfoVisitor, boolean)}
 * on an already-hot class.
 *
 * <p>
 * Demonstrates ADR-0011: pre-existing hits are always preserved and
 * non-quiescent collection reports {@link EvidenceCompleteness#UNKNOWN} for
 * {@link UncertaintyScope#JVM}, while a racing write landing between
 * {@code probes.clone()} and {@code Arrays.fill(probes, false)} can be cleared
 * without appearing in the snapshot ({@code 1, 0, 0, 1}).
 * </p>
 */
@JCStressTest
@Outcome(id = "1, 1, 0, 1", expect = Expect.ACCEPTABLE, desc = "Racing probe write occurred before clone; both hits captured, live array cleared, and UNKNOWN reported.")
@Outcome(id = "1, 0, 1, 1", expect = Expect.ACCEPTABLE, desc = "Racing probe write occurred after Arrays.fill reset; prior hit preserved, UNKNOWN reported, and late write remains live.")
@Outcome(id = "1, 0, 0, 1", expect = Expect.ACCEPTABLE_INTERESTING, desc = "ADR-0011 read-then-reset race window: writer updated cached array between clone and Arrays.fill; prior hit preserved and UNKNOWN reported.")
@Outcome(id = "1, 1, 1, 1", expect = Expect.FORBIDDEN, desc = "Coherence forbids clone observing the single racing write while Arrays.fill fails to clear it.")
@Outcome(id = "0, .*, .*, .*", expect = Expect.FORBIDDEN, desc = "Pre-existing hit probes[0] must never be lost during collection.")
@Outcome(id = "1, .*, .*, 0", expect = Expect.FORBIDDEN, desc = "Non-quiescent collection must report UNKNOWN completeness for JVM scope and clear probes[0].")
@State
public class ProbeWriteVsCollectNonQuiescentStress {

	private final RuntimeData data;
	private final boolean[] probes;
	private CollectionOutcome outcome;

	public ProbeWriteVsCollectNonQuiescentStress() {
		data = new RuntimeData();
		probes = data.getExecutionData(Long.valueOf(1L),
				"com/example/NonQuiescentTarget", 32).getProbes();
		probes[0] = true;
	}

	@Actor
	public void writer() {
		probes[17] = true;
	}

	@Actor
	public void collector() {
		outcome = data.collectHitsAndReset(new ExecutionDataStore(),
				new SessionInfoStore(), false);
	}

	@Arbiter
	public void arbiter(final IIII_Result r) {
		final List<ExecutionData> entries = outcome.getSnapshot()
				.getExecutionData();
		final boolean[] snapProbes = entries.isEmpty() ? null
				: entries.get(0).getProbes();
		r.r1 = (snapProbes != null && snapProbes[0]) ? 1 : 0;
		r.r2 = (snapProbes != null && snapProbes[17]) ? 1 : 0;
		r.r3 = probes[17] ? 1 : 0;
		final boolean metadataAndResetOk = outcome
				.getCompleteness() == EvidenceCompleteness.UNKNOWN
				&& outcome.getAffectedScope() == UncertaintyScope.JVM
				&& !probes[0];
		r.r4 = metadataAndResetOk ? 1 : 0;
	}

}
