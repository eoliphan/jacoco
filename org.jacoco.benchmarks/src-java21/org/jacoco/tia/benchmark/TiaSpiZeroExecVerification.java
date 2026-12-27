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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;

import org.jacoco.agent.rt.IAgent;
import org.jacoco.agent.rt.ITiaAgent;
import org.jacoco.agent.rt.ITiaEvidenceListener;
import org.jacoco.agent.rt.TiaClassLayoutProvenance;
import org.jacoco.agent.rt.TiaCollectionOutcome;
import org.jacoco.agent.rt.TiaCollectionRequest;
import org.jacoco.agent.rt.TiaCollectionStatus;
import org.jacoco.agent.rt.TiaDeliveryOutcome;
import org.jacoco.agent.rt.TiaEvidenceCompleteness;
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

/**
 * Verifies that the TIA SPI collection path performs zero {@code .exec}
 * encoding or decoding by running it inside an isolated class loader that fails
 * immediately if {@code ExecutionDataWriter}, {@code ExecutionDataReader},
 * {@code CompactDataOutput}, or {@code CompactDataInput} is loaded, alongside a
 * negative control on {@link IAgent#getExecutionData(boolean)}.
 *
 * <p>
 * Can also be invoked from the command line against {@code benchmarks.jar} with
 * {@code -Xlog:class+load=info} ({@code --mode=spi}, {@code --mode=stock}, or
 * {@code --mode=isolated}) to produce reproducible JVM class-loading evidence.
 * </p>
 */
public final class TiaSpiZeroExecVerification {

	static final Set<String> FORBIDDEN_EXEC_CODEC_CLASSES = Collections
			.unmodifiableSet(new HashSet<String>(
					Arrays.asList("org.jacoco.core.data.ExecutionDataWriter",
							"org.jacoco.core.data.ExecutionDataReader",
							"org.jacoco.core.internal.data.CompactDataOutput",
							"org.jacoco.core.internal.data.CompactDataInput")));

	private static final long CLASS_ID_STRIDE = 0x9E3779B97F4A7C15L;

	private TiaSpiZeroExecVerification() {
	}

	/**
	 * Runs the TIA SPI collection path and negative control inside an isolated
	 * class loader that forbids loading any {@code .exec} codec class.
	 *
	 * @param classCount
	 *            number of loaded classes registered in the agent
	 * @param probesPerClass
	 *            probe count per loaded class
	 * @param hitClassCount
	 *            number of hit classes marked before collection
	 * @return human-readable verification summary
	 * @throws Exception
	 *             if verification fails
	 */
	public static String verifyNoExecCodecOnSpiPath(final int classCount,
			final int probesPerClass, final int hitClassCount)
			throws Exception {
		validateParameters(classCount, probesPerClass, hitClassCount);
		final BlockingExecCodecClassLoader loader = new BlockingExecCodecClassLoader(
				TiaSpiZeroExecVerification.class.getClassLoader());
		final Class<?> spiRunnerClass = loader
				.loadClass(IsolatedSpiRunner.class.getName());
		final Method spiMethod = spiRunnerClass.getMethod("runAndAssert",
				int.class, int.class, int.class);
		final Object delivered;
		try {
			delivered = spiMethod.invoke(null, Integer.valueOf(classCount),
					Integer.valueOf(probesPerClass),
					Integer.valueOf(hitClassCount));
		} catch (final InvocationTargetException e) {
			final Throwable cause = e.getCause();
			if (cause instanceof Exception) {
				throw (Exception) cause;
			}
			if (cause instanceof Error) {
				throw (Error) cause;
			}
			throw e;
		}

		// Negative control: stock IAgent.getExecutionData(true) must attempt
		// to load ExecutionDataWriter and be blocked by the same class loader.
		final Class<?> stockControlClass = loader
				.loadClass(IsolatedStockControlRunner.class.getName());
		final Method stockMethod = stockControlClass.getMethod("triggerStock",
				int.class, int.class, int.class);
		String blockedClass = null;
		try {
			stockMethod.invoke(null, Integer.valueOf(classCount),
					Integer.valueOf(probesPerClass),
					Integer.valueOf(hitClassCount));
		} catch (final InvocationTargetException e) {
			blockedClass = findBlockedExecClassMessage(e.getCause());
		}
		if (blockedClass == null) {
			throw new AssertionError(
					"Negative control failed: stock IAgent.getExecutionData(true) did not attempt to load a forbidden .exec codec class");
		}
		return String.format(
				"SPI path delivered %s/%d hit classes across %d loaded classes with 0 .exec codec classes loaded (blocked negative control: %s)",
				delivered, Integer.valueOf(hitClassCount),
				Integer.valueOf(classCount), blockedClass);
	}

