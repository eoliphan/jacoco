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
package org.jacoco.tia.junit5;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaRT;
import org.jacoco.tia.AttemptEvidence;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.InvocationEvidence;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.TestAttemptOutcome;
import org.jacoco.tia.TiaEvidenceCollector;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * JUnit 5 Platform {@link TestExecutionListener} that connects test lifecycle
 * events directly to the unshaded in-JVM JaCoCo TIA SPI ({@link ITiaAgent}) and
 * resolves hit probes into per-test methods and source lines through
 * {@link ProbeMappingCache} without {@code .exec} serialization.
 *
 * <p>
 * Each test attempt's evidence is retained individually and combined into the
 * invocation's union so that hits observed only on a failed attempt remain in
 * the invocation union after a retry passes (ADR-0007). A successful test that
 * records zero probe hits across a clean quiescent boundary yields
 * {@code COMPLETE} evidence (ADR-0008). Per-class layout provenance is verified
 * before any cached probe mapping is used (ADR-0010, ADR-0014).
 * </p>
 */
public final class JUnit5TiaAdapter implements TestExecutionListener {

	private final String testRunId;

	private final Supplier<ITiaAgent> agentSupplier;

	private final TiaEvidenceCollector collector;

	private final InvocationIdentityResolver invocationIdentityResolver;

	private final Consumer<AttemptEvidence> attemptEvidenceConsumer;

	private final Object lock = new Object();

	private TestPlan currentTestPlan;

	private final Map<TestIdentifier, ActiveAttempt> activeAttempts = new LinkedHashMap<>();

	private final Map<String, List<AttemptEvidence>> attemptsByInvocation = new LinkedHashMap<>();

	private final Map<String, String> displayNameByInvocation = new LinkedHashMap<>();

	private final Map<String, InvocationEvidence> invocationsById = new LinkedHashMap<>();

	private final List<AttemptEvidence> allAttempts = new ArrayList<>();

	/**
	 * Creates an adapter with default configuration backed by
	 * {@link TiaRT#getAgent()}, a fresh {@link ProbeMappingCache},
	 * {@link FilterPolicy#TIA_SAFE}, and
	 * {@link ClassBytesProvider#fromContextClassLoader()}.
	 */
	public JUnit5TiaAdapter() {
		this(builder());
	}

	private JUnit5TiaAdapter(final Builder builder) {
		this.testRunId = builder.testRunId != null ? builder.testRunId
				: "run-" + UUID.randomUUID();
		this.agentSupplier = builder.agentSupplier != null
				? builder.agentSupplier
				: TiaRT::getAgent;
		final ProbeMappingCache effectiveCache = builder.cache != null
				? builder.cache
				: new ProbeMappingCache();
		final ClassBytesProvider effectiveClassBytes = builder.classBytesProvider != null
				? builder.classBytesProvider
				: ClassBytesProvider.fromContextClassLoader();
		final FilterPolicy effectiveFilterPolicy = builder.filterPolicy != null
				? builder.filterPolicy
				: FilterPolicy.TIA_SAFE;
		final Predicate<String> effectiveClassFilter = builder.classNameFilter != null
				? builder.classNameFilter
				: vmClassName -> true;
		this.collector = new TiaEvidenceCollector(effectiveCache,
				effectiveClassBytes, effectiveFilterPolicy,
				effectiveClassFilter);
		this.invocationIdentityResolver = builder.invocationIdentityResolver != null
				? builder.invocationIdentityResolver
				: InvocationIdentityResolver.byUniqueId();
		this.attemptEvidenceConsumer = builder.attemptEvidenceConsumer;
	}

	/**
	 * Creates a new builder for configuring {@link JUnit5TiaAdapter}.
	 *
	 * @return new adapter builder
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Returns the test run identifier stamped onto collected evidence.
	 *
	 * @return test run identifier
	 */
	public String getTestRunId() {
		return testRunId;
	}

	/**
	 * Returns the {@link ProbeMappingCache} used by this adapter.
	 *
	 * @return probe mapping cache
	 */
	public ProbeMappingCache getCache() {
		return collector.cache();
	}

