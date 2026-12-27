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
package org.jacoco.tia;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEntryProbePolicy;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaUncertaintyScope;

/**
 * Framework-independent collector connecting {@link ITiaAgent} in-JVM snapshots
 * to {@link ProbeMappingCache} without {@code .exec} serialization.
 *
 * <p>
 * Every hit-bearing class delivered through {@link ITiaEvidenceListener} has
 * its {@link TiaClassLayoutProvenance} verified before any cached mapping is
 * consulted. Missing or mismatched layout provenance, unreadable original class
 * bytes, or unavailable probe mappings are recorded explicitly in
 * {@link AttemptEvidence#unresolvedClasses()} and degrade completeness so an
 * unresolved class never produces a false {@code COMPLETE} result.
 * </p>
 */
public final class TiaEvidenceCollector {

	private static final ITiaEvidenceListener NOOP_LISTENER = new ITiaEvidenceListener() {
		@Override
		public void onCollectionStart(final TiaEvidenceMetadata metadata) {
		}

		@Override
		public void onClassHits(final long classId, final String className,
				final boolean[] probes,
				final TiaClassLayoutProvenance layoutProvenance) {
		}

		@Override
		public void onCollectionEnd(final TiaEvidenceMetadata metadata) {
		}
	};

	private final ProbeMappingCache cache;

	private final ClassBytesProvider classBytesProvider;

	private final FilterPolicy filterPolicy;

	private final Predicate<String> classNameFilter;

	/**
	 * Creates a collector using the given mapping cache, original class-bytes
	 * provider, filter policy, and VM class-name filter.
	 *
	 * @param cache
	 *            probe mapping cache used to resolve hits to methods and lines
	 * @param classBytesProvider
	 *            provider for original uninstrumented class bytes
	 * @param filterPolicy
	 *            coverage filter policy to apply during resolution
	 * @param classNameFilter
	 *            predicate deciding whether a VM class name is in scope for
	 *            resolution
	 */
	public TiaEvidenceCollector(final ProbeMappingCache cache,
			final ClassBytesProvider classBytesProvider,
			final FilterPolicy filterPolicy,
			final Predicate<String> classNameFilter) {
		this.cache = Objects.requireNonNull(cache, "cache must not be null");
		this.classBytesProvider = Objects.requireNonNull(classBytesProvider,
				"classBytesProvider must not be null");
		this.filterPolicy = Objects.requireNonNull(filterPolicy,
				"filterPolicy must not be null");
		this.classNameFilter = Objects.requireNonNull(classNameFilter,
				"classNameFilter must not be null");
	}

	/**
	 * Returns the {@link ProbeMappingCache} backing this collector.
	 *
	 * @return probe mapping cache
	 */
	public ProbeMappingCache cache() {
		return cache;
	}

	/**
	 * Drains accumulated probe hits before a test attempt starts so the
	 * attempt's recording interval begins cleanly.
	 *
	 * @param agent
	 *            active TIA agent SPI
	 * @param testRunId
	 *            enclosing test run identifier
	 * @param quiescent
	 *            {@code true} when no other test attempt is concurrently active
	 * @return resolved drain outcome
	 */
	public TiaCollectionOutcome drainBeforeAttempt(final ITiaAgent agent,
			final String testRunId, final boolean quiescent) {
		Objects.requireNonNull(agent, "agent must not be null");
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		final TiaCollectionRequest request = TiaCollectionRequest.builder()
				.quiescent(quiescent).scope(TiaUncertaintyScope.JVM)
				.testRunId(testRunId).build();
		return Objects.requireNonNull(
				agent.collectHitsAndReset(request, NOOP_LISTENER),
				"agent.collectHitsAndReset returned null");
	}

