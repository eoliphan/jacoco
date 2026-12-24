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
package org.jacoco.core.runtime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataWriter;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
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
 * Baseline JMH benchmark for {@link RuntimeData#collect} with Reset over 20,000
 * loaded classes at representative hit densities.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class RuntimeCollectionBenchmark {

	private static final long CLASS_ID_STRIDE = 0x9E3779B97F4A7C15L;

	@Param("20000")
	public int classCount;

	@Param("32")
	public int probesPerClass;

	@Param({ "0", "20", "200", "2000" })
	public int hitClassCount;

	private RuntimeData runtimeData;

	private boolean[][] hotProbes;

	private int[] hotOffsets;

	@Setup(Level.Trial)
	public void setup() {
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

		runtimeData = new RuntimeData();
		runtimeData.setSessionId("baseline-collection-session");

		final boolean[][] allProbes = new boolean[classCount][];
		for (int i = 0; i < classCount; i++) {
			final long classId = CLASS_ID_STRIDE * (i + 1L);
			final String className = "org/jacoco/benchmark/loaded/pkg"
					+ (i / 100) + "/LoadedClass" + i;
			allProbes[i] = runtimeData.getExecutionData(Long.valueOf(classId),
					className, probesPerClass).getProbes();
		}

		hotProbes = new boolean[hitClassCount][];
		hotOffsets = new int[hitClassCount];
		for (int i = 0; i < hitClassCount; i++) {
			final int index = (int) ((long) i * classCount / hitClassCount);
			hotProbes[i] = allProbes[index];
			hotOffsets[i] = (i * 7) % probesPerClass;
		}
	}

	@Setup(Level.Invocation)
	public void markHits() {
		for (int i = 0; i < hotProbes.length; i++) {
			final boolean[] probes = hotProbes[i];
			final int offset = hotOffsets[i];
			probes[offset] = true;
			if (probes.length > 1) {
				probes[(offset + probes.length / 2) % probes.length] = true;
			}
		}
	}

	RuntimeData getRuntimeData() {
		return runtimeData;
	}

	/**
	 * Measures the stock serialized collection and Reset path matching
	 * {@code Agent.getExecutionData(true)}.
	 */
	@Benchmark
	public byte[] collectAndResetSerialized() throws IOException {
		final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		final ExecutionDataWriter writer = new ExecutionDataWriter(buffer);
		runtimeData.collect(writer, writer, true);
		return buffer.toByteArray();
	}

	/**
	 * Measures stock {@link RuntimeData#collect} with Reset and hit scanning
	 * without {@code .exec} stream serialization.
	 */
	@Benchmark
	public int collectAndResetVisitor(final Blackhole blackhole) {
		return collectAndResetWithHitScan(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData data) {
				blackhole.consume(data);
			}
		}, new ISessionInfoVisitor() {
			public void visitSessionInfo(final SessionInfo info) {
				blackhole.consume(info);
			}
		});
	}

	int collectAndResetWithHitScan(final IExecutionDataVisitor hitConsumer,
			final ISessionInfoVisitor sessionConsumer) {
		final int[] hits = new int[1];
		runtimeData.collect(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData data) {
				if (data.hasHits()) {
					hits[0]++;
					hitConsumer.visitClassExecution(data);
				}
			}
		}, sessionConsumer, true);
		return hits[0];
	}

	public static void main(final String[] args) throws Exception {
		new Runner(new OptionsBuilder() //
				.include(RuntimeCollectionBenchmark.class.getName()) //
				.mode(Mode.AverageTime) //
				.timeUnit(TimeUnit.MICROSECONDS) //
				.warmupIterations(5) //
				.warmupTime(TimeValue.seconds(1)) //
				.measurementIterations(5) //
				.measurementTime(TimeValue.seconds(1)) //
				.forks(2) //
				.build()).run();
	}

}
