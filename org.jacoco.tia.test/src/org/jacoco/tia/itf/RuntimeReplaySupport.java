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
package org.jacoco.tia.itf;

import java.lang.reflect.Constructor;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassHits;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceSnapshot;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.runtime.AgentOptions;
import org.jacoco.core.runtime.AgentOptions.OutputMode;
import org.jacoco.core.runtime.RuntimeData;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.EvidenceAttribution;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ProbeEvidence;
import org.jacoco.tia.ProbeHits;
import org.jacoco.tia.ProbeLayoutFingerprint;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ProbeMappingResult;
import org.jacoco.tia.ScopeTarget;
import org.jacoco.tia.TestAttemptOutcome;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Shared runtime fixture, TIA SPI instantiation, and ITF value decoding helpers
 * for runtime model trace replay.
 */
final class RuntimeReplaySupport {

	private RuntimeReplaySupport() {
	}

	/**
	 * Instantiates the real package-private {@code TiaAgent} backed by the
	 * given {@link RuntimeData} and stable JVM identifier without touching the
	 * global {@code Agent} singleton.
	 */
	static ITiaAgent createTiaAgent(final RuntimeData data, final String jvmId,
			final boolean entryProbes) {
		Objects.requireNonNull(data, "data must not be null");
		Objects.requireNonNull(jvmId, "jvmId must not be null");
		final AgentOptions options = new AgentOptions();
		options.setOutput(OutputMode.none);
		options.setDumpOnExit(false);
		options.setJmx(false);
		options.setEntryProbes(entryProbes);
		try {
			final Class<?> tiaAgentClass = Class
					.forName("org.jacoco.agent.rt.internal.TiaAgent");
			final Constructor<?> ctor = tiaAgentClass.getDeclaredConstructor(
					RuntimeData.class, AgentOptions.class, String.class);
			ctor.setAccessible(true);
			return (ITiaAgent) ctor.newInstance(data, options, jvmId);
		} catch (final ReflectiveOperationException e) {
			throw new IllegalStateException(
					"Failed to instantiate TiaAgent for trace replay", e);
		}
	}

	/**
	 * Generates a real JVM class with {@code probeCount} static void methods
	 * named {@code probe1}..{@code probeN}, computes its probe layout without
	 * invoking {@code Instrumenter.instrument} (for PIT compatibility), and
	 * resolves exact {@code probeNumber -> (probeIndex, MethodId)} mappings via
	 * {@link ProbeMappingCache}.
	 */
	static ProbeFixture createProbeFixture(final String vmClassName,
			final int probeCount, final ProbeMappingCache cache) {
		final byte[] classBytes = generateProbeTargetClass(vmClassName,
				probeCount);
		final long classId = CRC64.classId(classBytes);
		final int totalProbes = countProbes(classBytes);
		final ProbeLayoutFingerprint fingerprint = ProbeLayoutFingerprint
				.compute(classBytes, EntryProbePolicy.NONE);
		final ProbeLayoutInfo layoutInfo = new ProbeLayoutInfo(classId,
				vmClassName, totalProbes, 0,
				org.jacoco.core.internal.flow.EntryProbePolicy.NONE,
				fingerprint.version(), fingerprint.value());

		final Map<Integer, Integer> probeNumberToIndex = new LinkedHashMap<>();
		final Map<MethodId, Integer> methodToProbeNumber = new LinkedHashMap<>();
		for (int i = 0; i < totalProbes; i++) {
			final ProbeHits singleHit = new ProbeHits(classId, vmClassName,
					totalProbes, List.of(Integer.valueOf(i)));
			final ProbeMappingResult res = cache.resolve(classBytes,
					FilterPolicy.STANDARD, new ProbeEvidence(singleHit,
							EntryProbePolicy.NONE, fingerprint));
			if (!(res instanceof ProbeMappingResult.Resolved resolved)) {
				throw new IllegalStateException(
						"Failed to resolve probe " + i + " of " + vmClassName);
			}
			for (final MethodId method : resolved.hitMethods()) {
				if (method.name().startsWith("probe")) {
					final int num = Integer.parseInt(
							method.name().substring("probe".length()));
					probeNumberToIndex.put(Integer.valueOf(num),
							Integer.valueOf(i));
					methodToProbeNumber.put(method, Integer.valueOf(num));
				}
			}
		}
		if (probeNumberToIndex.size() != probeCount) {
			throw new IllegalStateException("Expected " + probeCount
					+ " probe methods in " + vmClassName + ", found "
					+ probeNumberToIndex.size());
		}
		return new ProbeFixture(classId, vmClassName, classBytes, totalProbes,
				layoutInfo, Map.copyOf(probeNumberToIndex),
				Map.copyOf(methodToProbeNumber));
	}