	/**
	 * Collects and resets live probe hits for a completed test attempt,
	 * validates per-class layout provenance before using cached mappings,
	 * resolves hits via {@link ProbeMappingCache}, and returns an immutable
	 * {@link AttemptEvidence}.
	 *
	 * @param agent
	 *            active TIA agent SPI
	 * @param testRunId
	 *            enclosing test run identifier
	 * @param invocationId
	 *            test invocation identifier shared across retries
	 * @param attemptId
	 *            unique attempt identifier
	 * @param attemptNumber
	 *            one-based attempt sequence number
	 * @param testOutcome
	 *            execution outcome of the test attempt
	 * @param quiescent
	 *            {@code true} when a clean sequential quiescent boundary was
	 *            established for this attempt
	 * @return immutable resolved attempt evidence
	 */
	public AttemptEvidence collectAttempt(final ITiaAgent agent,
			final String testRunId, final String invocationId,
			final String attemptId, final int attemptNumber,
			final TestAttemptOutcome testOutcome, final boolean quiescent) {
		Objects.requireNonNull(agent, "agent must not be null");
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		Objects.requireNonNull(attemptId, "attemptId must not be null");
		Objects.requireNonNull(testOutcome, "testOutcome must not be null");

		final TiaUncertaintyScope requestScope = quiescent
				? TiaUncertaintyScope.INVOCATION
				: TiaUncertaintyScope.JVM;
		final TiaCollectionRequest request = TiaCollectionRequest.builder()
				.quiescent(quiescent).scope(requestScope).testRunId(testRunId)
				.invocationId(invocationId).attemptId(attemptId).build();

		final ResolvedCollection resolved = executeCollection(agent, request,
				requestScope, TiaUncertaintyScope.INVOCATION);

		return new AttemptEvidence(testRunId, invocationId, attemptId,
				attemptNumber, testOutcome, resolved.completeness(),
				resolved.affectedScope(), resolved.outcome(),
				resolved.resolvedByClass(), resolved.unresolvedClasses());
	}

	/**
	 * Collects and resets live probe hits for shared execution evidence (such
	 * as container setup or JVM initialization) under
	 * {@link AttributionKind#SHARED}, kept distinct from unresolved origins
	 * (ADR-0006, ADR-0008).
	 *
	 * @param agent
	 *            active TIA agent SPI
	 * @param testRunId
	 *            enclosing test run identifier
	 * @param observationId
	 *            unique observation identifier within the test run
	 * @param sharedScope
	 *            container, JVM, or test-run scope target for the shared setup
	 * @param quiescent
	 *            {@code true} when a clean quiescent boundary was established
	 * @return immutable shared-setup scoped evidence
	 */
	public ScopedEvidence collectSharedEvidence(final ITiaAgent agent,
			final String testRunId, final String observationId,
			final ScopeTarget sharedScope, final boolean quiescent) {
		Objects.requireNonNull(sharedScope, "sharedScope must not be null");
		return collectScopedEvidence(agent, testRunId, observationId,
				EvidenceAttribution.shared(sharedScope), quiescent);
	}

	/**
	 * Collects and resets live probe hits for late work or spillover outside an
	 * isolated test attempt under {@link AttributionKind#UNRESOLVED} (ADR-0006,
	 * ADR-0008, ADR-0011).
	 *
	 * @param agent
	 *            active TIA agent SPI
	 * @param testRunId
	 *            enclosing test run identifier
	 * @param observationId
	 *            unique observation identifier within the test run
	 * @param uncertaintyScope
	 *            narrowest justified uncertainty scope target
	 * @param quiescent
	 *            {@code true} when a clean quiescent boundary was established
	 * @return immutable unresolved spillover evidence
	 */
	public ScopedEvidence collectSpilloverEvidence(final ITiaAgent agent,
			final String testRunId, final String observationId,
			final ScopeTarget uncertaintyScope, final boolean quiescent) {
		Objects.requireNonNull(uncertaintyScope,
				"uncertaintyScope must not be null");
		return collectScopedEvidence(agent, testRunId, observationId,
				EvidenceAttribution.unresolved(uncertaintyScope), quiescent);
	}

	private ScopedEvidence collectScopedEvidence(final ITiaAgent agent,
			final String testRunId, final String observationId,
			final EvidenceAttribution attribution, final boolean quiescent) {
		Objects.requireNonNull(agent, "agent must not be null");
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		if (testRunId.isBlank()) {
			throw new IllegalArgumentException("testRunId must not be blank");
		}
		Objects.requireNonNull(observationId, "observationId must not be null");
		if (observationId.isBlank()) {
			throw new IllegalArgumentException(
					"observationId must not be blank");
		}

		final TiaUncertaintyScope baseScope = attribution.scope().scope();
		final TiaUncertaintyScope requestScope = quiescent ? baseScope
				: baseScope.widenToAtLeast(TiaUncertaintyScope.JVM);
		final TiaCollectionRequest request = TiaCollectionRequest.builder()
				.quiescent(quiescent).scope(requestScope).testRunId(testRunId)
				.build();

		final ResolvedCollection resolved = executeCollection(agent, request,
				requestScope, baseScope);
		final TiaCollectionOutcome outcome = resolved.outcome();
		final String jvmId = normalizeJvmId(outcome.getMetadata().getJvmId());
		final boolean delivered = outcome.isCollectionSucceeded()
				&& outcome.isDelivered();
		final ScopeTarget affectedTarget = resolved.affectedScope() == null
				? null
				: toScopeTarget(resolved.affectedScope(), attribution.scope(),
						jvmId);

		return new ScopedEvidence(testRunId, observationId, jvmId, attribution,
				delivered, resolved.completeness(), affectedTarget, outcome,
				resolved.resolvedByClass(), resolved.unresolvedClasses());
	}

