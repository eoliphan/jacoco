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

import java.util.concurrent.TimeUnit;

import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.test.TargetLoader;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.CompilerControl;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Baseline JMH benchmark for runtime Probe execution overhead across tight
 * method calls, tight loops and multi-threaded Probe writes.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class RuntimeProbeExecutionBenchmark {

	private static final int CALL_ITERATIONS = 1000;

	private static final int LOOP_ITERATIONS = 10000;

	private static final int WRITE_ITERATIONS = 1000;

	/**
	 * Whether the workload class executes uninstrumented or with JaCoCo Probe
	 * instrumentation.
	 */
	public enum InstrumentationMode {
		UNINSTRUMENTED, INSTRUMENTED
	}

	/**
	 * Parent-loaded contract implemented by both uninstrumented and
	 * instrumented workload definitions.
	 */
	public interface ProbeWorkload {

		int tightCalls(int seed, int calls);

		int loop(int seed, int iterations);

		int probeWrites(int seed, int iterations);

	}

	/**
	 * Stateless workload target loaded in isolation per trial so the only
	 * shared writes under {@link InstrumentationMode#INSTRUMENTED} are JaCoCo
	 * Probe writes.
	 */
	public static final class ProbeWorkloadTarget implements ProbeWorkload {

		public int tightCalls(final int seed, final int calls) {
			int acc = seed;
			for (int i = 0; i < calls; i++) {
				acc = step(acc, i);
			}
			return acc;
		}

		@CompilerControl(CompilerControl.Mode.DONT_INLINE)
		private int step(final int seed, final int index) {
			int acc = seed * 31 + index;
			if ((acc & 1) == 0) {
				acc ^= 0x9E3779B9;
			} else {
				acc += 0x7F4A7C15;
			}
			return acc;
		}

		public int loop(final int seed, final int iterations) {
			int acc = seed;
			for (int i = 0; i < iterations; i++) {
				acc = acc * 31 + i;
				if ((acc & 7) == 0) {
					acc ^= 0x9E3779B9;
				}
			}
			return acc;
		}

		public int probeWrites(final int seed, final int iterations) {
			int acc = seed;
			for (int i = 0; i < iterations; i++) {
				acc = writeStep(acc, i);
			}
			return acc;
		}

		@CompilerControl(CompilerControl.Mode.DONT_INLINE)
		private int writeStep(final int seed, final int index) {
			int acc = seed * 1664525 + 1013904223 + index;
			switch (acc & 3) {
			case 0:
				acc ^= 0x1B873593;
				break;
			case 1:
				acc += 0x85EBCA6B;
				break;
			case 2:
				acc ^= 0xC2B2AE35;
				break;
			default:
				acc += 0x27D4EB2F;
				break;
			}
			return acc;
		}

	}

	/**
	 * Per-thread deterministic input generator with no cross-thread sharing.
	 */
	@State(Scope.Thread)
	public static class ThreadSeed {

		private int value = 0x12345678;

		int next() {
			value = value * 1664525 + 1013904223;
			return value;
		}

	}

	@Param({ "UNINSTRUMENTED", "INSTRUMENTED" })
	public InstrumentationMode instrumentation;

	private IRuntime runtime;

	private RuntimeData runtimeData;

	private ProbeWorkload workload;

	@Setup(Level.Trial)
	public void setup() throws Exception {
		final byte[] original = TargetLoader
				.getClassDataAsBytes(ProbeWorkloadTarget.class);
		try {
			final byte[] classBytes;
			if (instrumentation == InstrumentationMode.INSTRUMENTED) {
				runtime = new SystemPropertiesRuntime();
				runtimeData = new RuntimeData();
				runtime.startup(runtimeData);
				final Instrumenter instrumenter = new Instrumenter(runtime);
				classBytes = instrumenter.instrument(original,
						ProbeWorkloadTarget.class.getName());
			} else {
				runtime = null;
				runtimeData = null;
				classBytes = original;
			}
			final TargetLoader loader = new TargetLoader();
			final Class<?> loaded = loader.add(ProbeWorkloadTarget.class,
					classBytes);
			workload = (ProbeWorkload) loaded.newInstance();
		} catch (final Exception e) {
			tearDown();
			throw e;
		}
	}

	@TearDown(Level.Trial)
	public void tearDown() {
		if (runtime != null) {
			runtime.shutdown();
			runtime = null;
		}
	}

	RuntimeData getRuntimeData() {
		return runtimeData;
	}

	@Benchmark
	public int tightCalls(final ThreadSeed seed) {
		return workload.tightCalls(seed.next(), CALL_ITERATIONS);
	}

	@Benchmark
	public int loop(final ThreadSeed seed) {
		return workload.loop(seed.next(), LOOP_ITERATIONS);
	}

	@Benchmark
	@Threads(4)
	public int multiThreadedProbeWrites(final ThreadSeed seed) {
		return workload.probeWrites(seed.next(), WRITE_ITERATIONS);
	}

	public static void main(final String[] args) throws Exception {
		new Runner(new OptionsBuilder() //
				.include(RuntimeProbeExecutionBenchmark.class.getName()) //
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