	private static String findBlockedExecClassMessage(final Throwable error) {
		Throwable current = error;
		while (current != null) {
			final String message = current.getMessage();
			if (message != null
					&& message.contains("Forbidden .exec codec class")) {
				return message;
			}
			current = current.getCause();
		}
		return null;
	}

	/**
	 * Command-line entry point for reproducible verification.
	 *
	 * @param args
	 *            optional {@code --mode=isolated|spi|stock}
	 * @throws Exception
	 *             if verification fails
	 */
	public static void main(final String[] args) throws Exception {
		String mode = "isolated";
		for (final String arg : args) {
			if (arg.startsWith("--mode=")) {
				mode = arg.substring("--mode=".length());
			} else {
				throw new IllegalArgumentException(
						"Unsupported argument: " + arg);
			}
		}
		if ("isolated".equals(mode)) {
			System.out.println(verifyNoExecCodecOnSpiPath(2000, 32, 20));
		} else if ("spi".equals(mode)) {
			final int delivered = IsolatedSpiRunner.runAndAssert(2000, 32, 20);
			System.out.println("SPI_MODE_OK delivered=" + delivered);
		} else if ("stock".equals(mode)) {
			final int decoded = IsolatedStockControlRunner
					.runStockAndDecode(2000, 32, 20);
			System.out.println("STOCK_MODE_OK decoded=" + decoded);
		} else {
			throw new IllegalArgumentException(
					"Unsupported --mode value: " + mode);
		}
	}

	/**
	 * Isolated runner exercising only {@link ITiaAgent#collectHitsAndReset}
	 * without any compile-time or runtime reference to {@code .exec} codec
	 * classes.
	 */
	public static final class IsolatedSpiRunner {

		private IsolatedSpiRunner() {
		}

