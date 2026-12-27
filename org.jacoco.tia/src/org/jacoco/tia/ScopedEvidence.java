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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;

/**
 * Immutable non-attempt execution evidence attributed to a shared or unresolved
 * scope, such as container shared setup ({@link AttributionKind#SHARED}) or
 * late/spillover work ({@link AttributionKind#UNRESOLVED}) (ADR-0006, ADR-0008,
 * ADR-0011).
 *
 * @param testRunId
 *            identifier of the enclosing test run
 * @param observationId
 *            identifier distinguishing this observation within the run
 * @param jvmId
 *            optional producing JVM identifier, or {@code null} when JVM
 *            provenance is unavailable
 * @param attribution
 *            shared or unresolved attribution (never
 *            {@link AttributionKind#DIRECT})
 * @param delivered
 *            {@code true} when collection and delivery succeeded; {@code false}
 *            when collection or delivery failed
 * @param completeness
 *            completeness classification for this observation
 * @param affectedScope
 *            narrowest justified scope affected by an evidence gap or
 *            uncertainty, or {@code null} when {@code completeness} is
 *            {@link TiaEvidenceCompleteness#COMPLETE}
 * @param collectionOutcome
 *            optional underlying runtime collection outcome from the agent SPI,
 *            or {@code null} when constructed outside an in-JVM agent
 * @param classEvidence
 *            immutable map of resolved per-class evidence keyed by
 *            {@link ClassIdentity}
 * @param unresolvedClasses
 *            immutable list of hit-bearing classes that could not be safely
 *            mapped
 */