	private ResolvedCollection executeCollection(final ITiaAgent agent,
			final TiaCollectionRequest request,
			final TiaUncertaintyScope fallbackScope,
			final TiaUncertaintyScope unresolvedClassMinScope) {
		final List<DeliveredClassHits> delivered = new ArrayList<>();

		final TiaCollectionOutcome outcome = Objects.requireNonNull(
				agent.collectHitsAndReset(request, new ITiaEvidenceListener() {
					@Override
					public void onCollectionStart(
							final TiaEvidenceMetadata metadata) {
					}

					@Override
					public void onClassHits(final long classId,
							final String className, final boolean[] probes,
							final TiaClassLayoutProvenance layoutProvenance) {
						if (className != null
								&& !classNameFilter.test(className)) {
							return;
						}
						delivered.add(new DeliveredClassHits(classId, className,
								probes == null ? null : probes.clone(),
								layoutProvenance));
					}

					@Override
					public void onCollectionEnd(
							final TiaEvidenceMetadata metadata) {
					}
				}), "agent.collectHitsAndReset returned null");

		final TiaEvidenceMetadata effectiveMetadata = outcome.getMetadata();
		final Map<ClassIdentity, ClassEvidence> resolvedByClass = new LinkedHashMap<>();
		final List<UnresolvedClassEvidence> unresolvedClasses = new ArrayList<>();

		for (final DeliveredClassHits entry : delivered) {
			resolveDeliveredClass(entry, effectiveMetadata, resolvedByClass,
					unresolvedClasses);
		}

		TiaEvidenceCompleteness completeness = outcome.getCompleteness();
		TiaUncertaintyScope affectedScope = outcome.getAffectedScope();

		if ((!outcome.isCollectionSucceeded() || !outcome.isDelivered())
				&& completeness == TiaEvidenceCompleteness.COMPLETE) {
			completeness = outcome
					.getDeliveryOutcome() == TiaDeliveryOutcome.FAILED_KNOWN_LOSS
							? TiaEvidenceCompleteness.INCOMPLETE
							: TiaEvidenceCompleteness.UNKNOWN;
		}

		if (outcome
				.getCollectionStatus() == TiaCollectionStatus.COMPLETE_UNCLEAN_INTERVAL
				&& completeness == TiaEvidenceCompleteness.COMPLETE) {
			completeness = TiaEvidenceCompleteness.UNKNOWN;
			affectedScope = affectedScope == null ? TiaUncertaintyScope.JVM
					: affectedScope.widenToAtLeast(TiaUncertaintyScope.JVM);
		}

		if (!unresolvedClasses.isEmpty()) {
			completeness = TiaEvidenceCompleteness.INCOMPLETE;
			affectedScope = affectedScope == null ? unresolvedClassMinScope
					: affectedScope.widenToAtLeast(unresolvedClassMinScope);
		}

		if (completeness != TiaEvidenceCompleteness.COMPLETE
				&& affectedScope == null) {
			affectedScope = fallbackScope;
		}
		if (completeness == TiaEvidenceCompleteness.COMPLETE) {
			affectedScope = null;
		}

		return new ResolvedCollection(outcome, resolvedByClass,
				unresolvedClasses, completeness, affectedScope);
	}

	private static ScopeTarget toScopeTarget(final TiaUncertaintyScope scope,
			final ScopeTarget baseTarget, final String jvmId) {
		if (scope.ordinal() <= baseTarget.scope().ordinal()) {
			return baseTarget;
		}
		if (scope == TiaUncertaintyScope.JVM && jvmId != null) {
			return ScopeTarget.jvm(jvmId);
		}
		return ScopeTarget.testRun();
	}

	private static String normalizeJvmId(final String jvmId) {
		return (jvmId == null || jvmId.isBlank()) ? null : jvmId;
	}

	private record ResolvedCollection(TiaCollectionOutcome outcome,
			Map<ClassIdentity, ClassEvidence> resolvedByClass,
			List<UnresolvedClassEvidence> unresolvedClasses,
			TiaEvidenceCompleteness completeness,
			TiaUncertaintyScope affectedScope) {
	}

