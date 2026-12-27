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
package org.jacoco.tia.benchmark.forked;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

import org.jacoco.agent.rt.IAgent;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICoverageVisitor;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataReader;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.tia.ClassBytesProvider;
import org.jacoco.tia.MethodId;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;

/**
 * Apples-to-apples stock JaCoCo JUnit 5 {@link TestExecutionListener} that
 * collects per-test {@code .exec} bytes via {@link IAgent#getExecutionData},
 * decodes them with {@link ExecutionDataReader} into an
 * {@link ExecutionDataStore}, and analyzes every hit-bearing class with stock
 * {@link Analyzer} to extract per-test hit methods and source lines.
 */
final class StockJacocoTestExecutionListener implements TestExecutionListener {

	private final IAgent agent;

	private final ClassBytesProvider classBytesProvider;

	private final Predicate<String> classNameFilter;

	private final Map<String, Map<String, ClassHitSummary>> evidenceByInvocation = new LinkedHashMap<String, Map<String, ClassHitSummary>>();

	private int resolvedClassEvidenceCount;

	private int unresolvedClassCount;

	private long totalHitMethods;

	private long totalHitLines;

	private long totalExecBytes;

	StockJacocoTestExecutionListener(final IAgent agent,
			final ClassBytesProvider classBytesProvider,
			final Predicate<String> classNameFilter) {
		this.agent = agent;
		this.classBytesProvider = classBytesProvider;
		this.classNameFilter = classNameFilter;
	}

	/**
	 * Drains accumulated probes and analyzes shared startup hits using the
	 * stock {@code .exec} + {@link Analyzer} path.
	 *
	 * @return count of analyzed classes from shared startup
	 */
	int collectAndAnalyzeSharedStartup() {
		final Map<String, ClassHitSummary> hits = collectAndAnalyzeCurrentHits();
		return hits.size();
	}

	/**
	 * Resets live probes without decoding or analyzing.
	 */
	void drainWithoutAnalysis() {
		agent.getExecutionData(true);
	}

	@Override
	public void executionStarted(final TestIdentifier testIdentifier) {
		if (testIdentifier == null || !testIdentifier.isTest()) {
			return;
		}
		// Match JUnit5TiaAdapter's pre-test reset boundary.
		agent.getExecutionData(true);
	}

	@Override
	public void executionFinished(final TestIdentifier testIdentifier,
			final TestExecutionResult testExecutionResult) {
		if (testIdentifier == null || !testIdentifier.isTest()) {
			return;
		}
		final Map<String, ClassHitSummary> perClass = collectAndAnalyzeCurrentHits();
		evidenceByInvocation.put(testIdentifier.getUniqueId(), perClass);
		resolvedClassEvidenceCount += perClass.size();
		for (final ClassHitSummary summary : perClass.values()) {
			totalHitMethods += summary.hitMethods.size();
			totalHitLines += summary.hitLines.size();
		}
	}

	private Map<String, ClassHitSummary> collectAndAnalyzeCurrentHits() {
		final byte[] execBytes = agent.getExecutionData(true);
		totalExecBytes += execBytes.length;

		final ExecutionDataStore store = new ExecutionDataStore();
		final ExecutionDataReader reader = new ExecutionDataReader(
				new ByteArrayInputStream(execBytes));
		reader.setSessionInfoVisitor(new ISessionInfoVisitor() {
			public void visitSessionInfo(final SessionInfo info) {
				// unused
			}
		});
		reader.setExecutionDataVisitor(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData data) {
				if (data.hasHits() && classNameFilter.test(data.getName())) {
					store.put(data);
				}
			}
		});
		try {
			reader.read();
		} catch (final IOException e) {
			throw new IllegalStateException("Failed to decode .exec bytes", e);
		}

		final Map<String, ClassHitSummary> result = new LinkedHashMap<String, ClassHitSummary>();
		if (store.getContents().isEmpty()) {
			return result;
		}

		final Analyzer analyzer = new Analyzer(store, new ICoverageVisitor() {
			public void visitCoverage(final IClassCoverage coverage) {
				if (coverage.isNoMatch()) {
					unresolvedClassCount++;
					return;
				}
				final Set<MethodId> methods = new TreeSet<MethodId>(
						new MethodIdComparator());
				for (final IMethodCoverage method : coverage.getMethods()) {
					if (method.getMethodCounter().getCoveredCount() > 0) {
						methods.add(new MethodId(method.getName(),
								method.getDesc()));
					}
				}
				final Set<Integer> lines = new TreeSet<Integer>();
				final int first = coverage.getFirstLine();
				final int last = coverage.getLastLine();
				if (first != ISourceNode.UNKNOWN_LINE) {
					for (int line = first; line <= last; line++) {
						if (coverage.getLine(line).getInstructionCounter()
								.getCoveredCount() > 0) {
							lines.add(Integer.valueOf(line));
						}
					}
				}
				result.put(coverage.getName(), new ClassHitSummary(
						coverage.getName(), methods, lines));
			}
		});

		for (final ExecutionData data : store.getContents()) {
			try {
				final byte[] classBytes = classBytesProvider
						.loadClassBytes(data.getName());
				if (classBytes == null) {
					unresolvedClassCount++;
					continue;
				}
				analyzer.analyzeClass(classBytes, data.getName());
			} catch (final IOException e) {
				unresolvedClassCount++;
			}
		}
		return result;
	}

	Map<String, Map<String, ClassHitSummary>> getEvidenceByInvocation() {
		return Collections.unmodifiableMap(evidenceByInvocation);
	}

	int getResolvedClassEvidenceCount() {
		return resolvedClassEvidenceCount;
	}

	int getUnresolvedClassCount() {
		return unresolvedClassCount;
	}

	long getTotalHitMethods() {
		return totalHitMethods;
	}

	long getTotalHitLines() {
		return totalHitLines;
	}

	long getTotalExecBytes() {
		return totalExecBytes;
	}

	static final class MethodIdComparator
			implements java.util.Comparator<MethodId> {
		public int compare(final MethodId a, final MethodId b) {
			final int nameCmp = a.name().compareTo(b.name());
			if (nameCmp != 0) {
				return nameCmp;
			}
			return a.descriptor().compareTo(b.descriptor());
		}
	}

	static final class ClassHitSummary {

		final String className;
		final Set<MethodId> hitMethods;
		final Set<Integer> hitLines;

		ClassHitSummary(final String className, final Set<MethodId> hitMethods,
				final Set<Integer> hitLines) {
			this.className = className;
			this.hitMethods = hitMethods;
			this.hitLines = hitLines;
		}

	}

}