	private static byte[] generateProbeTargetClass(final String internalName,
			final int probeCount) {
		final ClassWriter cw = new ClassWriter(
				ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
		cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
				internalName, null, "java/lang/Object", null);
		cw.visitSource("ReplayProbeTarget.java", null);

		for (int p = 1; p <= probeCount; p++) {
			final MethodVisitor mv = cw.visitMethod(
					Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "probe" + p, "()V",
					null, null);
			mv.visitCode();
			final Label lineLabel = new Label();
			mv.visitLabel(lineLabel);
			mv.visitLineNumber(10 * p, lineLabel);
			mv.visitInsn(Opcodes.RETURN);
			mv.visitMaxs(0, 0);
			mv.visitEnd();
		}

		cw.visitEnd();
		return cw.toByteArray();
	}

	private static int countProbes(final byte[] classBytes) {
		final int[] count = new int[1];
		final ClassReader reader = InstrSupport.classReaderFor(classBytes);
		reader.accept(new ClassProbesAdapter(new ClassProbesVisitor() {
			@Override
			public MethodProbesVisitor visitMethod(final int access,
					final String name, final String desc,
					final String signature, final String[] exceptions) {
				return new MethodProbesVisitor() {
				};
			}

			@Override
			public void visitTotalProbeCount(final int total) {
				count[0] = total;
			}
		}, false), 0);
		return count[0];
	}

	/**
	 * Immutable bytecode and probe-index mapping fixture for a synthetic target
	 * class.
	 */
	record ProbeFixture(long classId, String vmClassName, byte[] classBytes,
			int totalProbes, ProbeLayoutInfo layoutInfo,
			Map<Integer, Integer> probeNumberToIndex,
			Map<MethodId, Integer> methodToProbeNumber) {

		int indexOf(final int probeNumber) {
			final Integer idx = probeNumberToIndex
					.get(Integer.valueOf(probeNumber));
			if (idx == null) {
				throw new UnmappedTraceActionException("Unmapped probe number "
						+ probeNumber + " for " + vmClassName);
			}
			return idx.intValue();
		}

		Set<Integer> toProbeNumbers(final Set<MethodId> methods) {
			final Set<Integer> numbers = new LinkedHashSet<>();
			for (final MethodId method : methods) {
				final Integer num = methodToProbeNumber.get(method);
				if (num == null) {
					throw new IllegalStateException(
							"Unexpected method in evidence: " + method);
				}
				numbers.add(num);
			}
			return Set.copyOf(numbers);
		}

		ClassBytesProvider bytesProvider() {
			return name -> vmClassName.equals(name) ? classBytes : null;
		}
	}

	/**
	 * Probe hit tuple {@code (cls, probe)} decoded from collection models.
	 */
	record ModelProbeHit(int cls, int probe) {
	}

	/**
	 * Adapts a real {@link ITiaAgent} so {@code TiaEvidenceCollector} can
	 * deliver a previously captured pending {@link TiaEvidenceSnapshot} at a
	 * later trace step using real {@link ITiaEvidenceListener} delivery and
	 * real snapshot resolution on the underlying {@link ITiaAgent}.
	 */
	static final class PendingSnapshotDeliveryAgent implements ITiaAgent {

