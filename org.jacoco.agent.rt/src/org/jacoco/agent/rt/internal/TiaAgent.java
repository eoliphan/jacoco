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
package org.jacoco.agent.rt.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassHits;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.JaCoCo;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.runtime.AbstractRuntime;
import org.jacoco.core.runtime.AgentOptions;
import org.jacoco.core.runtime.CollectionOutcome;
import org.jacoco.core.runtime.DeliveryOutcome;
import org.jacoco.core.runtime.EvidenceCompleteness;
import org.jacoco.core.runtime.ExecutionDataSnapshot;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.core.runtime.UncertaintyScope;

/**
 * Internal implementation of {@link ITiaAgent} backed directly by
 * {@link RuntimeData}'s fused single-pass collection and snapshot retention
 * without {@code .exec} serialization.
 */
final class TiaAgent implements ITiaAgent {

	private final RuntimeData data;

	private final String jvmId;

	private final boolean entryProbesEnabled;

	private final ConcurrentMap<Long, TiaEvidenceSnapshot> pendingSnapshots = new ConcurrentHashMap<Long, TiaEvidenceSnapshot>();

	TiaAgent(final RuntimeData data, final AgentOptions options) {
		this(data, options, "jvm-" + AbstractRuntime.createRandomId() + "-"
				+ AbstractRuntime.createRandomId());
	}

	TiaAgent(final RuntimeData data, final AgentOptions options,
			final String jvmId) {
		this.data = data;
		this.jvmId = jvmId;
		this.entryProbesEnabled = options.getEntryProbes();
	}

	public String getVersion() {
		return JaCoCo.VERSION;
	}

	public String getCommitId() {
		return JaCoCo.COMMITID;
	}

	public String getSessionId() {
		return data.getSessionId();
	}

	public void setSessionId(final String id) {
		data.setSessionId(id);
	}

	public String getJvmId() {
		return jvmId;
	}

	public TiaEntryProbePolicy getEntryProbePolicy() {
		return entryProbesEnabled ? TiaEntryProbePolicy.SELECTIVE
				: TiaEntryProbePolicy.NONE;
	}

	public TiaCollectionOutcome collectHitsAndReset(
			final TiaCollectionRequest request,
			final ITiaEvidenceListener listener) {
		if (request == null) {
			throw new NullPointerException("request");
		}
		if (listener == null) {
			throw new NullPointerException("listener");
		}
		final TiaEvidenceSnapshot snapshot;
		try {
			snapshot = captureHitsAndReset(request);
		} catch (final RuntimeException e) {
			final long now = System.currentTimeMillis();
			final String sessionId = data.getSessionId();
			final TiaEvidenceMetadata metadata = new TiaEvidenceMetadata(-1L,
					sessionId == null ? "<none>" : sessionId, jvmId,
					request.getTestRunId(), request.getInvocationId(),
					request.getAttemptId(), now, now, request.getScope(),
					request.isQuiescent(), false, 0, JaCoCo.VERSION,
					JaCoCo.COMMITID, getEntryProbePolicy(),
					ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION);
			return new TiaCollectionOutcome(TiaCollectionStatus.FAILED,
					TiaDeliveryOutcome.NOT_ATTEMPTED,
					TiaEvidenceCompleteness.UNKNOWN,
					request.getScope().widenToAtLeast(TiaUncertaintyScope.JVM),
					null, metadata, e);
		}
		try {
			snapshot.accept(listener);
		} catch (final RuntimeException e) {
			return recordUncertainDelivery(snapshot.getSnapshotId(), e);
		}
		return acknowledgeDelivery(snapshot.getSnapshotId());
	}

	public TiaEvidenceSnapshot captureHitsAndReset(
			final TiaCollectionRequest request) {
		if (request == null) {
			throw new NullPointerException("request");
		}
		final ExecutionDataSnapshot coreSnapshot = data.captureHitsAndReset(
				request.isQuiescent(), toCoreScope(request.getScope()));
		final TiaEvidenceSnapshot spiSnapshot = wrapSnapshot(coreSnapshot,
				request);
		final Long id = Long.valueOf(coreSnapshot.getId());
		pendingSnapshots.put(id, spiSnapshot);
		if (data.getPendingSnapshot(coreSnapshot.getId()) == null) {
			pendingSnapshots.remove(id);
		}
		return spiSnapshot;
	}