		public static int runAndAssert(final int classCount,
				final int probesPerClass, final int hitClassCount)
				throws Exception {
			validateParameters(classCount, probesPerClass, hitClassCount);
			final Agent agent = BenchmarkAgentFactory
					.createIsolatedAgent("spi-zero-exec-verify", false);
			final RuntimeData data = agent.getData();
			final boolean[][] probes = populate(data, classCount,
					probesPerClass);
			markSpreadHits(probes, classCount, hitClassCount);

			final ITiaAgent tiaAgent = agent.getTiaAgent();
			final TiaCollectionRequest request = TiaCollectionRequest.builder()
					.quiescent(true).scope(TiaUncertaintyScope.INVOCATION)
					.testRunId("verify-run").invocationId("verify-inv")
					.attemptId("verify-att").build();

			final int[] delivered = new int[1];
			final TiaCollectionOutcome outcome = tiaAgent
					.collectHitsAndReset(request, new ITiaEvidenceListener() {
						public void onCollectionStart(
								final TiaEvidenceMetadata metadata) {
							if (metadata == null) {
								throw new AssertionError("null metadata");
							}
						}

						public void onClassHits(final long classId,
								final String className, final boolean[] hitBits,
								final TiaClassLayoutProvenance provenance) {
							delivered[0]++;
							if (hitBits == null
									|| hitBits.length != probesPerClass) {
								throw new AssertionError(
										"Unexpected probe length");
							}
							if (!provenance.hasFingerprint()) {
								throw new AssertionError(
										"Expected available provenance for "
												+ className);
							}
						}

						public void onCollectionEnd(
								final TiaEvidenceMetadata metadata) {
							if (metadata.getHitClassCount() != delivered[0]) {
								throw new AssertionError(
										"Metadata hit count mismatch");
							}
						}
					});

			if (outcome.getCollectionStatus() != TiaCollectionStatus.COMPLETE
					|| outcome
							.getDeliveryOutcome() != TiaDeliveryOutcome.DELIVERED
					|| outcome
							.getCompleteness() != TiaEvidenceCompleteness.COMPLETE) {
				throw new AssertionError("Unexpected SPI outcome: " + outcome);
			}
			if (delivered[0] != hitClassCount) {
				throw new AssertionError("Expected " + hitClassCount
						+ " hit classes, got " + delivered[0]);
			}
			if (!tiaAgent.getPendingSnapshots().isEmpty()) {
				throw new AssertionError("Pending snapshots not drained");
			}

			// Verify probes were reset in place on a second collection.
			final int[] secondDelivered = new int[1];
			tiaAgent.collectHitsAndReset(request, new ITiaEvidenceListener() {
				public void onCollectionStart(
						final TiaEvidenceMetadata metadata) {
					// unused
				}

				public void onClassHits(final long classId,
						final String className, final boolean[] hitBits,
						final TiaClassLayoutProvenance provenance) {
					secondDelivered[0]++;
				}

				public void onCollectionEnd(
						final TiaEvidenceMetadata metadata) {
					// unused
				}
			});
			if (secondDelivered[0] != 0) {
				throw new AssertionError("Expected 0 hits after reset, got "
						+ secondDelivered[0]);
			}
			return delivered[0];
		}

	}

	/**
	 * Separate runner exercising stock {@link IAgent#getExecutionData(boolean)}
	 * and {@link ExecutionDataReader} so the negative control and stock CLI
	 * mode stay isolated from {@link IsolatedSpiRunner}.
	 */
	public static final class IsolatedStockControlRunner {

		private IsolatedStockControlRunner() {
		}

		public static int triggerStock(final int classCount,
				final int probesPerClass, final int hitClassCount)
				throws Exception {
			validateParameters(classCount, probesPerClass, hitClassCount);
			final Agent agent = BenchmarkAgentFactory
					.createIsolatedAgent("stock-negative-control", false);
			final boolean[][] probes = populate(agent.getData(), classCount,
					probesPerClass);
			markSpreadHits(probes, classCount, hitClassCount);
			final IAgent stockAgent = agent;
			return stockAgent.getExecutionData(true).length;
		}

		public static int runStockAndDecode(final int classCount,
				final int probesPerClass, final int hitClassCount)
				throws Exception {
			validateParameters(classCount, probesPerClass, hitClassCount);
			final Agent agent = BenchmarkAgentFactory
					.createIsolatedAgent("stock-exec-verify", false);
			final boolean[][] probes = populate(agent.getData(), classCount,
					probesPerClass);
			markSpreadHits(probes, classCount, hitClassCount);
			final IAgent stockAgent = agent;
			final byte[] bytes = stockAgent.getExecutionData(true);
			final int[] decoded = new int[1];
			final ExecutionDataReader reader = new ExecutionDataReader(
					new ByteArrayInputStream(bytes));
			reader.setSessionInfoVisitor(new ISessionInfoVisitor() {
				public void visitSessionInfo(final SessionInfo info) {
					// unused
				}
			});
			reader.setExecutionDataVisitor(new IExecutionDataVisitor() {
				public void visitClassExecution(final ExecutionData data) {
					decoded[0]++;
				}
			});
			reader.read();
			if (decoded[0] != hitClassCount) {
				throw new AssertionError("Expected " + hitClassCount
						+ " decoded classes, got " + decoded[0]);
			}
			return decoded[0];
		}

	}