public record ScopedEvidence(String testRunId, String observationId,
		String jvmId, EvidenceAttribution attribution, boolean delivered,
		TiaEvidenceCompleteness completeness, ScopeTarget affectedScope,
		TiaCollectionOutcome collectionOutcome,
		Map<ClassIdentity, ClassEvidence> classEvidence,
		List<UnresolvedClassEvidence> unresolvedClasses) {

	/**
	 * Validates fields, invariants, and defensively copies collections.
	 */
	public ScopedEvidence {
		Objects.requireNonNull(testRunId, "testRunId must not be null");
		if (testRunId.isBlank()) {
			throw new IllegalArgumentException("testRunId must not be blank");
		}
		Objects.requireNonNull(observationId, "observationId must not be null");
		if (observationId.isBlank()) {
			throw new IllegalArgumentException(
					"observationId must not be blank");
		}
		if (jvmId != null && jvmId.isBlank()) {
			throw new IllegalArgumentException(
					"jvmId must not be blank when present");
		}
		Objects.requireNonNull(attribution, "attribution must not be null");
		if (attribution.isDirect()) {
			throw new IllegalArgumentException(
					"ScopedEvidence must have SHARED or UNRESOLVED attribution: "
							+ attribution);
		}
		Objects.requireNonNull(completeness, "completeness must not be null");
		if (!delivered && completeness == TiaEvidenceCompleteness.COMPLETE) {
			throw new IllegalArgumentException(
					"Undelivered ScopedEvidence cannot be COMPLETE");
		}
		if (completeness != TiaEvidenceCompleteness.COMPLETE
				&& affectedScope == null) {
			throw new IllegalArgumentException(
					"affectedScope must not be null when completeness is "
							+ completeness);
		}
		if (completeness == TiaEvidenceCompleteness.COMPLETE
				&& affectedScope != null) {
			throw new IllegalArgumentException(
					"affectedScope must be null when completeness is COMPLETE: "
							+ affectedScope);
		}
		Objects.requireNonNull(classEvidence, "classEvidence must not be null");
		Objects.requireNonNull(unresolvedClasses,
				"unresolvedClasses must not be null");
		if (!unresolvedClasses.isEmpty()
				&& completeness == TiaEvidenceCompleteness.COMPLETE) {
			throw new IllegalArgumentException(
					"ScopedEvidence with unresolved classes cannot be COMPLETE");
		}
		final Map<ClassIdentity, ClassEvidence> mapCopy = new LinkedHashMap<>();
		for (final Map.Entry<ClassIdentity, ClassEvidence> entry : classEvidence
				.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					"classEvidence key must not be null");
			Objects.requireNonNull(entry.getValue(),
					"classEvidence value must not be null");
			mapCopy.put(entry.getKey(), entry.getValue());
		}
		classEvidence = Collections.unmodifiableMap(mapCopy);
		unresolvedClasses = List.copyOf(unresolvedClasses);
	}

	/**
	 * Creates a delivered, complete shared-setup observation for a known shared
	 * scope (container, JVM, or test run).
	 *
	 * @param testRunId
	 *            enclosing test run identifier
	 * @param observationId
	 *            observation identifier
	 * @param jvmId
	 *            optional producing JVM identifier, or {@code null}
	 * @param sharedScope
	 *            container, JVM, or test-run scope target
	 * @param classEvidence
	 *            resolved per-class evidence
	 * @return immutable shared-setup evidence
	 */
	public static ScopedEvidence sharedSetup(final String testRunId,
			final String observationId, final String jvmId,
			final ScopeTarget sharedScope,
			final Map<ClassIdentity, ClassEvidence> classEvidence) {
		return new ScopedEvidence(testRunId, observationId, jvmId,
				EvidenceAttribution.shared(sharedScope), true,
				TiaEvidenceCompleteness.COMPLETE, null, null, classEvidence,
				List.of());
	}

	/**
	 * Creates a delivered, complete unresolved spillover observation for the
	 * given uncertainty scope.
	 *
	 * @param testRunId
	 *            enclosing test run identifier
	 * @param observationId
	 *            observation identifier
	 * @param jvmId
	 *            optional producing JVM identifier, or {@code null}
	 * @param scope
	 *            narrowest justified uncertainty scope
	 * @param classEvidence
	 *            resolved per-class evidence
	 * @return immutable unresolved spillover evidence
	 */
	public static ScopedEvidence unresolvedSpillover(final String testRunId,
			final String observationId, final String jvmId,
			final ScopeTarget scope,
			final Map<ClassIdentity, ClassEvidence> classEvidence) {
		return new ScopedEvidence(testRunId, observationId, jvmId,
				EvidenceAttribution.unresolved(scope), true,
				TiaEvidenceCompleteness.COMPLETE, null, null, classEvidence,
				List.of());
	}

	/**
	 * Returns whether this observation is complete.
	 *
	 * @return {@code true} when completeness is
	 *         {@link TiaEvidenceCompleteness#COMPLETE}
	 */
	public boolean isComplete() {
		return completeness == TiaEvidenceCompleteness.COMPLETE;
	}

	/**
	 * Returns whether this observation has {@link AttributionKind#SHARED}
	 * attribution.
	 *
	 * @return {@code true} when shared
	 */
	public boolean isShared() {
		return attribution.isShared();
	}

	/**
	 * Returns whether this observation has {@link AttributionKind#UNRESOLVED}
	 * attribution.
	 *
	 * @return {@code true} when unresolved
	 */
	public boolean isUnresolved() {
		return attribution.isUnresolved();
	}

	/**
	 * Returns whether any resolved or unresolved class hits are present.
	 *
	 * @return {@code true} if at least one hit is present
	 */
	public boolean hasHits() {
		if (!unresolvedClasses.isEmpty()) {
			return true;
		}
		for (final ClassEvidence ce : classEvidence.values()) {
			if (ce.hasHits()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns a copy of this evidence with an updated attribution and
	 * (optionally) widened affected scope.
	 *
	 * @param newAttribution
	 *            replacement attribution
	 * @param newAffectedScope
	 *            replacement affected scope (must be {@code null} when complete
	 *            and non-null otherwise)
	 * @return copy with updated scope metadata
	 */
	ScopedEvidence withScopes(final EvidenceAttribution newAttribution,
			final ScopeTarget newAffectedScope) {
		if (attribution.equals(newAttribution)
				&& Objects.equals(affectedScope, newAffectedScope)) {
			return this;
		}
		return new ScopedEvidence(testRunId, observationId, jvmId,
				newAttribution, delivered, completeness, newAffectedScope,
				collectionOutcome, classEvidence, unresolvedClasses);
	}

}