	/**
	 * Returns an immutable list of all recorded {@link AttemptEvidence} in
	 * execution order across all invocations.
	 *
	 * @return immutable list of all recorded attempts
	 */
	public List<AttemptEvidence> getAttemptEvidence() {
		synchronized (lock) {
			return List.copyOf(allAttempts);
		}
	}

	/**
	 * Returns an immutable list of all recorded {@link AttemptEvidence} for the
	 * given invocation identifier in execution order.
	 *
	 * @param invocationId
	 *            invocation identifier
	 * @return immutable list of attempts for the invocation, or an empty list
	 *         if none were recorded
	 */
	public List<AttemptEvidence> getAttemptEvidence(final String invocationId) {
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		synchronized (lock) {
			final List<AttemptEvidence> list = attemptsByInvocation
					.get(invocationId);
			return list == null ? List.of() : List.copyOf(list);
		}
	}

	/**
	 * Returns an immutable map from invocation identifier to
	 * {@link InvocationEvidence}, preserving first-seen order.
	 *
	 * @return immutable map of invocation evidence
	 */
	public Map<String, InvocationEvidence> getInvocationEvidence() {
		synchronized (lock) {
			return Collections
					.unmodifiableMap(new LinkedHashMap<>(invocationsById));
		}
	}

	/**
	 * Returns the {@link InvocationEvidence} for the given invocation
	 * identifier, if recorded.
	 *
	 * @param invocationId
	 *            invocation identifier
	 * @return optional invocation evidence
	 */
	public Optional<InvocationEvidence> getInvocationEvidence(
			final String invocationId) {
		Objects.requireNonNull(invocationId, "invocationId must not be null");
		synchronized (lock) {
			return Optional.ofNullable(invocationsById.get(invocationId));
		}
	}

	@Override
	public void testPlanExecutionStarted(final TestPlan testPlan) {
		synchronized (lock) {
			this.currentTestPlan = testPlan;
		}
	}

	@Override
	public void testPlanExecutionFinished(final TestPlan testPlan) {
		synchronized (lock) {
			if (this.currentTestPlan == testPlan) {
				this.currentTestPlan = null;
			}
		}
	}

	@Override
	public void executionStarted(final TestIdentifier testIdentifier) {
		if (testIdentifier == null || !testIdentifier.isTest()) {
			return;
		}
		synchronized (lock) {
			final String invocationId = resolveInvocationId(testIdentifier);
			final String displayName = resolveDisplayName(testIdentifier,
					invocationId);
			final boolean overlapping = !activeAttempts.isEmpty();
			final boolean preTestDrainClean;
			if (overlapping) {
				for (final ActiveAttempt other : activeAttempts.values()) {
					other.concurrent = true;
				}
				preTestDrainClean = false;
			} else {
				final TiaCollectionOutcome drainOutcome = collector
						.drainBeforeAttempt(resolveAgent(), testRunId, true);
				preTestDrainClean = drainOutcome.isCollectionSucceeded()
						&& drainOutcome.isDelivered()
						&& drainOutcome.isQuiescent();
			}
			activeAttempts.put(testIdentifier, new ActiveAttempt(invocationId,
					displayName, overlapping, preTestDrainClean));
		}
	}

