/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Marc R. Hoffmann - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.core.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.internal.instr.InstrSupport;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Container for runtime execution and meta data. All access to the runtime data
 * is thread safe.
 */
public class RuntimeData {

	private static final ProbeLayoutInfo AMBIGUOUS_LAYOUT = new ProbeLayoutInfo(
			0L, "", 0, 0, EntryProbePolicy.NONE,
			ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION, "");

	/** store for execution data */
	protected final ExecutionDataStore store;

	private final Map<Long, ExecutionDataSnapshot> pendingSnapshots = new ConcurrentHashMap<Long, ExecutionDataSnapshot>();

	private final ConcurrentMap<Long, ProbeLayoutInfo> probeLayouts = new ConcurrentHashMap<Long, ProbeLayoutInfo>();

	private long startTimeStamp;

	private long snapshotSequence;

	private boolean cleanInterval = true;

	private volatile String sessionId;

	/**
	 * Creates a new runtime.
	 */
	public RuntimeData() {
		store = new ExecutionDataStore();
		sessionId = "<none>";
		startTimeStamp = System.currentTimeMillis();
	}

	/**
	 * Sets a session identifier for this runtime. The identifier is used when
	 * execution data is collected. If no identifier is explicitly set an
	 * identifier is generated from the host name and a random number. This
	 * method can be called at any time.
	 *
	 * @see #collect(IExecutionDataVisitor, ISessionInfoVisitor, boolean)
	 * @param id
	 *            new session identifier
	 */
	public void setSessionId(final String id) {
		sessionId = id;
	}

	/**
	 * Get the current a session identifier for this runtime.
	 *
	 * @see #setSessionId(String)
	 * @return current session identifier
	 */
	public String getSessionId() {
		return sessionId;
	}

	/**
	 * Collects the current execution data and writes it to the given
	 * {@link IExecutionDataVisitor} object.
	 *
	 * @param executionDataVisitor
	 *            handler to write coverage data to
	 * @param sessionInfoVisitor
	 *            handler to write session information to
	 * @param reset
	 *            if <code>true</code> the current coverage information is also
	 *            cleared
	 */
	public final void collect(final IExecutionDataVisitor executionDataVisitor,
			final ISessionInfoVisitor sessionInfoVisitor, final boolean reset) {
		synchronized (store) {
			final SessionInfo info = new SessionInfo(sessionId, startTimeStamp,
					System.currentTimeMillis());
			sessionInfoVisitor.visitSessionInfo(info);
			store.accept(executionDataVisitor);
			if (reset) {
				reset();
			}
		}
	}

	/**
	 * Collects independent snapshots of all classes with recorded probe hits,
	 * resets their live probe arrays in place in a single pass, and delivers
	 * session information and hit snapshots to the given visitors outside the
	 * store lock. Classes without hits are skipped without clearing their probe
	 * arrays.
	 *
	 * <p>
	 * If a visitor throws before delivery finishes, the captured snapshot
	 * remains retained in {@link #getPendingSnapshots()} so hits cleared from
	 * the live arrays are not lost.
	 * </p>
	 *
	 * @param executionDataVisitor
	 *            handler to receive copied hit-bearing execution data snapshots
	 * @param sessionInfoVisitor
	 *            handler to receive session information captured with the
	 *            snapshot
	 */
	public final void collectHitsAndReset(
			final IExecutionDataVisitor executionDataVisitor,
			final ISessionInfoVisitor sessionInfoVisitor) {
		if (executionDataVisitor == null) {
			throw new NullPointerException("executionDataVisitor");
		}
		if (sessionInfoVisitor == null) {
			throw new NullPointerException("sessionInfoVisitor");
		}
		final ExecutionDataSnapshot snapshot = captureHitsAndReset(false);
		snapshot.accept(executionDataVisitor, sessionInfoVisitor);
		acknowledgeDelivery(snapshot.getId());
	}