	public List<TiaEvidenceSnapshot> getPendingSnapshots() {
		final List<TiaEvidenceSnapshot> result = new ArrayList<TiaEvidenceSnapshot>();
		for (final ExecutionDataSnapshot coreSnapshot : data
				.getPendingSnapshots()) {
			final TiaEvidenceSnapshot spiSnapshot = pendingSnapshots
					.get(Long.valueOf(coreSnapshot.getId()));
			result.add(spiSnapshot != null ? spiSnapshot
					: wrapSnapshot(coreSnapshot, null));
		}
		return Collections.unmodifiableList(result);
	}

	public TiaEvidenceSnapshot getPendingSnapshot(final long snapshotId) {
		final ExecutionDataSnapshot coreSnapshot = data
				.getPendingSnapshot(snapshotId);
		if (coreSnapshot == null) {
			return null;
		}
		final TiaEvidenceSnapshot spiSnapshot = pendingSnapshots
				.get(Long.valueOf(snapshotId));
		return spiSnapshot != null ? spiSnapshot
				: wrapSnapshot(coreSnapshot, null);
	}

	public TiaCollectionOutcome acknowledgeDelivery(final long snapshotId) {
		final CollectionOutcome coreOutcome = data
				.acknowledgeDelivery(snapshotId);
		return toSpiOutcome(coreOutcome, snapshotId);
	}

	public TiaCollectionOutcome recordKnownLoss(final long snapshotId,
			final Throwable cause) {
		final CollectionOutcome coreOutcome = data.recordKnownLoss(snapshotId,
				cause);
		return toSpiOutcome(coreOutcome, snapshotId);
	}

	public TiaCollectionOutcome recordUncertainDelivery(final long snapshotId,
			final Throwable cause) {
		final CollectionOutcome coreOutcome = data
				.recordUncertainDelivery(snapshotId, cause);
		return toSpiOutcome(coreOutcome, snapshotId);
	}

	private TiaCollectionOutcome toSpiOutcome(
			final CollectionOutcome coreOutcome, final long snapshotId) {
		final TiaEvidenceSnapshot removed = pendingSnapshots
				.remove(Long.valueOf(snapshotId));
		final TiaEvidenceSnapshot spiSnapshot = removed != null ? removed
				: wrapSnapshot(coreOutcome.getSnapshot(), null);
		final TiaCollectionStatus collectionStatus = resolveCollectionStatus(
				coreOutcome.getSnapshot());
		return new TiaCollectionOutcome(collectionStatus,
				toSpiDeliveryOutcome(coreOutcome.getDeliveryOutcome()),
				toSpiCompleteness(coreOutcome.getCompleteness()),
				toSpiScope(coreOutcome.getAffectedScope()), spiSnapshot,
				spiSnapshot.getMetadata(), coreOutcome.getFailure());
	}

	private TiaEvidenceSnapshot wrapSnapshot(
			final ExecutionDataSnapshot coreSnapshot,
			final TiaCollectionRequest request) {
		final SessionInfo session = coreSnapshot.getSessionInfo();
		final List<ExecutionData> entries = coreSnapshot.getExecutionData();
		final TiaEvidenceMetadata metadata = new TiaEvidenceMetadata(
				coreSnapshot.getId(), session.getId(), jvmId,
				request == null ? null : request.getTestRunId(),
				request == null ? null : request.getInvocationId(),
				request == null ? null : request.getAttemptId(),
				session.getStartTimeStamp(), session.getDumpTimeStamp(),
				toSpiScope(coreSnapshot.getScope()), coreSnapshot.isQuiescent(),
				coreSnapshot.isFromCleanInterval(), entries.size(),
				JaCoCo.VERSION, JaCoCo.COMMITID, getEntryProbePolicy(),
				ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION);
		if (entries.isEmpty()) {
			return new TiaEvidenceSnapshot(metadata,
					Collections.<TiaClassHits> emptyList());
		}
		final List<TiaClassHits> hits = new ArrayList<TiaClassHits>(
				entries.size());
		for (final ExecutionData entry : entries) {
			final boolean[] probes = entry.getProbes();
			final TiaClassLayoutProvenance provenance = resolveLayoutProvenance(
					entry.getId(), entry.getName(), probes.length);
			hits.add(new TiaClassHits(entry.getId(), entry.getName(), probes,
					provenance));
		}
		return new TiaEvidenceSnapshot(metadata, hits);
	}