	@Override
	public void executionFinished(final TestIdentifier testIdentifier,
			final TestExecutionResult testExecutionResult) {
		if (testIdentifier == null || !testIdentifier.isTest()) {
			return;
		}
		Objects.requireNonNull(testExecutionResult,
				"testExecutionResult must not be null");
		final AttemptEvidence recorded;
		synchronized (lock) {
			final ActiveAttempt active = activeAttempts.remove(testIdentifier);
			final String invocationId;
			final String displayName;
			final boolean quiescent;
			if (active != null) {
				invocationId = active.invocationId;
				displayName = active.displayName;
				if (!activeAttempts.isEmpty()) {
					for (final ActiveAttempt other : activeAttempts.values()) {
						other.concurrent = true;
					}
				}
				quiescent = !active.concurrent && active.preTestDrainClean
						&& activeAttempts.isEmpty();
			} else {
				invocationId = resolveInvocationId(testIdentifier);
				displayName = resolveDisplayName(testIdentifier, invocationId);
				quiescent = false;
			}

			final List<AttemptEvidence> invocationAttempts = attemptsByInvocation
					.computeIfAbsent(invocationId, k -> new ArrayList<>());
			final int attemptNumber = invocationAttempts.size() + 1;
			final String attemptId = invocationId + "#attempt-" + attemptNumber;
			final TestAttemptOutcome attemptOutcome = toAttemptOutcome(
					testExecutionResult.getStatus());

			recorded = collector.collectAttempt(resolveAgent(), testRunId,
					invocationId, attemptId, attemptNumber, attemptOutcome,
					quiescent);

			invocationAttempts.add(recorded);
			allAttempts.add(recorded);
			displayNameByInvocation.putIfAbsent(invocationId, displayName);
			invocationsById.put(invocationId,
					InvocationEvidence.fromAttempts(testRunId, invocationId,
							displayNameByInvocation.get(invocationId),
							invocationAttempts));
		}
		if (attemptEvidenceConsumer != null) {
			attemptEvidenceConsumer.accept(recorded);
		}
	}

	private ITiaAgent resolveAgent() {
		final ITiaAgent agent = agentSupplier.get();
		if (agent == null) {
			throw new IllegalStateException("TIA agent supplier returned null");
		}
		return agent;
	}

	private String resolveInvocationId(final TestIdentifier testIdentifier) {
		final String id = invocationIdentityResolver
				.resolveInvocationId(testIdentifier, currentTestPlan);
		if (id == null || id.isBlank()) {
			throw new IllegalStateException(
					"InvocationIdentityResolver returned null or blank ID for "
							+ testIdentifier.getUniqueId());
		}
		return id;
	}

	private String resolveDisplayName(final TestIdentifier testIdentifier,
			final String invocationId) {
		if (currentTestPlan != null
				&& !invocationId.equals(testIdentifier.getUniqueId())) {
			Optional<TestIdentifier> cursor = currentTestPlan
					.getParent(testIdentifier);
			while (cursor.isPresent()) {
				final TestIdentifier parent = cursor.get();
				if (invocationId.equals(parent.getUniqueId())) {
					return parent.getDisplayName();
				}
				cursor = currentTestPlan.getParent(parent);
			}
		}
		return testIdentifier.getDisplayName();
	}

	private static TestAttemptOutcome toAttemptOutcome(
			final TestExecutionResult.Status status) {
		return switch (status) {
		case SUCCESSFUL -> TestAttemptOutcome.SUCCESSFUL;
		case FAILED -> TestAttemptOutcome.FAILED;
		case ABORTED -> TestAttemptOutcome.ABORTED;
		};
	}

	private static final class ActiveAttempt {
		final String invocationId;
		final String displayName;
		final boolean preTestDrainClean;
		boolean concurrent;

		ActiveAttempt(final String invocationId, final String displayName,
				final boolean concurrent, final boolean preTestDrainClean) {
			this.invocationId = invocationId;
			this.displayName = displayName;
			this.concurrent = concurrent;
			this.preTestDrainClean = preTestDrainClean;
		}
	}

	/**
	 * Builder for {@link JUnit5TiaAdapter}.
	 */
	public static final class Builder {

		private String testRunId;

		private Supplier<ITiaAgent> agentSupplier;

		private ProbeMappingCache cache;

		private ClassBytesProvider classBytesProvider;

		private FilterPolicy filterPolicy;

		private Predicate<String> classNameFilter;

		private InvocationIdentityResolver invocationIdentityResolver;

		private Consumer<AttemptEvidence> attemptEvidenceConsumer;

		Builder() {
		}

		/**
		 * Sets the test run identifier stamped onto collected evidence.
		 *
		 * @param testRunId
		 *            non-blank test run identifier
		 * @return this builder
		 */
		public Builder testRunId(final String testRunId) {
			Objects.requireNonNull(testRunId, "testRunId must not be null");
			if (testRunId.isBlank()) {
				throw new IllegalArgumentException(
						"testRunId must not be blank");
			}
			this.testRunId = testRunId;
			return this;
		}