	/**
	 * Collects independent snapshots of all classes with recorded probe hits,
	 * resets their live probe arrays in place in a single pass, delivers them
	 * outside the store lock, and returns the resolved
	 * {@link CollectionOutcome} defaulting the collection scope to
	 * {@link UncertaintyScope#JVM}.
	 *
	 * @param executionDataVisitor
	 *            handler to receive copied hit-bearing execution data snapshots
	 * @param sessionInfoVisitor
	 *            handler to receive session information captured with the
	 *            snapshot
	 * @param quiescent
	 *            <code>true</code> if the caller established a quiescent
	 *            boundary where all writers stopped, their writes were visible,
	 *            and they remained stopped through reset
	 * @return resolved collection and delivery outcome
	 */
	public final CollectionOutcome collectHitsAndReset(
			final IExecutionDataVisitor executionDataVisitor,
			final ISessionInfoVisitor sessionInfoVisitor,
			final boolean quiescent) {
		return collectHitsAndReset(executionDataVisitor, sessionInfoVisitor,
				quiescent, UncertaintyScope.JVM);
	}

	/**
	 * Collects independent snapshots of all classes with recorded probe hits,
	 * resets their live probe arrays in place in a single pass, delivers them
	 * outside the store lock, and returns the resolved
	 * {@link CollectionOutcome}.
	 *
	 * <p>
	 * If a visitor throws a {@link RuntimeException} after the live arrays were
	 * cleared, delivery failure is recorded as
	 * {@link DeliveryOutcome#FAILED_UNCERTAIN} with
	 * {@link EvidenceCompleteness#UNKNOWN} and the captured snapshot remains
	 * accessible on the returned outcome. If an {@link Error} is thrown, the
	 * snapshot stays pending in {@link #getPendingSnapshots()} and the error
	 * propagates.
	 * </p>
	 *
	 * @param executionDataVisitor
	 *            handler to receive copied hit-bearing execution data snapshots
	 * @param sessionInfoVisitor
	 *            handler to receive session information captured with the
	 *            snapshot
	 * @param quiescent
	 *            <code>true</code> if the caller established a quiescent
	 *            boundary where all writers stopped, their writes were visible,
	 *            and they remained stopped through reset
	 * @param scope
	 *            collection scope declared by the caller
	 * @return resolved collection and delivery outcome
	 */
	public final CollectionOutcome collectHitsAndReset(
			final IExecutionDataVisitor executionDataVisitor,
			final ISessionInfoVisitor sessionInfoVisitor,
			final boolean quiescent, final UncertaintyScope scope) {
		if (executionDataVisitor == null) {
			throw new NullPointerException("executionDataVisitor");
		}
		if (sessionInfoVisitor == null) {
			throw new NullPointerException("sessionInfoVisitor");
		}
		if (scope == null) {
			throw new NullPointerException("scope");
		}
		final ExecutionDataSnapshot snapshot = captureHitsAndReset(quiescent,
				scope);
		try {
			snapshot.accept(executionDataVisitor, sessionInfoVisitor);
		} catch (final RuntimeException e) {
			return recordUncertainDelivery(snapshot.getId(), e);
		}
		return acknowledgeDelivery(snapshot.getId());
	}

	/**
	 * Captures an independent snapshot of all classes with recorded probe hits
	 * and resets their live probe arrays in place in a single pass, defaulting
	 * the collection scope to {@link UncertaintyScope#JVM}. The snapshot stays
	 * retained in this runtime until resolved via
	 * {@link #acknowledgeDelivery(long)},
	 * {@link #recordKnownLoss(long, Throwable)}, or
	 * {@link #recordUncertainDelivery(long, Throwable)}.
	 *
	 * @param quiescent
	 *            <code>true</code> if the caller established a quiescent
	 *            boundary where all writers stopped, their writes were visible,
	 *            and they remained stopped through reset
	 * @return retained execution data snapshot
	 */
	public final ExecutionDataSnapshot captureHitsAndReset(
			final boolean quiescent) {
		return captureHitsAndReset(quiescent, UncertaintyScope.JVM);
	}

