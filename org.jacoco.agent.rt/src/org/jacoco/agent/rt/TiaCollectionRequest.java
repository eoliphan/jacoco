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
 * Immutable parameters for a TIA runtime collection, declaring quiescence,
 * collection scope, and optional test execution identity for reconciliation.
 */
public final class TiaCollectionRequest {

	private final boolean quiescent;

	private final TiaUncertaintyScope scope;

	private final String testRunId;

	private final String invocationId;

	private final String attemptId;

	private TiaCollectionRequest(final boolean quiescent,
			final TiaUncertaintyScope scope, final String testRunId,
			final String invocationId, final String attemptId) {
		if (scope == null) {
			throw new NullPointerException("scope");
		}
		this.quiescent = quiescent;
		this.scope = scope;
		this.testRunId = testRunId;
		this.invocationId = invocationId;
		this.attemptId = attemptId;
	}

	/**
	 * Creates a quiescent collection request for the given scope.
	 *
	 * @param scope
	 *            declared collection scope
	 * @return quiescent collection request
	 */
	public static TiaCollectionRequest quiescent(
			final TiaUncertaintyScope scope) {
		return new TiaCollectionRequest(true, scope, null, null, null);
	}

	/**
	 * Creates a non-quiescent collection request for the given scope.
	 *
	 * @param scope
	 *            declared collection scope
	 * @return non-quiescent collection request
	 */
	public static TiaCollectionRequest nonQuiescent(
			final TiaUncertaintyScope scope) {
		return new TiaCollectionRequest(false, scope, null, null, null);
	}

	/**
	 * Creates a new builder defaulting to non-quiescent collection at
	 * {@link TiaUncertaintyScope#JVM}.
	 *
	 * @return new request builder
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Returns whether the caller established a quiescent boundary for this
	 * collection.
	 *
	 * @return <code>true</code> if quiescent
	 */
	public boolean isQuiescent() {
		return quiescent;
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
	 * Returns the optional test run identifier, or <code>null</code> if unset.
	 *
	 * @return test run identifier or <code>null</code>
	 */
	public String getTestRunId() {
		return testRunId;
	}

	/**
	 * Returns the optional test invocation identifier, or <code>null</code> if
	 * unset.
	 *
	 * @return invocation identifier or <code>null</code>
	 */
	public String getInvocationId() {
		return invocationId;
	}

	/**
	 * Returns the optional test attempt identifier, or <code>null</code> if
	 * unset.
	 *
	 * @return attempt identifier or <code>null</code>
	 */
	public String getAttemptId() {
		return attemptId;
	}

	@Override
	public String toString() {
		return String.format(
				"TiaCollectionRequest[quiescent=%s, scope=%s, testRunId=%s, invocationId=%s, attemptId=%s]",
				Boolean.valueOf(quiescent), scope, testRunId, invocationId,
				attemptId);
	}

	/**
	 * Builder for {@link TiaCollectionRequest}.
	 */
	public static final class Builder {

		private boolean quiescent = false;

		private TiaUncertaintyScope scope = TiaUncertaintyScope.JVM;

		private String testRunId;

		private String invocationId;

		private String attemptId;

		Builder() {
		}

		/**
		 * Sets whether a quiescent boundary was established by the caller.
		 *
		 * @param quiescent
		 *            <code>true</code> if quiescent
		 * @return this builder
		 */
		public Builder quiescent(final boolean quiescent) {
			this.quiescent = quiescent;
			return this;
		}

		/**
		 * Sets the declared collection scope.
		 *
		 * @param scope
		 *            declared collection scope
		 * @return this builder
		 */
		public Builder scope(final TiaUncertaintyScope scope) {
			if (scope == null) {
				throw new NullPointerException("scope");
			}
			this.scope = scope;
			return this;
		}

		/**
		 * Sets the test run identifier for reconciliation metadata.
		 *
		 * @param testRunId
		 *            test run identifier or <code>null</code>
		 * @return this builder
		 */
		public Builder testRunId(final String testRunId) {
			this.testRunId = testRunId;
			return this;
		}

		/**
		 * Sets the test invocation identifier for reconciliation metadata.
		 *
		 * @param invocationId
		 *            invocation identifier or <code>null</code>
		 * @return this builder
		 */
		public Builder invocationId(final String invocationId) {
			this.invocationId = invocationId;
			return this;
		}

		/**
		 * Sets the test attempt identifier for reconciliation metadata.
		 *
		 * @param attemptId
		 *            attempt identifier or <code>null</code>
		 * @return this builder
		 */
		public Builder attemptId(final String attemptId) {
			this.attemptId = attemptId;
			return this;
		}

		/**
		 * Builds the immutable {@link TiaCollectionRequest}.
		 *
		 * @return immutable request
		 */
		public TiaCollectionRequest build() {
			return new TiaCollectionRequest(quiescent, scope, testRunId,
					invocationId, attemptId);
		}

	}

}