		/**
		 * Sets an explicit {@link ITiaAgent} instance instead of resolving
		 * through {@link TiaRT#getAgent()}.
		 *
		 * @param agent
		 *            TIA agent SPI handle
		 * @return this builder
		 */
		public Builder agent(final ITiaAgent agent) {
			Objects.requireNonNull(agent, "agent must not be null");
			this.agentSupplier = () -> agent;
			return this;
		}

		/**
		 * Sets a custom supplier for resolving the active {@link ITiaAgent}.
		 *
		 * @param agentSupplier
		 *            supplier returning the active TIA agent
		 * @return this builder
		 */
		public Builder agentSupplier(final Supplier<ITiaAgent> agentSupplier) {
			this.agentSupplier = Objects.requireNonNull(agentSupplier,
					"agentSupplier must not be null");
			return this;
		}

		/**
		 * Sets the {@link ProbeMappingCache} used to resolve hit probes.
		 *
		 * @param cache
		 *            probe mapping cache
		 * @return this builder
		 */
		public Builder cache(final ProbeMappingCache cache) {
			this.cache = Objects.requireNonNull(cache,
					"cache must not be null");
			return this;
		}

		/**
		 * Sets the {@link ClassBytesProvider} used to load original
		 * uninstrumented class bytes.
		 *
		 * @param classBytesProvider
		 *            original class bytes provider
		 * @return this builder
		 */
		public Builder classBytesProvider(
				final ClassBytesProvider classBytesProvider) {
			this.classBytesProvider = Objects.requireNonNull(classBytesProvider,
					"classBytesProvider must not be null");
			return this;
		}

		/**
		 * Sets the {@link FilterPolicy} applied when resolving probe hits.
		 * Defaults to {@link FilterPolicy#TIA_SAFE} (ADR-0012).
		 *
		 * @param filterPolicy
		 *            coverage filter policy
		 * @return this builder
		 */
		public Builder filterPolicy(final FilterPolicy filterPolicy) {
			this.filterPolicy = Objects.requireNonNull(filterPolicy,
					"filterPolicy must not be null");
			return this;
		}

		/**
		 * Sets a predicate filtering which VM class names are in scope for
		 * probe resolution. Defaults to all hit-bearing classes.
		 *
		 * @param classNameFilter
		 *            predicate on VM internal class names
		 * @return this builder
		 */
		public Builder classNameFilter(
				final Predicate<String> classNameFilter) {
			this.classNameFilter = Objects.requireNonNull(classNameFilter,
					"classNameFilter must not be null");
			return this;
		}

		/**
		 * Sets the {@link InvocationIdentityResolver} mapping JUnit 5 test
		 * identifiers to invocation identifiers. Defaults to
		 * {@link InvocationIdentityResolver#byUniqueId()}.
		 *
		 * @param invocationIdentityResolver
		 *            invocation identity resolver
		 * @return this builder
		 */
		public Builder invocationIdentityResolver(
				final InvocationIdentityResolver invocationIdentityResolver) {
			this.invocationIdentityResolver = Objects.requireNonNull(
					invocationIdentityResolver,
					"invocationIdentityResolver must not be null");
			return this;
		}

		/**
		 * Sets an optional callback notified whenever a test attempt completes
		 * and its {@link AttemptEvidence} is recorded.
		 *
		 * @param attemptEvidenceConsumer
		 *            consumer receiving completed attempt evidence
		 * @return this builder
		 */
		public Builder attemptEvidenceConsumer(
				final Consumer<AttemptEvidence> attemptEvidenceConsumer) {
			this.attemptEvidenceConsumer = Objects.requireNonNull(
					attemptEvidenceConsumer,
					"attemptEvidenceConsumer must not be null");
			return this;
		}

		/**
		 * Builds a configured {@link JUnit5TiaAdapter}.
		 *
		 * @return new adapter instance
		 */
		public JUnit5TiaAdapter build() {
			return new JUnit5TiaAdapter(this);
		}

	}

}
