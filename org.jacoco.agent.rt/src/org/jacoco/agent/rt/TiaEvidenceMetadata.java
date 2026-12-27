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

/**
 * Immutable evidence provenance, identity, scope, and instrumentation layout
 * metadata captured for a TIA collection.
 */
public final class TiaEvidenceMetadata {

	private final long snapshotId;

	private final String sessionId;

	private final String jvmId;

	private final String testRunId;

	private final String invocationId;

	private final String attemptId;

	private final long startTimeStamp;

	private final long dumpTimeStamp;

	private final TiaUncertaintyScope scope;

	private final boolean quiescent;

	private final boolean fromCleanInterval;

	private final int hitClassCount;

	private final String jacocoVersion;

	private final String jacocoCommitId;

	private final TiaEntryProbePolicy entryProbePolicy;

	private final int layoutFingerprintVersion;

	/**
	 * Creates an immutable evidence metadata record.
	 *
	 * @param snapshotId
	 *            monotonic snapshot identifier, or <code>-1</code> when
	 *            collection failed before snapshot creation
	 * @param sessionId
	 *            JaCoCo session identifier
	 * @param jvmId
	 *            stable runtime identifier for this agent/JVM instance
	 * @param testRunId
	 *            optional test run identifier
	 * @param invocationId
	 *            optional test invocation identifier
	 * @param attemptId
	 *            optional test attempt identifier
	 * @param startTimeStamp
	 *            recording interval start time in epoch milliseconds
	 * @param dumpTimeStamp
	 *            collection time in epoch milliseconds
	 * @param scope
	 *            declared collection scope
	 * @param quiescent
	 *            <code>true</code> if caller declared a quiescent boundary
	 * @param fromCleanInterval
	 *            <code>true</code> if the prior boundary was quiescent
	 * @param hitClassCount
	 *            number of hit-bearing classes captured
	 * @param jacocoVersion
	 *            JaCoCo version string
	 * @param jacocoCommitId
	 *            JaCoCo commit identifier
	 * @param entryProbePolicy
	 *            active method-entry probe policy on the agent
	 * @param layoutFingerprintVersion
	 *            schema version used for per-class layout fingerprints
	 */
	public TiaEvidenceMetadata(final long snapshotId, final String sessionId,
			final String jvmId, final String testRunId,
			final String invocationId, final String attemptId,
			final long startTimeStamp, final long dumpTimeStamp,
			final TiaUncertaintyScope scope, final boolean quiescent,
			final boolean fromCleanInterval, final int hitClassCount,
			final String jacocoVersion, final String jacocoCommitId,
			final TiaEntryProbePolicy entryProbePolicy,
			final int layoutFingerprintVersion) {
		if (sessionId == null) {
			throw new NullPointerException("sessionId");
		}
		if (jvmId == null) {
			throw new NullPointerException("jvmId");
		}
		if (scope == null) {
			throw new NullPointerException("scope");
		}
		if (jacocoVersion == null) {
			throw new NullPointerException("jacocoVersion");
		}
		if (jacocoCommitId == null) {
			throw new NullPointerException("jacocoCommitId");
		}
		if (entryProbePolicy == null) {
			throw new NullPointerException("entryProbePolicy");
		}
		if (hitClassCount < 0) {
			throw new IllegalArgumentException(
					"hitClassCount must not be negative: " + hitClassCount);
		}
		if (layoutFingerprintVersion <= 0) {
			throw new IllegalArgumentException(
					"layoutFingerprintVersion must be positive: "
							+ layoutFingerprintVersion);
		}
		this.snapshotId = snapshotId;
		this.sessionId = sessionId;
		this.jvmId = jvmId;
		this.testRunId = testRunId;
		this.invocationId = invocationId;
		this.attemptId = attemptId;
		this.startTimeStamp = startTimeStamp;
		this.dumpTimeStamp = dumpTimeStamp;
		this.scope = scope;
		this.quiescent = quiescent;
		this.fromCleanInterval = fromCleanInterval;
		this.hitClassCount = hitClassCount;
		this.jacocoVersion = jacocoVersion;
		this.jacocoCommitId = jacocoCommitId;
		this.entryProbePolicy = entryProbePolicy;
		this.layoutFingerprintVersion = layoutFingerprintVersion;
	}