	private void resolveDeliveredClass(final DeliveredClassHits entry,
			final TiaEvidenceMetadata metadata,
			final Map<ClassIdentity, ClassEvidence> resolvedByClass,
			final List<UnresolvedClassEvidence> unresolvedClasses) {
		final long classId = entry.classId();
		final String className = entry.className();
		final boolean[] probes = entry.probes();
		final TiaClassLayoutProvenance provenance = entry.layoutProvenance();

		if (className == null || className.isBlank()) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className == null ? "<null>" : className,
					UnavailableReason.CLASS_NAME_MISMATCH,
					"Delivered class name was null or blank for class ID "
							+ classId,
					provenance));
			return;
		}

		if (probes == null) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.PROBE_COUNT_MISMATCH,
					"Delivered probe array was null for " + className,
					provenance));
			return;
		}

		// Verify per-class layout provenance BEFORE consulting any cached
		// mapping (ADR-0010, ADR-0014).
		if (provenance == null || !provenance.hasFingerprint()) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.MISSING_LAYOUT_FINGERPRINT,
					"Class layout provenance is missing a versioned fingerprint for "
							+ className,
					provenance));
			return;
		}

		final EntryProbePolicy entryProbePolicy = toEntryProbePolicy(
				provenance.getEntryProbePolicy());
		if (entryProbePolicy == null) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.MISSING_LAYOUT_FINGERPRINT,
					"Class layout provenance has unknown entry probe policy ("
							+ provenance.getEntryProbePolicy() + ") for "
							+ className,
					provenance));
			return;
		}

		if (provenance.getProbeCount() != probes.length) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.PROBE_COUNT_MISMATCH,
					"Layout provenance probe count "
							+ provenance.getProbeCount()
							+ " does not match delivered probe array length "
							+ probes.length + " for " + className,
					provenance));
			return;
		}

		if (provenance
				.getFingerprintVersion() != ProbeLayoutFingerprint.CURRENT_VERSION) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
					"Unsupported layout fingerprint version "
							+ provenance.getFingerprintVersion() + " (expected "
							+ ProbeLayoutFingerprint.CURRENT_VERSION + ") for "
							+ className,
					provenance));
			return;
		}

		if (metadata != null && provenance.getFingerprintVersion() != metadata
				.getLayoutFingerprintVersion()) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.LAYOUT_FINGERPRINT_MISMATCH,
					"Class layout fingerprint version "
							+ provenance.getFingerprintVersion()
							+ " does not match collection metadata version "
							+ metadata.getLayoutFingerprintVersion() + " for "
							+ className,
					provenance));
			return;
		}

		final byte[] originalClassBytes;
		try {
			originalClassBytes = classBytesProvider.loadClassBytes(className);
		} catch (final IOException e) {
			unresolvedClasses
					.add(new UnresolvedClassEvidence(classId, className,
							UnavailableReason.INVALID_CLASS_BYTES,
							"Failed to load original class bytes for "
									+ className + ": " + e.getMessage(),
							provenance));
			return;
		}
		if (originalClassBytes == null) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, UnavailableReason.INVALID_CLASS_BYTES,
					"Original class bytes not found for " + className,
					provenance));
			return;
		}

		final ProbeHits probeHits = toProbeHits(classId, className, probes);
		final ProbeLayoutFingerprint fingerprint = new ProbeLayoutFingerprint(
				provenance.getFingerprintVersion(),
				provenance.getFingerprint());
		final ProbeEvidence probeEvidence = new ProbeEvidence(probeHits,
				entryProbePolicy, fingerprint);

		final ProbeMappingResult result = cache.resolve(originalClassBytes,
				filterPolicy, probeEvidence);
		if (result instanceof ProbeMappingResult.Resolved resolved) {
			final ClassEvidence classEvidence = ClassEvidence
					.fromResolved(resolved);
			resolvedByClass.merge(classEvidence.classIdentity(), classEvidence,
					ClassEvidence::merge);
		} else if (result instanceof ProbeMappingResult.Unavailable unavailable) {
			unresolvedClasses.add(new UnresolvedClassEvidence(classId,
					className, unavailable.reason(), unavailable.detail(),
					provenance));
		}
	}

	private static ProbeHits toProbeHits(final long classId,
			final String className, final boolean[] probes) {
		final List<Integer> hitIds = new ArrayList<>();
		for (int probeId = 0; probeId < probes.length; probeId++) {
			if (probes[probeId]) {
				hitIds.add(Integer.valueOf(probeId));
			}
		}
		return new ProbeHits(classId, className, probes.length, hitIds);
	}

	private static EntryProbePolicy toEntryProbePolicy(
			final TiaEntryProbePolicy spiPolicy) {
		if (spiPolicy == null) {
			return null;
		}
		return switch (spiPolicy) {
		case NONE -> EntryProbePolicy.NONE;
		case SELECTIVE -> EntryProbePolicy.SELECTIVE;
		case UNKNOWN -> null;
		};
	}

	private record DeliveredClassHits(long classId, String className,
			boolean[] probes, TiaClassLayoutProvenance layoutProvenance) {
	}

}
