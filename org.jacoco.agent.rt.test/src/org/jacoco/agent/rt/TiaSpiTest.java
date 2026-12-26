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
package org.jacoco.agent.rt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.jacoco.agent.rt.internal.Agent;
import org.jacoco.agent.rt.internal.AgentRuntimeIsolationRule;
import org.jacoco.core.JaCoCo;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.runtime.AgentOptions;
import org.jacoco.core.runtime.AgentOptions.OutputMode;
import org.jacoco.core.runtime.ExecutionDataSnapshot;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.UncertaintyScope;
import org.junit.Rule;
import org.junit.Test;

/**
 * Unit tests for the unshaded TIA SPI in {@code org.jacoco.agent.rt}.
 */
public class TiaSpiTest {

	@Rule
	public final AgentRuntimeIsolationRule isolation = new AgentRuntimeIsolationRule();

	@Test
	public void tiaRT_should_report_availability_and_throw_before_start()
			throws Exception {
		assertFalse(TiaRT.isAvailable());
		try {
			TiaRT.getAgent();
			fail("IllegalStateException expected");
		} catch (final IllegalStateException e) {
			assertEquals("JaCoCo agent not started.", e.getMessage());
		}

		final AgentOptions options = baseOptions("spi-session", false);
		final Agent started = Agent.getInstance(options);

		assertTrue(TiaRT.isAvailable());
		final ITiaAgent tiaAgent = TiaRT.getAgent();
		assertSame(started.getTiaAgent(), tiaAgent);
		assertEquals(JaCoCo.VERSION, tiaAgent.getVersion());
		assertEquals(JaCoCo.COMMITID, tiaAgent.getCommitId());
		assertEquals("spi-session", tiaAgent.getSessionId());
		assertEquals(TiaEntryProbePolicy.NONE, tiaAgent.getEntryProbePolicy());
		assertNotNull(tiaAgent.getJvmId());
		assertTrue(tiaAgent.getJvmId().length() > 0);

		final String originalJvmId = tiaAgent.getJvmId();
		tiaAgent.setSessionId("updated-session");
		assertEquals("updated-session", tiaAgent.getSessionId());
		assertEquals("updated-session", RT.getAgent().getSessionId());
		assertEquals(originalJvmId, tiaAgent.getJvmId());
	}