		enum Mode {
			DELIVER_OK, FAIL_KNOWN_LOSS, FAIL_UNCERTAIN
		}

		private final ITiaAgent delegate;
		private final long pendingSnapshotId;
		private final Mode mode;

		PendingSnapshotDeliveryAgent(final ITiaAgent delegate,
				final long pendingSnapshotId, final Mode mode) {
			this.delegate = Objects.requireNonNull(delegate, "delegate");
			this.pendingSnapshotId = pendingSnapshotId;
			this.mode = Objects.requireNonNull(mode, "mode");
		}

		@Override
		public String getVersion() {
			return delegate.getVersion();
		}

		@Override
		public String getCommitId() {
			return delegate.getCommitId();
		}

		@Override
		public String getSessionId() {
			return delegate.getSessionId();
		}

		@Override
		public void setSessionId(final String id) {
			delegate.setSessionId(id);
		}

		@Override
		public String getJvmId() {
			return delegate.getJvmId();
		}

		@Override
		public TiaEntryProbePolicy getEntryProbePolicy() {
			return delegate.getEntryProbePolicy();
		}

		@Override
		public TiaCollectionOutcome collectHitsAndReset(
				final TiaCollectionRequest request,
				final ITiaEvidenceListener listener) {
			final TiaEvidenceSnapshot snapshot = delegate
					.getPendingSnapshot(pendingSnapshotId);
			if (snapshot == null) {
				throw new IllegalStateException(
						"Pending snapshot not retained in agent: "
								+ pendingSnapshotId);
			}
			return switch (mode) {
			case DELIVER_OK -> {
				snapshot.accept(listener);
				yield delegate.acknowledgeDelivery(pendingSnapshotId);
			}
			case FAIL_KNOWN_LOSS -> delegate.recordKnownLoss(pendingSnapshotId,
					new IllegalStateException(
							"Simulated known delivery loss from ITF trace"));
			case FAIL_UNCERTAIN -> delegate.recordUncertainDelivery(
					pendingSnapshotId, new IllegalStateException(
							"Simulated uncertain delivery from ITF trace"));
			};
		}

		@Override
		public TiaEvidenceSnapshot captureHitsAndReset(
				final TiaCollectionRequest request) {
			return delegate.captureHitsAndReset(request);
		}

		@Override
		public List<TiaEvidenceSnapshot> getPendingSnapshots() {
			return delegate.getPendingSnapshots();
		}

		@Override
		public TiaEvidenceSnapshot getPendingSnapshot(final long snapshotId) {
			return delegate.getPendingSnapshot(snapshotId);
		}

		@Override
		public TiaCollectionOutcome acknowledgeDelivery(final long snapshotId) {
			return delegate.acknowledgeDelivery(snapshotId);
		}

		@Override
		public TiaCollectionOutcome recordKnownLoss(final long snapshotId,
				final Throwable cause) {
			return delegate.recordKnownLoss(snapshotId, cause);
		}

		@Override
		public TiaCollectionOutcome recordUncertainDelivery(
				final long snapshotId, final Throwable cause) {
			return delegate.recordUncertainDelivery(snapshotId, cause);
		}
	}

	// =========================================================================
	// ITF Decoding Helpers
	// =========================================================================

	static String variantTag(final ItfValue value, final String context) {
		if (!(value instanceof final ItfValue.RecordVal rec)
				|| !rec.hasField("tag")) {
			throw new UnmappedTraceActionException(
					"Expected Quint sum-type record with 'tag' in " + context
							+ ", found " + value);
		}
		return rec.field("tag").asString();
	}

	static ItfValue variantValue(final ItfValue value, final String context) {
		if (!(value instanceof final ItfValue.RecordVal rec)
				|| !rec.hasField("value")) {
			throw new UnmappedTraceActionException(
					"Expected Quint sum-type record with 'value' in " + context
							+ ", found " + value);
		}
		return rec.field("value");
	}