	static void validateParameters(final int classCount,
			final int probesPerClass, final int hitClassCount) {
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
	}

	static boolean[][] populate(final RuntimeData data, final int classCount,
			final int probesPerClass) {
		final boolean[][] allProbes = new boolean[classCount][];
		for (int i = 0; i < classCount; i++) {
			final long classId = CLASS_ID_STRIDE * (i + 1L);
			final String className = "org/jacoco/benchmark/loaded/pkg"
					+ (i / 100) + "/LoadedClass" + i;
			allProbes[i] = data.getExecutionData(Long.valueOf(classId),
					className, probesPerClass).getProbes();
			data.recordProbeLayout(new ProbeLayoutInfo(classId, className,
					probesPerClass, 0, EntryProbePolicy.NONE,
					ProbeLayoutInfo.CURRENT_FINGERPRINT_VERSION,
					String.format("%064x", Long.valueOf(i + 1L))));
		}
		return allProbes;
	}

	static void markSpreadHits(final boolean[][] allProbes,
			final int classCount, final int hitClassCount) {
		for (int i = 0; i < hitClassCount; i++) {
			final int idx = (int) ((long) i * classCount / hitClassCount);
			allProbes[idx][0] = true;
			if (allProbes[idx].length > 1) {
				allProbes[idx][allProbes[idx].length / 2] = true;
			}
		}
	}

	/**
	 * Parent-last class loader for {@code org.jacoco.*} that throws
	 * {@link AssertionError} if any {@code .exec} codec class is loaded.
	 */
	static final class BlockingExecCodecClassLoader extends ClassLoader {

		private final ClassLoader resourceSource;

		BlockingExecCodecClassLoader(final ClassLoader resourceSource) {
			super(ClassLoader.getPlatformClassLoader());
			this.resourceSource = resourceSource;
		}

		@Override
		protected Class<?> loadClass(final String name, final boolean resolve)
				throws ClassNotFoundException {
			synchronized (getClassLoadingLock(name)) {
				Class<?> loaded = findLoadedClass(name);
				if (loaded != null) {
					if (resolve) {
						resolveClass(loaded);
					}
					return loaded;
				}
				if (FORBIDDEN_EXEC_CODEC_CLASSES.contains(name)) {
					throw new AssertionError(
							"Forbidden .exec codec class loaded on SPI path: "
									+ name);
				}
				if (name.startsWith("org.jacoco.")) {
					loaded = defineFromResource(name);
					if (resolve) {
						resolveClass(loaded);
					}
					return loaded;
				}
				try {
					loaded = super.loadClass(name, resolve);
					return loaded;
				} catch (final ClassNotFoundException e) {
					return resourceSource.loadClass(name);
				}
			}
		}

		@Override
		protected URL findResource(final String name) {
			return resourceSource.getResource(name);
		}

		@Override
		protected Enumeration<URL> findResources(final String name)
				throws IOException {
			return resourceSource.getResources(name);
		}

		private Class<?> defineFromResource(final String name)
				throws ClassNotFoundException {
			final String path = name.replace('.', '/') + ".class";
			try (InputStream in = resourceSource.getResourceAsStream(path)) {
				if (in == null) {
					throw new ClassNotFoundException(name);
				}
				final ByteArrayOutputStream out = new ByteArrayOutputStream();
				final byte[] buffer = new byte[4096];
				int read;
				while ((read = in.read(buffer)) != -1) {
					out.write(buffer, 0, read);
				}
				final byte[] bytes = out.toByteArray();
				return defineClass(name, bytes, 0, bytes.length);
			} catch (final IOException e) {
				throw new ClassNotFoundException(name, e);
			}
		}

	}

}