	@Test
	public void collectHitsAndReset_should_deliver_detached_hits_metadata_and_layout_provenance()
			throws Exception {
		final Agent started = Agent
				.getInstance(baseOptions("run-session", true));
		final ITiaAgent tiaAgent = TiaRT.getAgent();
		assertEquals(TiaEntryProbePolicy.SELECTIVE,
				tiaAgent.getEntryProbePolicy());

		final RuntimeData data = started.getData();
		final long hitClassId = 0x11223344L;
		final long offlineClassId = 0x55667788L;
		final long unhitClassId = 0x99AABBCCL;

		final String fp = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
		data.recordProbeLayout(
				new ProbeLayoutInfo(hitClassId, "com/example/HitTarget", 2, 1,
						EntryProbePolicy.SELECTIVE, 1, fp));

		final boolean[] hitProbes = data
				.getExecutionData(Long.valueOf(hitClassId),
						"com/example/HitTarget", 3)
				.getProbes();
		hitProbes[0] = true;
		hitProbes[2] = true;

		final boolean[] offlineProbes = data
				.getExecutionData(Long.valueOf(offlineClassId),
						"com/example/OfflineTarget", 2)
				.getProbes();
		offlineProbes[1] = true;

		data.getExecutionData(Long.valueOf(unhitClassId),
				"com/example/UnhitTarget", 2);

		final TiaCollectionRequest request = TiaCollectionRequest.builder()
				.quiescent(true).scope(TiaUncertaintyScope.INVOCATION)
				.testRunId("run-1").invocationId("inv-1").attemptId("att-1")
				.build();

		final RecordingListener listener = new RecordingListener(true);
		final TiaCollectionOutcome outcome = tiaAgent
				.collectHitsAndReset(request, listener);

		assertTrue(outcome.isCollectionSucceeded());
		assertTrue(outcome.isDelivered());
		assertTrue(outcome.isComplete());
		assertTrue(outcome.hasHits());
		assertTrue(outcome.isQuiescent());
		assertEquals(TiaCollectionStatus.COMPLETE,
				outcome.getCollectionStatus());
		assertEquals(TiaDeliveryOutcome.DELIVERED,
				outcome.getDeliveryOutcome());
		assertEquals(TiaEvidenceCompleteness.COMPLETE,
				outcome.getCompleteness());
		assertNull(outcome.getAffectedScope());
		assertNull(outcome.getFailure());
		assertTrue(tiaAgent.getPendingSnapshots().isEmpty());

		// Live probes were reset in place
		assertArrayEquals(new boolean[] { false, false, false }, hitProbes);
		assertArrayEquals(new boolean[] { false, false }, offlineProbes);

		// Listener lifecycle and metadata checks
		assertEquals(1, listener.starts.size());
		assertEquals(1, listener.ends.size());
		assertSame(listener.starts.get(0), listener.ends.get(0));
		final TiaEvidenceMetadata meta = outcome.getMetadata();
		assertSame(meta, listener.starts.get(0));
		assertEquals(1L, meta.getSnapshotId());
		assertEquals("run-session", meta.getSessionId());
		assertEquals(tiaAgent.getJvmId(), meta.getJvmId());
		assertEquals("run-1", meta.getTestRunId());
		assertEquals("inv-1", meta.getInvocationId());
		assertEquals("att-1", meta.getAttemptId());
		assertTrue(meta.getDumpTimeStamp() >= meta.getStartTimeStamp());
		assertEquals(TiaUncertaintyScope.INVOCATION, meta.getScope());
		assertTrue(meta.isQuiescent());
		assertTrue(meta.isFromCleanInterval());
		assertEquals(2, meta.getHitClassCount());
		assertEquals(JaCoCo.VERSION, meta.getJacocoVersion());
		assertEquals(JaCoCo.COMMITID, meta.getJacocoCommitId());
		assertEquals(TiaEntryProbePolicy.SELECTIVE, meta.getEntryProbePolicy());
		assertEquals(1, meta.getLayoutFingerprintVersion());

		// Listener received only the 2 hit classes (not UnhitTarget)
		assertEquals(2, listener.records.size());
		TiaClassHits hitRecord = findById(outcome.getSnapshot().getClassHits(),
				hitClassId);
		TiaClassHits offlineRecord = findById(
				outcome.getSnapshot().getClassHits(), offlineClassId);
		assertNotNull(hitRecord);
		assertNotNull(offlineRecord);

		// Listener mutated its received arrays; snapshot remains unmutated
		assertArrayEquals(new boolean[] { true, false, true },
				hitRecord.getProbes());
		assertTrue(hitRecord.isProbeHit(0));
		assertFalse(hitRecord.isProbeHit(1));
		assertEquals(3, hitRecord.getProbeCount());
		assertEquals(TiaEntryProbePolicy.SELECTIVE,
				hitRecord.getLayoutProvenance().getEntryProbePolicy());
		assertEquals(3, hitRecord.getLayoutProvenance().getProbeCount());
		assertEquals(1,
				hitRecord.getLayoutProvenance().getFingerprintVersion());
		assertEquals(fp, hitRecord.getLayoutProvenance().getFingerprint());
		assertTrue(hitRecord.getLayoutProvenance().hasFingerprint());

		assertArrayEquals(new boolean[] { false, true },
				offlineRecord.getProbes());
		assertFalse(offlineRecord.getLayoutProvenance().hasFingerprint());
		assertEquals(TiaEntryProbePolicy.UNKNOWN,
				offlineRecord.getLayoutProvenance().getEntryProbePolicy());
		assertEquals(0,
				offlineRecord.getLayoutProvenance().getFingerprintVersion());
		assertNull(offlineRecord.getLayoutProvenance().getFingerprint());

		// Subsequent quiescent collection with zero hits is COMPLETE + empty
		final RecordingListener zeroListener = new RecordingListener(false);
		final TiaCollectionOutcome zeroOutcome = tiaAgent.collectHitsAndReset(
				TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),
				zeroListener);
		assertTrue(zeroOutcome.isCollectionSucceeded());
		assertTrue(zeroOutcome.isDelivered());
		assertTrue(zeroOutcome.isComplete());
		assertFalse(zeroOutcome.hasHits());
		assertNull(zeroOutcome.getAffectedScope());
		assertEquals(1, zeroListener.starts.size());
		assertEquals(0, zeroListener.records.size());
		assertEquals(1, zeroListener.ends.size());
	}

	@Test
	public void failing_listener_should_report_delivery_failure_and_retain_unmutated_snapshot()
			throws Exception {
		final Agent started = Agent
				.getInstance(baseOptions("fail-session", false));
		final ITiaAgent tiaAgent = TiaRT.getAgent();
		final boolean[] probes = started.getData()
				.getExecutionData(Long.valueOf(777L), "com/example/Failing", 2)
				.getProbes();
		probes[0] = true;

		final RuntimeException boom = new IllegalStateException(
				"listener blew up");
		final TiaCollectionOutcome outcome = tiaAgent.collectHitsAndReset(
				TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),
				new ITiaEvidenceListener() {
					public void onCollectionStart(
							final TiaEvidenceMetadata metadata) {
					}

					public void onClassHits(final long classId,
							final String className, final boolean[] p,
							final TiaClassLayoutProvenance layout) {
						// Mutate listener's copy before throwing
						Arrays.fill(p, false);
						throw boom;
					}

					public void onCollectionEnd(
							final TiaEvidenceMetadata metadata) {
					}
				});

		assertTrue(outcome.isCollectionSucceeded());
		assertEquals(TiaCollectionStatus.COMPLETE,
				outcome.getCollectionStatus());
		assertFalse(outcome.isDelivered());
		assertEquals(TiaDeliveryOutcome.FAILED_UNCERTAIN,
				outcome.getDeliveryOutcome());
		assertFalse(outcome.isComplete());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				outcome.getCompleteness());
		assertEquals(TiaUncertaintyScope.INVOCATION,
				outcome.getAffectedScope());
		assertSame(boom, outcome.getFailure());
		assertTrue(outcome.hasHits());
		assertNotNull(outcome.getSnapshot());
		assertArrayEquals(new boolean[] { true, false },
				outcome.getSnapshot().getClassHits().get(0).getProbes());
		assertTrue(tiaAgent.getPendingSnapshots().isEmpty());
	}

	@Test
	public void listener_error_should_leave_snapshot_pending_for_explicit_resolution()
			throws Exception {
		final Agent started = Agent
				.getInstance(baseOptions("error-session", false));
		final ITiaAgent tiaAgent = TiaRT.getAgent();
		started.getData()
				.getExecutionData(Long.valueOf(888L), "com/example/Err", 1)
				.getProbes()[0] = true;

		final AssertionError fatal = new AssertionError("oom-like error");
		try {
			tiaAgent.collectHitsAndReset(
					TiaCollectionRequest
							.quiescent(TiaUncertaintyScope.CONTAINER),
					new ITiaEvidenceListener() {
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
							throw fatal;
						}

						public void onClassHits(final long classId,
								final String className, final boolean[] probes,
								final TiaClassLayoutProvenance layout) {
						}

						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
						}
					});
			fail("AssertionError expected");
		} catch (final AssertionError e) {
			assertSame(fatal, e);
		}

		assertEquals(1, tiaAgent.getPendingSnapshots().size());
		final TiaEvidenceSnapshot pending = tiaAgent.getPendingSnapshots()
				.get(0);
		assertSame(pending,
				tiaAgent.getPendingSnapshot(pending.getSnapshotId()));
		assertNull(tiaAgent.getPendingSnapshot(99999L));

		final IOException lossCause = new IOException("sink closed");
		final TiaCollectionOutcome knownLoss = tiaAgent
				.recordKnownLoss(pending.getSnapshotId(), lossCause);
		assertEquals(TiaCollectionStatus.COMPLETE,
				knownLoss.getCollectionStatus());
		assertEquals(TiaDeliveryOutcome.FAILED_KNOWN_LOSS,
				knownLoss.getDeliveryOutcome());
		assertEquals(TiaEvidenceCompleteness.INCOMPLETE,
				knownLoss.getCompleteness());
		assertEquals(TiaUncertaintyScope.CONTAINER,
				knownLoss.getAffectedScope());
		assertSame(lossCause, knownLoss.getFailure());
		assertSame(pending, knownLoss.getSnapshot());
		assertTrue(tiaAgent.getPendingSnapshots().isEmpty());
	}

	@Test
	public void nonQuiescent_and_subsequent_quiescent_collections_should_track_clean_interval()
			throws Exception {
		final Agent started = Agent
				.getInstance(baseOptions("nq-session", false));
		final ITiaAgent tiaAgent = TiaRT.getAgent();
		final RecordingListener listener = new RecordingListener(false);

		final TiaCollectionOutcome nonQuiescent = tiaAgent
				.collectHitsAndReset(TiaCollectionRequest.nonQuiescent(
						TiaUncertaintyScope.INVOCATION), listener);
		assertEquals(TiaCollectionStatus.NON_QUIESCENT,
				nonQuiescent.getCollectionStatus());
		assertEquals(TiaDeliveryOutcome.DELIVERED,
				nonQuiescent.getDeliveryOutcome());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				nonQuiescent.getCompleteness());
		assertEquals(TiaUncertaintyScope.JVM, nonQuiescent.getAffectedScope());
		assertFalse(nonQuiescent.isQuiescent());

		final TiaCollectionOutcome afterDirty = tiaAgent.collectHitsAndReset(
				TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),
				listener);
		assertEquals(TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL,
				afterDirty.getCollectionStatus());
		assertEquals(TiaDeliveryOutcome.DELIVERED,
				afterDirty.getDeliveryOutcome());
		assertEquals(TiaEvidenceCompleteness.COMPLETE,
				afterDirty.getCompleteness());
		assertEquals(TiaUncertaintyScope.JVM, afterDirty.getAffectedScope());
		assertFalse(afterDirty.getMetadata().isFromCleanInterval());

		final TiaCollectionOutcome clean = tiaAgent.collectHitsAndReset(
				TiaCollectionRequest.quiescent(TiaUncertaintyScope.TEST_RUN),
				listener);
		assertEquals(TiaCollectionStatus.COMPLETE, clean.getCollectionStatus());
		assertNull(clean.getAffectedScope());
		assertTrue(clean.getMetadata().isFromCleanInterval());

		// Also cover TEST_RUN widening and mismatched layout provenance
		started.getData().recordProbeLayout(new ProbeLayoutInfo(500L,
				"com/example/OtherName", 2, 0, EntryProbePolicy.NONE, 1, "aa"));
		started.getData().recordProbeLayout(
				new ProbeLayoutInfo(501L, "com/example/WrongCount", 5, 0,
						EntryProbePolicy.NONE, 1, "bb"));
		started.getData().getExecutionData(Long.valueOf(500L),
				"com/example/ActualName", 2).getProbes()[0] = true;
		started.getData().getExecutionData(Long.valueOf(501L),
				"com/example/WrongCount", 2).getProbes()[0] = true;
		final TiaEvidenceSnapshot snap = tiaAgent
				.captureHitsAndReset(TiaCollectionRequest
						.nonQuiescent(TiaUncertaintyScope.TEST_RUN));
		for (final TiaClassHits h : snap.getClassHits()) {
			assertFalse(h.getLayoutProvenance().hasFingerprint());
		}
		final TiaCollectionOutcome testRunOutcome = tiaAgent
				.acknowledgeDelivery(snap.getSnapshotId());
		assertEquals(TiaUncertaintyScope.TEST_RUN,
				testRunOutcome.getAffectedScope());
	}

	@Test
	public void collection_failure_should_report_failed_collection_and_not_attempted_delivery()
			throws Exception {
		final RuntimeException captureFailure = new IllegalStateException(
				"capture boom");
		final RuntimeData failingData = new RuntimeData() {
			@Override
			public ExecutionData getExecutionData(final Long id,
					final String name, final int probecount) {
				throw captureFailure;
			}
		};
		// Trigger capture failure by passing a RuntimeData whose
		// collectStoreHitsAndReset throws via reflection-injected store or
		// subclass
		final AgentOptions options = baseOptions("cap-fail", false);
		final Class<?> tiaAgentClass = Class
				.forName("org.jacoco.agent.rt.internal.TiaAgent");
		final Constructor<?> ctor = tiaAgentClass.getDeclaredConstructor(
				RuntimeData.class, AgentOptions.class, String.class);
		ctor.setAccessible(true);

		// Create a RuntimeData whose pendingSnapshots map throws on put to
		// force captureHitsAndReset failure
		final RuntimeData brokenData = new RuntimeData();
		brokenData.setSessionId(null);
		final Field pendingField = RuntimeData.class
				.getDeclaredField("pendingSnapshots");
		pendingField.setAccessible(true);
		pendingField.set(brokenData, Collections.emptyMap());

		final ITiaAgent failingAgent = (ITiaAgent) ctor.newInstance(brokenData,
				options, "jvm-fail");

		final TiaCollectionRequest req = TiaCollectionRequest.builder()
				.quiescent(true).scope(TiaUncertaintyScope.INVOCATION)
				.testRunId("r").invocationId("i").attemptId("a").build();
		final TiaCollectionOutcome outcome = failingAgent
				.collectHitsAndReset(req, new RecordingListener(false));

		assertFalse(outcome.isCollectionSucceeded());
		assertFalse(outcome.isDelivered());
		assertFalse(outcome.isComplete());
		assertFalse(outcome.hasHits());
		assertEquals(TiaCollectionStatus.FAILED, outcome.getCollectionStatus());
		assertEquals(TiaDeliveryOutcome.NOT_ATTEMPTED,
				outcome.getDeliveryOutcome());
		assertEquals(TiaEvidenceCompleteness.UNKNOWN,
				outcome.getCompleteness());
		assertEquals(TiaUncertaintyScope.JVM, outcome.getAffectedScope());
		assertNull(outcome.getSnapshot());
		assertEquals(-1L, outcome.getMetadata().getSnapshotId());
		assertEquals("<none>", outcome.getMetadata().getSessionId());
		assertNotNull(outcome.getFailure());
		assertTrue(outcome.toString().contains("FAILED"));
		assertNotNull(failingData);
	}

	@Test
	public void external_core_pending_snapshots_should_still_be_visible_and_resolvable()
			throws Exception {
		final Agent started = Agent.getInstance(baseOptions("ext-core", false));
		final ITiaAgent tiaAgent = TiaRT.getAgent();
		started.getData()
				.getExecutionData(Long.valueOf(321L), "com/example/Ext", 1)
				.getProbes()[0] = true;
		final ExecutionDataSnapshot coreSnap = started.getData()
				.captureHitsAndReset(true, UncertaintyScope.CONTAINER);

		assertEquals(1, tiaAgent.getPendingSnapshots().size());
		final TiaEvidenceSnapshot viewed = tiaAgent
				.getPendingSnapshot(coreSnap.getId());
		assertNotNull(viewed);
		assertEquals(coreSnap.getId(), viewed.getSnapshotId());
		assertNull(viewed.getMetadata().getTestRunId());

		final TiaCollectionOutcome out = tiaAgent
				.recordUncertainDelivery(coreSnap.getId(), null);
		assertEquals(TiaDeliveryOutcome.FAILED_UNCERTAIN,
				out.getDeliveryOutcome());
		assertEquals(TiaUncertaintyScope.CONTAINER, out.getAffectedScope());
	}

	@Test
	public void spi_value_types_should_enforce_contracts_and_helpers()
			throws Exception {
		// TiaUncertaintyScope
		assertEquals(TiaUncertaintyScope.JVM, TiaUncertaintyScope.INVOCATION
				.widenToAtLeast(TiaUncertaintyScope.JVM));
		assertEquals(TiaUncertaintyScope.TEST_RUN, TiaUncertaintyScope.TEST_RUN
				.widenToAtLeast(TiaUncertaintyScope.JVM));
		try {
			TiaUncertaintyScope.JVM.widenToAtLeast(null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
		}

		// TiaClassLayoutProvenance
		final TiaClassLayoutProvenance p1 = TiaClassLayoutProvenance
				.of(TiaEntryProbePolicy.NONE, 3, 1, "abcd");
		final TiaClassLayoutProvenance p2 = TiaClassLayoutProvenance
				.of(TiaEntryProbePolicy.NONE, 3, 1, "abcd");
		final TiaClassLayoutProvenance u1 = TiaClassLayoutProvenance
				.unavailable(3);
		final TiaClassLayoutProvenance u2 = TiaClassLayoutProvenance
				.unavailable(3);
		assertEquals(p1, p1);
		assertEquals(p1, p2);
		assertEquals(p1.hashCode(), p2.hashCode());
		assertEquals(u1, u2);
		assertEquals(u1.hashCode(), u2.hashCode());
		assertNotEquals(p1, u1);
		assertFalse(p1.equals("x"));
		assertFalse(p1.equals(TiaClassLayoutProvenance
				.of(TiaEntryProbePolicy.NONE, 4, 1, "abcd")));
		assertFalse(p1.equals(TiaClassLayoutProvenance
				.of(TiaEntryProbePolicy.NONE, 3, 2, "abcd")));
		assertFalse(p1.equals(TiaClassLayoutProvenance
				.of(TiaEntryProbePolicy.SELECTIVE, 3, 1, "abcd")));
		assertFalse(p1.equals(TiaClassLayoutProvenance
				.of(TiaEntryProbePolicy.NONE, 3, 1, "efgh")));
		assertTrue(p1.toString().contains("v1:abcd"));
		assertTrue(u1.toString().contains("<unavailable>"));
		assertThrowsNpe(new Runnable() {
			public void run() {
				TiaClassLayoutProvenance.of(null, 1, 1, "a");
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE, -1, 1,
						"a");
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE, 1, 0,
						"a");
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE, 1, 1,
						null);
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				TiaClassLayoutProvenance.of(TiaEntryProbePolicy.NONE, 1, 1,
						"   ");
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				TiaClassLayoutProvenance.unavailable(-1);
			}
		});

		// TiaClassHits
		final boolean[] src = new boolean[] { true, false };
		final TiaClassHits hits = new TiaClassHits(10L, "A", src, p1);
		src[0] = false;
		assertTrue(hits.isProbeHit(0));
		assertTrue(hits.toString().contains("classId=10"));
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaClassHits(1L, null, src, p1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaClassHits(1L, "A", null, p1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaClassHits(1L, "A", src, null);
			}
		});

		// TiaCollectionRequest
		final TiaCollectionRequest defaultReq = TiaCollectionRequest.builder()
				.build();
		assertFalse(defaultReq.isQuiescent());
		assertEquals(TiaUncertaintyScope.JVM, defaultReq.getScope());
		assertTrue(defaultReq.toString().contains("JVM"));
		assertThrowsNpe(new Runnable() {
			public void run() {
				TiaCollectionRequest.quiescent(null);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				TiaCollectionRequest.builder().scope(null);
			}
		});

		// TiaEvidenceMetadata
		final TiaEvidenceMetadata meta = new TiaEvidenceMetadata(1L, "s", "j",
				null, null, null, 10L, 20L, TiaUncertaintyScope.JVM, true, true,
				0, "v", "c", TiaEntryProbePolicy.NONE, 1);
		assertTrue(meta.toString().contains("snapshotId=1"));
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, null, "j", null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, 0, "v", "c",
						TiaEntryProbePolicy.NONE, 1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", null, null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, 0, "v", "c",
						TiaEntryProbePolicy.NONE, 1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", "j", null, null, null, 0L, 0L,
						null, true, true, 0, "v", "c", TiaEntryProbePolicy.NONE,
						1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", "j", null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, 0, null, "c",
						TiaEntryProbePolicy.NONE, 1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", "j", null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, 0, "v", null,
						TiaEntryProbePolicy.NONE, 1);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", "j", null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, 0, "v", "c", null,
						1);
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", "j", null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, -1, "v", "c",
						TiaEntryProbePolicy.NONE, 1);
			}
		});
		assertThrowsIae(new Runnable() {
			public void run() {
				new TiaEvidenceMetadata(1L, "s", "j", null, null, null, 0L, 0L,
						TiaUncertaintyScope.JVM, true, true, 0, "v", "c",
						TiaEntryProbePolicy.NONE, 0);
			}
		});

		// TiaEvidenceSnapshot
		final TiaEvidenceSnapshot snap = new TiaEvidenceSnapshot(meta,
				Collections.singletonList(hits));
		assertEquals(1, snap.getHitClassCount());
		assertTrue(snap.toString().contains("snapshotId=1"));
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceSnapshot(null,
						Collections.<TiaClassHits> emptyList());
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceSnapshot(meta, null);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaEvidenceSnapshot(meta,
						Collections.<TiaClassHits> singletonList(null));
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				snap.accept(null);
			}
		});

		// TiaCollectionOutcome
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaCollectionOutcome(null, TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.COMPLETE, null, snap, meta,
						null);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaCollectionOutcome(TiaCollectionStatus.COMPLETE, null,
						TiaEvidenceCompleteness.COMPLETE, null, snap, meta,
						null);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaCollectionOutcome(TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED, null, null, snap, meta,
						null);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				new TiaCollectionOutcome(TiaCollectionStatus.COMPLETE,
						TiaDeliveryOutcome.DELIVERED,
						TiaEvidenceCompleteness.COMPLETE, null, snap, null,
						null);
			}
		});

		// ITiaAgent argument validation
		Agent.getInstance(baseOptions("arg-val", false));
		final ITiaAgent agent = TiaRT.getAgent();
		assertThrowsNpe(new Runnable() {
			public void run() {
				agent.collectHitsAndReset(null, new RecordingListener(false));
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				agent.collectHitsAndReset(
						TiaCollectionRequest.quiescent(TiaUncertaintyScope.JVM),
						null);
			}
		});
		assertThrowsNpe(new Runnable() {
			public void run() {
				agent.captureHitsAndReset(null);
			}
		});
	}

	private static AgentOptions baseOptions(final String sessionId,
			final boolean entryProbes) {
		final AgentOptions options = new AgentOptions();
		options.setOutput(OutputMode.none);
		options.setDumpOnExit(false);
		options.setJmx(false);
		options.setSessionId(sessionId);
		options.setEntryProbes(entryProbes);
		return options;
	}

	private static TiaClassHits findById(final List<TiaClassHits> list,
			final long classId) {
		for (final TiaClassHits h : list) {
			if (h.getClassId() == classId) {
				return h;
			}
		}
		return null;
	}

	private static void assertThrowsNpe(final Runnable r) {
		try {
			r.run();
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
		}
	}

	private static void assertThrowsIae(final Runnable r) {
		try {
			r.run();
			fail("IllegalArgumentException expected");
		} catch (final IllegalArgumentException expected) {
		}
	}

	private static final class RecordingListener
			implements ITiaEvidenceListener {

		private final boolean mutateReceivedArrays;
		final List<TiaEvidenceMetadata> starts = new ArrayList<TiaEvidenceMetadata>();
		final List<TiaEvidenceMetadata> ends = new ArrayList<TiaEvidenceMetadata>();
		final List<TiaClassHits> records = new ArrayList<TiaClassHits>();

		RecordingListener(final boolean mutateReceivedArrays) {
			this.mutateReceivedArrays = mutateReceivedArrays;
		}

		public void onCollectionStart(final TiaEvidenceMetadata metadata) {
			starts.add(metadata);
		}

		public void onClassHits(final long classId, final String className,
				final boolean[] probes,
				final TiaClassLayoutProvenance layoutProvenance) {
			records.add(new TiaClassHits(classId, className, probes,
					layoutProvenance));
			if (mutateReceivedArrays) {
				Arrays.fill(probes, false);
			}
		}

		public void onCollectionEnd(final TiaEvidenceMetadata metadata) {
			ends.add(metadata);
		}

	}

}