	static Set<Integer> decodeIntSet(final ItfValue value) {
		final Set<Integer> out = new LinkedHashSet<>();
		for (final ItfValue elem : value.asSet()) {
			out.add(Integer.valueOf(elem.asInt()));
		}
		return Set.copyOf(out);
	}

	static Set<ModelProbeHit> decodeProbeHitSet(final ItfValue value) {
		final Set<ModelProbeHit> out = new LinkedHashSet<>();
		for (final ItfValue elem : value.asSet()) {
			final ItfValue.RecordVal rec = elem.asRecord();
			out.add(new ModelProbeHit(rec.field("cls").asInt(),
					rec.field("probe").asInt()));
		}
		return Set.copyOf(out);
	}

	static TiaEvidenceCompleteness decodeCompleteness(final ItfValue value,
			final String context) {
		final String tag = variantTag(value, context);
		return switch (tag) {
		case "Complete" -> TiaEvidenceCompleteness.COMPLETE;
		case "Incomplete" -> TiaEvidenceCompleteness.INCOMPLETE;
		case "Unknown" -> TiaEvidenceCompleteness.UNKNOWN;
		default -> throw new UnmappedTraceActionException(
				"Unmapped Completeness tag '" + tag + "' in " + context);
		};
	}

	static TiaDeliveryOutcome decodeDeliveryOutcome(final ItfValue value,
			final String context) {
		final String tag = variantTag(value, context);
		return switch (tag) {
		case "DeliveredOk" -> TiaDeliveryOutcome.DELIVERED;
		case "FailedKnownLoss" -> TiaDeliveryOutcome.FAILED_KNOWN_LOSS;
		case "FailedUncertain" -> TiaDeliveryOutcome.FAILED_UNCERTAIN;
		default -> throw new UnmappedTraceActionException(
				"Unmapped DeliveryOutcome tag '" + tag + "' in " + context);
		};
	}

	static ScopeTarget decodeUncertaintyScope(final ItfValue value,
			final String context) {
		final String tag = variantTag(value, context);
		return switch (tag) {
		case "ScopeInvocation" -> ScopeTarget
				.invocation(invocationId(variantValue(value, context).asInt()));
		case "ScopeContainer" -> ScopeTarget
				.container(containerId(variantValue(value, context).asInt()));
		case "ScopeJvm" ->
			ScopeTarget.jvm(jvmId(variantValue(value, context).asInt()));
		case "ScopeRun" -> ScopeTarget.testRun();
		default -> throw new UnmappedTraceActionException(
				"Unmapped UncertaintyScope tag '" + tag + "' in " + context);
		};
	}

	static EvidenceAttribution decodeAttribution(final ItfValue value,
			final String context) {
		final String tag = variantTag(value, context);
		return switch (tag) {
		case "DirectAttribution" -> EvidenceAttribution
				.direct(invocationId(variantValue(value, context).asInt()));
		case "SharedAttribution" -> EvidenceAttribution.sharedContainer(
				containerId(variantValue(value, context).asInt()));
		case "UnresolvedAttribution" -> EvidenceAttribution
				.unresolved(decodeUncertaintyScope(variantValue(value, context),
						context + ".UnresolvedAttribution"));
		default -> throw new UnmappedTraceActionException(
				"Unmapped Attribution tag '" + tag + "' in " + context);
		};
	}

	static TestAttemptOutcome decodeAttemptOutcome(final ItfValue value,
			final String context) {
		final String tag = variantTag(value, context);
		return switch (tag) {
		case "AttemptPassed" -> TestAttemptOutcome.SUCCESSFUL;
		case "AttemptFailed" -> TestAttemptOutcome.FAILED;
		default -> throw new UnmappedTraceActionException(
				"Unmapped terminal AttemptOutcome tag '" + tag + "' in "
						+ context);
		};
	}