	/**
	 * Captures an independent snapshot of all classes with recorded probe hits
	 * and resets their live probe arrays in place in a single pass. The
	 * snapshot stays retained in this runtime until delivery succeeds or a
	 * failure is explicitly recorded.
	 *
	 * @param quiescent
	 *            <code>true</code> if the caller established a quiescent
	 *            boundary where all writers stopped, their writes were visible,
	 *            and they remained stopped through reset
	 * @param scope
	 *            collection scope declared by the caller
	 * @return retained execution data snapshot
	 */
	public final ExecutionDataSnapshot captureHitsAndReset(
			final boolean quiescent, final UncertaintyScope scope) {
		if (scope == null) {
			throw new NullPointerException("scope");
		}
		final ExecutionDataSnapshot snapshot;
		synchronized (store) {
			final long dumpTimeStamp = System.currentTimeMillis();
			final SessionInfo info = new SessionInfo(sessionId, startTimeStamp,
					dumpTimeStamp);
			final List<ExecutionData> entries = collectStoreHitsAndReset();
			startTimeStamp = dumpTimeStamp;
			final boolean fromCleanInterval = cleanInterval;
			cleanInterval = quiescent;
			final long id = ++snapshotSequence;
			snapshot = new ExecutionDataSnapshot(id, info, entries, quiescent,
					fromCleanInterval, scope);
			pendingSnapshots.put(Long.valueOf(id), snapshot);
		}
		return snapshot;
	}

	/**
	 * Returns an unmodifiable snapshot of all captured snapshots that have not
	 * yet been acknowledged or recorded as failed.
	 *
	 * @return unmodifiable collection of pending snapshots
	 */
	public final Collection<ExecutionDataSnapshot> getPendingSnapshots() {
		return Collections
				.unmodifiableList(new ArrayList<ExecutionDataSnapshot>(
						pendingSnapshots.values()));
	}

	/**
	 * Returns the retained pending snapshot for the given identifier, or
	 * <code>null</code> if it has already been resolved or does not exist.
	 *
	 * @param snapshotId
	 *            snapshot identifier
	 * @return pending snapshot or <code>null</code>
	 */
	public final ExecutionDataSnapshot getPendingSnapshot(
			final long snapshotId) {
		return pendingSnapshots.get(Long.valueOf(snapshotId));
	}

	/**
	 * Marks delivery of a pending snapshot as acknowledged, releasing it from
	 * pending retention and returning its {@link CollectionOutcome}.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @return collection outcome with {@link DeliveryOutcome#DELIVERED}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	public final CollectionOutcome acknowledgeDelivery(final long snapshotId) {
		return CollectionOutcome.delivered(removePendingSnapshot(snapshotId));
	}

	/**
	 * Records a known delivery loss for a pending snapshot, releasing it from
	 * pending retention and returning an
	 * {@link EvidenceCompleteness#INCOMPLETE} outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @return collection outcome with {@link DeliveryOutcome#FAILED_KNOWN_LOSS}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	public final CollectionOutcome recordKnownLoss(final long snapshotId) {
		return recordKnownLoss(snapshotId, null);
	}

	/**
	 * Records a known delivery loss for a pending snapshot, releasing it from
	 * pending retention and returning an
	 * {@link EvidenceCompleteness#INCOMPLETE} outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @param cause
	 *            optional failure cause
	 * @return collection outcome with {@link DeliveryOutcome#FAILED_KNOWN_LOSS}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	public final CollectionOutcome recordKnownLoss(final long snapshotId,
			final Throwable cause) {
		return CollectionOutcome.knownLoss(removePendingSnapshot(snapshotId),
				cause);
	}

	/**
	 * Records an uncertain delivery failure for a pending snapshot, releasing
	 * it from pending retention and returning an
	 * {@link EvidenceCompleteness#UNKNOWN} outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @return collection outcome with {@link DeliveryOutcome#FAILED_UNCERTAIN}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	public final CollectionOutcome recordUncertainDelivery(
			final long snapshotId) {
		return recordUncertainDelivery(snapshotId, null);
	}

	/**
	 * Records an uncertain delivery failure for a pending snapshot, releasing
	 * it from pending retention and returning an
	 * {@link EvidenceCompleteness#UNKNOWN} outcome.
	 *
	 * @param snapshotId
	 *            identifier of a pending snapshot
	 * @param cause
	 *            optional failure cause
	 * @return collection outcome with {@link DeliveryOutcome#FAILED_UNCERTAIN}
	 * @throws IllegalStateException
	 *             if no pending snapshot exists for the given identifier
	 */
	public final CollectionOutcome recordUncertainDelivery(
			final long snapshotId, final Throwable cause) {
		return CollectionOutcome
				.uncertainDelivery(removePendingSnapshot(snapshotId), cause);
	}

