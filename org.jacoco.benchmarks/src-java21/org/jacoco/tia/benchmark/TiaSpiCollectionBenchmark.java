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
package org.jacoco.tia.benchmark;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

import org.jacoco.agent.rt.IAgent;
import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaEvidenceMetadata;
import org.jacoco.agent.rt.TiaUncertaintyScope;
import org.jacoco.agent.rt.internal.Agent;
import org.jacoco.agent.rt.internal.BenchmarkAgentFactory;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataReader;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.internal.flow.EntryProbePolicy;
import org.jacoco.core.internal.flow.ProbeLayoutInfo;
import org.jacoco.core.runtime.RuntimeData;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Paired JMH benchmark comparing the unshaded zero-serialization TIA SPI
 * ({@link ITiaAgent#collectHitsAndReset(TiaCollectionRequest, ITiaEvidenceListener)})
 * against stock {@link IAgent#getExecutionData(boolean)} (both raw
 * serialization and apples-to-apples {@code .exec} deserialization at a test
 * boundary) across representative loaded-class counts and hit densities.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class TiaSpiCollectionBenchmark {

	private static final long CLASS_ID_STRIDE = 0x9E3779B97F4A7C15L;

	@Param("20000")
	public int classCount;

	@Param("32")
	public int probesPerClass;

	@Param({ "0", "20", "200", "2000", "10000" })
	public int hitClassCount;

	@Param("25")
	public int probeHitPercent;

	private Agent agent;

	private IAgent stockAgent;

	private ITiaAgent tiaAgent;

	private RuntimeData runtimeData;

	private TiaCollectionRequest collectionRequest;

	private boolean[][] hotProbes;

	private int[][] hotProbeIndices;

	@Setup(Level.Trial)
	public void setup() throws Exception {
		if (classCount < 0) {
			throw new IllegalArgumentException(
					"classCount must be non-negative: " + classCount);
		}
		if (probesPerClass <= 0) {
			throw new IllegalArgumentException(
					"probesPerClass must be positive: " + probesPerClass);
		}
		if (hitClassCount < 0 || hitClassCount > classCount) {
			throw new IllegalArgumentException(
					"hitClassCount must be in [0, classCount]: "
							+ hitClassCount);
		}
		if (probeHitPercent < 1 || probeHitPercent > 100) {
			throw new IllegalArgumentException(
					"probeHitPercent must be in [1, 100]: " + probeHitPercent);
		}

		agent = BenchmarkAgentFactory
				.createIsolatedAgent("tia-spi-collection-session", false);
		stockAgent = agent;
		tiaAgent = agent.getTiaAgent();
		runtimeData = agent.getData();
		collectionRequest = TiaCollectionRequest.builder().quiescent(true)
				.scope(TiaUncertaintyScope.INVOCATION)
				.testRunId("benchmark-run").invocationId("benchmark-invocation")
				.attemptId("attempt-1").build();

		final boolean[][] allProbes = new boolean[classCount][];
		for (int i = 0; i < classCount; i++) {
			final long classId = CLASS_ID_STRIDE * (i + 1L);
			final String className = "org/jacoco/benchmark/loaded/pkg"
					+ (i / 100) + "/LoadedClass" + i;
			allProbes[i] = runtimeData.getExecutionData(Long.valueOf(classId),
					className, probesPerClass).getProbes();
			runtimeData.recordProbeLayout(new ProbeLayoutInfo(classId,
					className, probesPerClass, 0, EntryProbePolicy.NONE,
					ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION,
					syntheticFingerprint(classId, i)));
		}

		final int probesToMark = Math.max(1,
				(int) Math.round(probesPerClass * (probeHitPercent / 100.0)));
		final int distinctProbesToMark = Math.min(probesPerClass, probesToMark);
		hotProbes = new boolean[hitClassCount][];
		hotProbeIndices = new int[hitClassCount][];
		for (int i = 0; i < hitClassCount; i++) {
			final int classIndex = (int) ((long) i * classCount
					/ hitClassCount);
			hotProbes[i] = allProbes[classIndex];
			hotProbeIndices[i] = selectHitProbeIndices(probesPerClass,
					distinctProbesToMark, i);
		}
	}

	@Setup(Level.Invocation)
	public void markHits() {
		for (int i = 0; i < hotProbes.length; i++) {
			final boolean[] probes = hotProbes[i];
			final int[] indices = hotProbeIndices[i];
			for (int j = 0; j < indices.length; j++) {
				probes[indices[j]] = true;
			}
		}
	}

	IAgent getStockAgent() {
		return stockAgent;
	}

	ITiaAgent getTiaAgent() {
		return tiaAgent;
	}

	RuntimeData getRuntimeData() {
		return runtimeData;
	}

	TiaCollectionRequest getCollectionRequest() {
		return collectionRequest;
	}

	int getMarkedProbesPerHitClass() {
		return hotProbeIndices.length == 0 ? 0 : hotProbeIndices[0].length;
	}

	/**
	 * Measures stock {@link IAgent#getExecutionData(boolean)} with reset:
	 * serializes hit classes into {@code .exec} bytes and resets all loaded
	 * classes.
	 */
	@Benchmark
	public byte[] stockAgentGetExecutionData() {
		return stockAgent.getExecutionData(true);
	}

	/**
	 * Measures stock {@link IAgent#getExecutionData(boolean)} with reset plus
	 * {@link ExecutionDataReader} decoding to structured visitor callbacks at a
	 * test boundary.
	 */
	@Benchmark
	public int stockAgentGetExecutionDataAndDecode(final Blackhole blackhole)
			throws IOException {
		return runStockGetExecutionDataAndDecode(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData data) {
				blackhole.consume(data.getId());
				blackhole.consume(data.getName());
				blackhole.consume(data.getProbes());
			}
		}, new ISessionInfoVisitor() {
			public void visitSessionInfo(final SessionInfo info) {
				blackhole.consume(info);
			}
		});
	}

	/**
	 * Measures the zero-serialization TIA SPI
	 * {@link ITiaAgent#collectHitsAndReset(TiaCollectionRequest, ITiaEvidenceListener)}
	 * path delivering detached hit arrays, metadata, and layout provenance
	 * directly in memory outside the store lock.
	 */
	@Benchmark
	public int tiaSpiCollectHitsAndReset(final Blackhole blackhole) {
		final int[] delivered = new int[1];
		final TiaCollectionOutcome outcome = tiaAgent.collectHitsAndReset(
				collectionRequest, new ITiaEvidenceListener() {
					public void onCollectionStart(
							final TiaEvidenceMetadata metadata) {
						blackhole.consume(metadata);
					}

					public void onClassHits(final long classId,
							final String className, final boolean[] probes,
							final TiaClassLayoutProvenance layoutProvenance) {
						delivered[0]++;
						blackhole.consume(classId);
						blackhole.consume(className);
						blackhole.consume(probes);
						blackhole.consume(layoutProvenance);
					}

					public void onCollectionEnd(
							final TiaEvidenceMetadata metadata) {
						blackhole.consume(metadata);
					}
				});
		blackhole.consume(outcome);
		return delivered[0];
	}

	int runStockGetExecutionDataAndDecode(
			final IExecutionDataVisitor executionVisitor,
			final ISessionInfoVisitor sessionVisitor) throws IOException {
		final byte[] execBytes = stockAgent.getExecutionData(true);
		final int[] decoded = new int[1];
		final ExecutionDataReader reader = new ExecutionDataReader(
				new ByteArrayInputStream(execBytes));
		reader.setSessionInfoVisitor(sessionVisitor);
		reader.setExecutionDataVisitor(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData data) {
				decoded[0]++;
				executionVisitor.visitClassExecution(data);
			}
		});
		reader.read();
		return decoded[0];
	}

	TiaCollectionOutcome runTiaSpiCollectHitsAndReset(
			final ITiaEvidenceListener listener) {
		return tiaAgent.collectHitsAndReset(collectionRequest, listener);
	}

	private static int[] selectHitProbeIndices(final int probeCount,
			final int hitCount, final int seed) {
		final int[] indices = new int[hitCount];
		if (hitCount == probeCount) {
			for (int i = 0; i < probeCount; i++) {
				indices[i] = i;
			}
			return indices;
		}
		final int startOffset = (seed * 7) % probeCount;
		for (int i = 0; i < hitCount; i++) {
			final int spaced = (int) ((long) i * probeCount / hitCount);
			indices[i] = (startOffset + spaced) % probeCount;
		}
		return indices;
	}

	private static String syntheticFingerprint(final long classId,
			final int index) {
		final long a = classId ^ 0x243F6A8885A308D3L;
		final long b = Long.rotateLeft(classId, 17) ^ (index * 0x9E3779B9L);
		final long c = Long.rotateRight(classId, 29) ^ 0x13198A2E03707344L;
		final long d = (a * 31L) ^ b ^ c;
		return String.format("%016x%016x%016x%016x", Long.valueOf(a),
				Long.valueOf(b), Long.valueOf(c), Long.valueOf(d));
	}

	public static void main(final String[] args) throws Exception {
		new Runner(new OptionsBuilder() //
				.include(TiaSpiCollectionBenchmark.class.getName()) //
				.mode(Mode.AverageTime) //
				.timeUnit(TimeUnit.MICROSECONDS) //
				.warmupIterations(3) //
				.warmupTime(TimeValue.milliseconds(500)) //
				.measurementIterations(5) //
				.measurementTime(TimeValue.milliseconds(500)) //
				.forks(3) //
				.build()).run();
	}

}