	static Set<ModelProbeHit> extractSnapshotHits(
			final TiaEvidenceSnapshot snapshot,
			final Map<Long, Integer> classIdToModelClass,
			final Map<Integer, ProbeFixture> fixtures) {
		final Set<ModelProbeHit> hits = new LinkedHashSet<>();
		for (final TiaClassHits classHits : snapshot.getClassHits()) {
			final Integer modelCls = classIdToModelClass
					.get(Long.valueOf(classHits.getClassId()));
			if (modelCls == null) {
				throw new IllegalStateException(
						"Unexpected classId in snapshot: "
								+ classHits.getClassId());
			}
			final ProbeFixture fixture = fixtures.get(modelCls);
			final boolean[] probes = classHits.getProbes();
			for (final Map.Entry<Integer, Integer> entry : fixture
					.probeNumberToIndex().entrySet()) {
				if (probes[entry.getValue().intValue()]) {
					hits.add(new ModelProbeHit(modelCls.intValue(),
							entry.getKey().intValue()));
				}
			}
		}
		return Set.copyOf(hits);
	}

	static Set<ModelProbeHit> extractLiveHits(
			final Map<Integer, boolean[]> liveArrays,
			final Map<Integer, ProbeFixture> fixtures) {
		final Set<ModelProbeHit> hits = new LinkedHashSet<>();
		for (final Map.Entry<Integer, boolean[]> entry : liveArrays
				.entrySet()) {
			final int cls = entry.getKey().intValue();
			final boolean[] probes = entry.getValue();
			final ProbeFixture fixture = fixtures.get(entry.getKey());
			for (final Map.Entry<Integer, Integer> pEntry : fixture
					.probeNumberToIndex().entrySet()) {
				if (probes[pEntry.getValue().intValue()]) {
					hits.add(
							new ModelProbeHit(cls, pEntry.getKey().intValue()));
				}
			}
		}
		return Set.copyOf(hits);
	}

	static String invocationId(final int inv) {
		return "inv-" + inv;
	}

	static String containerId(final int container) {
		return "container-" + container;
	}

	static String jvmId(final int jvm) {
		return "jvm-" + jvm;
	}

	static String attemptId(final int inv, final int att) {
		return "inv-" + inv + "#att-" + att;
	}

	static Set<String> changedVariables(final ItfState prev,
			final ItfState curr) {
		final Set<String> changed = new LinkedHashSet<>();
		final Set<String> allKeys = new LinkedHashSet<>(prev.values().keySet());
		allKeys.addAll(curr.values().keySet());
		for (final String key : allKeys) {
			final ItfValue pv = prev.values().get(key);
			final ItfValue cv = curr.values().get(key);
			if (!Objects.equals(pv, cv)) {
				changed.add(key);
			}
		}
		return changed;
	}

	static void requireChangedSubset(final Set<String> changed,
			final Set<String> allowed, final int stepIndex,
			final String actionName) {
		for (final String key : changed) {
			if (!allowed.contains(key)) {
				throw new UnmappedTraceActionException(
						"Step " + stepIndex + " matched '" + actionName
								+ "' but also modified unexpected variable '"
								+ key + "' (changed=" + changed + ")");
			}
		}
	}

	static void requireSchemaVars(final ItfTrace trace,
			final Set<String> requiredVars, final String modelName) {
		final Set<String> actual = new LinkedHashSet<>(trace.vars());
		if (!actual.containsAll(requiredVars)) {
			final Set<String> missing = new LinkedHashSet<>(requiredVars);
			missing.removeAll(actual);
			throw new UnmappedTraceActionException(
					"Trace does not match schema for " + modelName
							+ ": missing vars " + missing);
		}
	}

	static <T> Set<T> setDifference(final Set<T> a, final Set<T> b) {
		final Set<T> diff = new LinkedHashSet<>(a);
		diff.removeAll(b);
		return Set.copyOf(diff);
	}

	static <T> T singleElement(final Set<T> set, final String description) {
		if (set.size() != 1) {
			throw new UnmappedTraceActionException("Expected exactly 1 "
					+ description + ", found " + set.size() + ": " + set);
		}
		return set.iterator().next();
	}

}