	List<ExecutionData> collectStoreHitsAndReset() {
		return store.collectHitsAndReset();
	}

	private ExecutionDataSnapshot removePendingSnapshot(final long snapshotId) {
		final ExecutionDataSnapshot snapshot = pendingSnapshots
				.remove(Long.valueOf(snapshotId));
		if (snapshot == null) {
			throw new IllegalStateException(
					"Snapshot is not pending: " + snapshotId);
		}
		return snapshot;
	}

	/**
	 * Records probe layout provenance computed while instrumenting a class. If
	 * a conflicting layout is recorded for the same class identifier, the
	 * identifier is marked ambiguous so {@link #getProbeLayout(long)} returns
	 * <code>null</code> rather than mismatched provenance.
	 *
	 * @param layout
	 *            computed probe layout metadata
	 */
	public final void recordProbeLayout(final ProbeLayoutInfo layout) {
		if (layout == null) {
			throw new NullPointerException("layout");
		}
		final Long key = Long.valueOf(layout.getClassId());
		final ProbeLayoutInfo existing = probeLayouts.putIfAbsent(key, layout);
		if (existing != null && existing != AMBIGUOUS_LAYOUT
				&& !existing.equals(layout)) {
			probeLayouts.put(key, AMBIGUOUS_LAYOUT);
		}
	}

	/**
	 * Returns the recorded probe layout provenance for the given class
	 * identifier, or <code>null</code> if unavailable or ambiguous.
	 *
	 * @param classId
	 *            class identifier
	 * @return recorded probe layout provenance, or <code>null</code>
	 */
	public final ProbeLayoutInfo getProbeLayout(final long classId) {
		final ProbeLayoutInfo layout = probeLayouts.get(Long.valueOf(classId));
		return layout == AMBIGUOUS_LAYOUT ? null : layout;
	}

	/**
	 * Resets all coverage information.
	 */
	public final void reset() {
		synchronized (store) {
			store.reset();
			startTimeStamp = System.currentTimeMillis();
		}
	}

	/**
	 * Returns the coverage data for the class with the given identifier. If
	 * there is no data available under the given id a new entry is created.
	 * This is a synchronized access to the underlying store.
	 *
	 * @param id
	 *            class identifier
	 * @param name
	 *            VM name of the class
	 * @param probecount
	 *            probe data length
	 * @return execution data
	 */
	public ExecutionData getExecutionData(final Long id, final String name,
			final int probecount) {
		synchronized (store) {
			return store.get(id, name, probecount);
		}
	}