	private TiaClassLayoutProvenance resolveLayoutProvenance(final long classId,
			final String className, final int probeCount) {
		final ProbeLayoutInfo layout = data.getProbeLayout(classId);
		if (layout == null || !layout.getClassName().equals(className)
				|| layout.getTotalProbeCount() != probeCount) {
			return TiaClassLayoutProvenance.unavailable(probeCount);
		}
		return TiaClassLayoutProvenance.of(
				toSpiEntryProbePolicy(layout.getEntryProbePolicy()), probeCount,
				layout.getFingerprintVersion(), layout.getFingerprint());
	}

	private static TiaCollectionStatus resolveCollectionStatus(
			final ExecutionDataSnapshot snapshot) {
		if (!snapshot.isQuiescent()) {
			return TiaCollectionStatus.NON_QUIESCENT;
		}
		if (!snapshot.isFromCleanInterval()) {
			return TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL;
		}
		return TiaCollectionStatus.COMPLETE;
	}

	private static UncertaintyScope toCoreScope(
			final TiaUncertaintyScope scope) {
		switch (scope) {
		case INVOCATION:
			return UncertaintyScope.INVOCATION;
		case CONTAINER:
			return UncertaintyScope.CONTAINER;
		case JVM:
			return UncertaintyScope.JVM;
		case TEST_RUN:
			return UncertaintyScope.TEST_RUN;
		default:
			throw new AssertionError(scope);
		}
	}

	private static TiaUncertaintyScope toSpiScope(
			final UncertaintyScope scope) {
		if (scope == null) {
			return null;
		}
		switch (scope) {
		case INVOCATION:
			return TiaUncertaintyScope.INVOCATION;
		case CONTAINER:
			return TiaUncertaintyScope.CONTAINER;
		case JVM:
			return TiaUncertaintyScope.JVM;
		case TEST_RUN:
			return TiaUncertaintyScope.TEST_RUN;
		default:
			throw new AssertionError(scope);
		}
	}

	private static TiaDeliveryOutcome toSpiDeliveryOutcome(
			final DeliveryOutcome outcome) {
		switch (outcome) {
		case DELIVERED:
			return TiaDeliveryOutcome.DELIVERED;
		case FAILED_KNOWN_LOSS:
			return TiaDeliveryOutcome.FAILED_KNOWN_LOSS;
		case FAILED_UNCERTAIN:
			return TiaDeliveryOutcome.FAILED_UNCERTAIN;
		default:
			throw new AssertionError(outcome);
		}
	}

	private static TiaEvidenceCompleteness toSpiCompleteness(
			final EvidenceCompleteness completeness) {
		switch (completeness) {
		case COMPLETE:
			return TiaEvidenceCompleteness.COMPLETE;
		case INCOMPLETE:
			return TiaEvidenceCompleteness.INCOMPLETE;
		case UNKNOWN:
			return TiaEvidenceCompleteness.UNKNOWN;
		default:
			throw new AssertionError(completeness);
		}
	}

	private static TiaEntryProbePolicy toSpiEntryProbePolicy(
			final EntryProbePolicy policy) {
		switch (policy) {
		case NONE:
			return TiaEntryProbePolicy.NONE;
		case SELECTIVE:
			return TiaEntryProbePolicy.SELECTIVE;
		default:
			throw new AssertionError(policy);
		}
	}

}