	/**
	 * Returns the monotonic snapshot identifier assigned by the runtime, or
	 * <code>-1</code> if collection failed before a snapshot was created.
	 *
	 * @return snapshot identifier
	 */
	public long getSnapshotId() {
		return snapshotId;
	}

	/**
	 * Returns the JaCoCo session identifier captured with this collection.
	 *
	 * @return session identifier
	 */
	public String getSessionId() {
		return sessionId;
	}

	/**
	 * Returns the stable identifier for the producing agent/JVM instance.
	 *
	 * @return producing JVM identifier
	 */
	public String getJvmId() {
		return jvmId;
	}

	/**
	 * Returns the optional test run identifier, or <code>null</code>.
	 *
	 * @return test run identifier or <code>null</code>
	 */
	public String getTestRunId() {
		return testRunId;
	}

	/**
	 * Returns the optional test invocation identifier, or <code>null</code>.
	 *
	 * @return invocation identifier or <code>null</code>
	 */
	public String getInvocationId() {
		return invocationId;
	}

	/**
	 * Returns the optional test attempt identifier, or <code>null</code>.
	 *
	 * @return attempt identifier or <code>null</code>
	 */
	public String getAttemptId() {
		return attemptId;
	}

	/**
	 * Returns the start timestamp of the recording interval in epoch
	 * milliseconds.
	 *
	 * @return interval start timestamp
	 */
	public long getStartTimeStamp() {
		return startTimeStamp;
	}

	/**
	 * Returns the collection timestamp in epoch milliseconds.
	 *
	 * @return dump timestamp
	 */
	public long getDumpTimeStamp() {
		return dumpTimeStamp;
	}

	/**
	 * Returns the declared collection scope.
	 *
	 * @return declared collection scope
	 */
	public TiaUncertaintyScope getScope() {
		return scope;
	}

	/**
	 * Returns whether the caller stated that a quiescent boundary was
	 * established.
	 *
	 * @return <code>true</code> if quiescent
	 */
	public boolean isQuiescent() {
		return quiescent;
	}

	/**
	 * Returns whether the recording interval started cleanly after a quiescent
	 * prior boundary.
	 *
	 * @return <code>true</code> if the prior boundary was quiescent
	 */
	public boolean isFromCleanInterval() {
		return fromCleanInterval;
	}

	/**
	 * Returns the number of hit-bearing classes in the snapshot.
	 *
	 * @return hit class count
	 */
	public int getHitClassCount() {
		return hitClassCount;
	}

	/**
	 * Returns the JaCoCo version of the producing agent.
	 *
	 * @return JaCoCo version
	 */
	public String getJacocoVersion() {
		return jacocoVersion;
	}

	/**
	 * Returns the JaCoCo commit identifier of the producing agent.
	 *
	 * @return JaCoCo commit identifier
	 */
	public String getJacocoCommitId() {
		return jacocoCommitId;
	}

	/**
	 * Returns the active method-entry probe policy configured on the agent.
	 *
	 * @return active agent entry-probe policy
	 */
	public TiaEntryProbePolicy getEntryProbePolicy() {
		return entryProbePolicy;
	}

	/**
	 * Returns the schema version used for per-class versioned probe layout
	 * fingerprints produced by this agent.
	 *
	 * @return layout fingerprint schema version
	 */
	public int getLayoutFingerprintVersion() {
		return layoutFingerprintVersion;
	}

	@Override
	public String toString() {
		return String.format(
				"TiaEvidenceMetadata[snapshotId=%d, jvmId=%s, session=%s, scope=%s, quiescent=%s, clean=%s, hitClasses=%d, policy=%s, fpVersion=%d]",
				Long.valueOf(snapshotId), jvmId, sessionId, scope,
				Boolean.valueOf(quiescent), Boolean.valueOf(fromCleanInterval),
				Integer.valueOf(hitClassCount), entryProbePolicy,
				Integer.valueOf(layoutFingerprintVersion));
	}

}