	/**
	 * Retrieves the execution probe array for a given class. The passed
	 * {@link Object} array instance is used for parameters and the return value
	 * as follows. Call parameters:
	 *
	 * <ul>
	 * <li>args[0]: class id ({@link Long})
	 * <li>args[1]: vm class name ({@link String})
	 * <li>args[2]: probe count ({@link Integer})
	 * </ul>
	 *
	 * Return value:
	 *
	 * <ul>
	 * <li>args[0]: probe array (<code>boolean[]</code>)
	 * </ul>
	 *
	 * @param args
	 *            parameter array of length 3
	 */
	public void getProbes(final Object[] args) {
		final Long classid = (Long) args[0];
		final String name = (String) args[1];
		final int probecount = ((Integer) args[2]).intValue();
		args[0] = getExecutionData(classid, name, probecount).getProbes();
	}

	/**
	 * In violation of the regular semantic of {@link Object#equals(Object)}
	 * this implementation is used as the interface to the execution data store.
	 *
	 * @param args
	 *            the arguments as an {@link Object} array
	 * @return has no meaning
	 */
	@Override
	public boolean equals(final Object args) {
		if (args instanceof Object[]) {
			getProbes((Object[]) args);
		}
		return super.equals(args);
	}

	/**
	 * Generates code that creates the argument array for the
	 * {@link #getProbes(Object[])} method. The array instance is left on the
	 * operand stack. The generated code requires a stack size of 5.
	 *
	 * @param classid
	 *            class identifier
	 * @param classname
	 *            VM class name
	 * @param probecount
	 *            probe count for this class
	 * @param mv
	 *            visitor to emit generated code
	 */
	public static void generateArgumentArray(final long classid,
			final String classname, final int probecount,
			final MethodVisitor mv) {
		mv.visitInsn(Opcodes.ICONST_3);
		mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");

		// Class Id:
		mv.visitInsn(Opcodes.DUP);
		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitLdcInsn(Long.valueOf(classid));
		mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Long", "valueOf",
				"(J)Ljava/lang/Long;", false);
		mv.visitInsn(Opcodes.AASTORE);

		// Class Name:
		mv.visitInsn(Opcodes.DUP);
		mv.visitInsn(Opcodes.ICONST_1);
		mv.visitLdcInsn(classname);
		mv.visitInsn(Opcodes.AASTORE);

		// Probe Count:
		mv.visitInsn(Opcodes.DUP);
		mv.visitInsn(Opcodes.ICONST_2);
		InstrSupport.push(mv, probecount);
		mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf",
				"(I)Ljava/lang/Integer;", false);
		mv.visitInsn(Opcodes.AASTORE);
	}

	/**
	 * Generates the code that calls a {@link RuntimeData} instance through the
	 * JRE API method {@link Object#equals(Object)}. The code pops a
	 * {@link Object} instance from the stack and pushes the probe array of type
	 * <code>boolean[]</code> on the operand stack. The generated code requires
	 * a stack size of 6.
	 *
	 * @param classid
	 *            class identifier
	 * @param classname
	 *            VM class name
	 * @param probecount
	 *            probe count for this class
	 * @param mv
	 *            visitor to emit generated code
	 */
	public static void generateAccessCall(final long classid,
			final String classname, final int probecount,
			final MethodVisitor mv) {
		// stack[0]: Ljava/lang/Object;

		generateArgumentArray(classid, classname, probecount, mv);

		// stack[1]: [Ljava/lang/Object;
		// stack[0]: Ljava/lang/Object;

		mv.visitInsn(Opcodes.DUP_X1);

		// stack[2]: [Ljava/lang/Object;
		// stack[1]: Ljava/lang/Object;
		// stack[0]: [Ljava/lang/Object;

		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "equals",
				"(Ljava/lang/Object;)Z", false);
		mv.visitInsn(Opcodes.POP);

		// stack[0]: [Ljava/lang/Object;

		mv.visitInsn(Opcodes.ICONST_0);
		mv.visitInsn(Opcodes.AALOAD);

		// stack[0]: [Z

		mv.visitTypeInsn(Opcodes.CHECKCAST, InstrSupport.DATAFIELD_DESC);
	}

}
