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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.data.SessionInfoStore;
import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.test.TargetLoader;
import org.junit.Before;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Unit and concurrency tests for
 * {@link RuntimeData#collectHitsAndReset(IExecutionDataVisitor, ISessionInfoVisitor)}
 * and thread-safe {@link RuntimeData#setSessionId(String)} visibility.
 */
public class RuntimeDataCollectHitsAndResetTest {

	private static final long TIMEOUT_SECONDS = 5L;

	private RuntimeData data;

	@Before
	public void setup() {
		data = new RuntimeData();
	}

	@Test
	public void should_deliver_session_info_and_zero_classes_when_empty_or_cold() {
		data.setSessionId("cold-session");
		final boolean[] emptyProbes = data
				.getExecutionData(Long.valueOf(100L), "EmptyTarget", 0)
				.getProbes();
		final boolean[] coldProbes = data
				.getExecutionData(Long.valueOf(101L), "ColdTarget", 16)
				.getProbes();

		final ExecutionDataStore consumerStore = new ExecutionDataStore();
		final SessionInfoStore sessions = new SessionInfoStore();
		data.collectHitsAndReset(consumerStore, sessions);

		assertTrue(consumerStore.getContents().isEmpty());
		assertEquals(1, sessions.getInfos().size());
		assertEquals("cold-session", sessions.getInfos().get(0).getId());
		assertSame(emptyProbes,
				data.getExecutionData(Long.valueOf(100L), "EmptyTarget", 0)
						.getProbes());
		assertSame(coldProbes,
				data.getExecutionData(Long.valueOf(101L), "ColdTarget", 16)
						.getProbes());
	}

	@Test
	public void should_keep_retained_snapshots_unchanged_after_later_writes_and_resets() {
		data.setSessionId("session-1");
		final boolean[] hotProbes = data
				.getExecutionData(Long.valueOf(200L), "HotTarget", 4)
				.getProbes();
		final boolean[] coldProbes = data
				.getExecutionData(Long.valueOf(201L), "ColdTarget", 4)
				.getProbes();
		hotProbes[0] = true;
		hotProbes[2] = true;

		// ExecutionDataStore retains the delivered ExecutionData directly
		// without copying; collectHitsAndReset must hand it an independent
		// snapshot.
		final ExecutionDataStore retainedStore = new ExecutionDataStore();
		final SessionInfoStore retainedSessions = new SessionInfoStore();
		data.collectHitsAndReset(retainedStore, retainedSessions);

		assertEquals(1, retainedStore.getContents().size());
		assertNull(retainedStore.get(201L));
		final ExecutionData retained = retainedStore.get(200L);
		assertNotNull(retained);
		assertEquals("HotTarget", retained.getName());
		assertArrayEquals(new boolean[] { true, false, true, false },
				retained.getProbes());
		assertNotSame(hotProbes, retained.getProbes());

		// Live arrays keep their identity and hot array is cleared in place.
		assertSame(hotProbes,
				data.getExecutionData(Long.valueOf(200L), "HotTarget", 4)
						.getProbes());
		assertSame(coldProbes,
				data.getExecutionData(Long.valueOf(201L), "ColdTarget", 4)
						.getProbes());
		assertArrayEquals(new boolean[] { false, false, false, false },
				hotProbes);

		// Later writes, standalone reset, and another fused collection must not
		// change the retained snapshot.
		hotProbes[1] = true;
		hotProbes[3] = true;
		data.reset();
		hotProbes[3] = true;
		final ExecutionDataStore secondStore = new ExecutionDataStore();
		final SessionInfoStore secondSessions = new SessionInfoStore();
		data.collectHitsAndReset(secondStore, secondSessions);

		assertArrayEquals(new boolean[] { true, false, true, false },
				retained.getProbes());
		assertArrayEquals(new boolean[] { false, false, false, true },
				secondStore.get(200L).getProbes());
		assertEquals("session-1", retainedSessions.getInfos().get(0).getId());
	}

	@Test
	public void should_capture_session_info_with_snapshot_before_callbacks() {
		data.setSessionId("session-before");
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(300L), "SessionTarget", 2)
				.getProbes();
		probes[0] = true;

		final List<SessionInfo> deliveredSessions = new ArrayList<SessionInfo>();
		final List<ExecutionData> deliveredData = new ArrayList<ExecutionData>();

		data.collectHitsAndReset(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData ed) {
				deliveredData.add(ed);
			}
		}, new ISessionInfoVisitor() {
			public void visitSessionInfo(final SessionInfo info) {
				data.setSessionId("session-after");
				deliveredSessions.add(info);
			}
		});

		assertEquals(1, deliveredSessions.size());
		assertEquals("session-before", deliveredSessions.get(0).getId());
		assertEquals(1, deliveredData.size());
		assertEquals("session-after", data.getSessionId());

		// Next collection reflects the updated session ID and starts at or
		// after the previous dump timestamp.
		final SessionInfoStore nextSessions = new SessionInfoStore();
		data.collectHitsAndReset(new ExecutionDataStore(), nextSessions);
		assertEquals(1, nextSessions.getInfos().size());
		final SessionInfo nextInfo = nextSessions.getInfos().get(0);
		assertEquals("session-after", nextInfo.getId());
		assertTrue(nextInfo.getStartTimeStamp() >= deliveredSessions.get(0)
				.getDumpTimeStamp());
	}

	@Test
	public void should_reject_null_visitors_and_null_session_id_without_clearing_probes() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(400L), "GuardTarget", 2)
				.getProbes();
		probes[0] = true;

		try {
			data.collectHitsAndReset(null, new SessionInfoStore());
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		assertTrue(probes[0]);

		try {
			data.collectHitsAndReset(new ExecutionDataStore(), null);
			fail("NullPointerException expected");
		} catch (final NullPointerException expected) {
			// expected
		}
		assertTrue(probes[0]);

		data.setSessionId(null);
		try {
			data.collectHitsAndReset(new ExecutionDataStore(),
					new SessionInfoStore());
			fail("IllegalArgumentException expected");
		} catch (final IllegalArgumentException expected) {
			// expected
		}
		assertTrue(probes[0]);
	}

	@Test
	public void should_run_execution_data_callbacks_outside_store_lock()
			throws Exception {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(500L), "BlockedTarget", 2)
				.getProbes();
		probes[1] = true;

		final CountDownLatch consumerEntered = new CountDownLatch(1);
		final CountDownLatch allowConsumerToFinish = new CountDownLatch(1);
		final ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			final Future<Void> collectionFuture = executor
					.submit(new Callable<Void>() {
						public Void call() throws Exception {
							data.collectHitsAndReset(
									new IExecutionDataVisitor() {
										public void visitClassExecution(
												final ExecutionData ed) {
											consumerEntered.countDown();
											try {
												assertTrue(
														"Timed out waiting to unblock consumer",
														allowConsumerToFinish
																.await(TIMEOUT_SECONDS,
																		TimeUnit.SECONDS));
											} catch (final InterruptedException e) {
												Thread.currentThread()
														.interrupt();
												throw new AssertionError(e);
											}
										}
									}, new SessionInfoStore());
							return null;
						}
					});

			assertTrue("Consumer did not enter execution data callback",
					consumerEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

			// While consumer is blocked, another thread obtains ExecutionData
			// (simulating class loading) within a bounded time.
			final ExecutionData newlyLoaded = data.getExecutionData(
					Long.valueOf(501L), "LoadedWhileConsumerBlocked", 3);
			assertNotNull(newlyLoaded);
			assertEquals(3, newlyLoaded.getProbes().length);
			assertFalse(
					"Collection should still be blocked in consumer callback",
					collectionFuture.isDone());

			allowConsumerToFinish.countDown();
			collectionFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		} finally {
			allowConsumerToFinish.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	public void should_run_session_info_callback_outside_store_lock()
			throws Exception {
		final CountDownLatch consumerEntered = new CountDownLatch(1);
		final CountDownLatch allowConsumerToFinish = new CountDownLatch(1);
		final ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			final Future<Void> collectionFuture = executor
					.submit(new Callable<Void>() {
						public Void call() {
							data.collectHitsAndReset(new ExecutionDataStore(),
									new ISessionInfoVisitor() {
										public void visitSessionInfo(
												final SessionInfo info) {
											consumerEntered.countDown();
											try {
												assertTrue(
														"Timed out waiting to unblock session consumer",
														allowConsumerToFinish
																.await(TIMEOUT_SECONDS,
																		TimeUnit.SECONDS));
											} catch (final InterruptedException e) {
												Thread.currentThread()
														.interrupt();
												throw new AssertionError(e);
											}
										}
									});
							return null;
						}
					});

			assertTrue("Consumer did not enter session info callback",
					consumerEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

			final ExecutionData newlyLoaded = data.getExecutionData(
					Long.valueOf(502L), "LoadedDuringSessionCallback", 2);
			assertNotNull(newlyLoaded);
			assertEquals(2, newlyLoaded.getProbes().length);
			assertFalse(
					"Collection should still be blocked in session callback",
					collectionFuture.isDone());

			allowConsumerToFinish.countDown();
			collectionFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		} finally {
			allowConsumerToFinish.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	public void should_allow_reentrant_lookup_from_consumer_callback() {
		final boolean[] probes = data
				.getExecutionData(Long.valueOf(600L), "InitialClass", 2)
				.getProbes();
		probes[0] = true;

		final AtomicReference<ExecutionData> loadedInCallback = new AtomicReference<ExecutionData>();
		data.collectHitsAndReset(new IExecutionDataVisitor() {
			public void visitClassExecution(final ExecutionData ed) {
				loadedInCallback.set(data.getExecutionData(Long.valueOf(601L),
						"LoadedInCallback", 4));
			}
		}, new SessionInfoStore());

		assertNotNull(loadedInCallback.get());
		assertEquals("LoadedInCallback", loadedInCallback.get().getName());
	}

	@Test
	public void should_publish_session_id_changes_across_threads()
			throws Exception {
		data.setSessionId("initial-session");
		final CountDownLatch readerStarted = new CountDownLatch(1);
		final ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			final Future<String> readerFuture = executor
					.submit(new Callable<String>() {
						public String call() {
							readerStarted.countDown();
							final long deadline = System.nanoTime()
									+ TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
							while (System.nanoTime() < deadline) {
								final String id = data.getSessionId();
								if ("updated-session".equals(id)) {
									final SessionInfoStore sessions = new SessionInfoStore();
									data.collectHitsAndReset(
											new ExecutionDataStore(), sessions);
									return sessions.getInfos().get(0).getId();
								}
							}
							return data.getSessionId();
						}
					});

			assertTrue(readerStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
			data.setSessionId("updated-session");
			assertEquals("updated-session",
					readerFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	public void should_preserve_legacy_collect_behavior_alongside_fused_path() {
		final boolean[] hotProbes = data
				.getExecutionData(Long.valueOf(700L), "LegacyHot", 2)
				.getProbes();
		final boolean[] coldProbes = data
				.getExecutionData(Long.valueOf(701L), "LegacyCold", 2)
				.getProbes();
		hotProbes[0] = true;

		final TestStorage legacyStorage = new TestStorage();
		data.collect(legacyStorage, legacyStorage, false);
		legacyStorage.assertSize(2);
		legacyStorage.assertData(700L, hotProbes);
		legacyStorage.assertData(701L, coldProbes);
		assertTrue(hotProbes[0]);

		final ExecutionDataStore fusedStore = new ExecutionDataStore();
		data.collectHitsAndReset(fusedStore, new SessionInfoStore());
		assertEquals(1, fusedStore.getContents().size());
		assertNotSame(hotProbes, fusedStore.get(700L).getProbes());
		assertFalse(hotProbes[0]);
		assertNull(fusedStore.get(701L));
	}

	@Test
	public void should_keep_retained_snapshots_stable_under_concurrent_writes_and_resets()
			throws Exception {
		final int classCount = 32;
		final boolean[][] liveArrays = new boolean[classCount][];
		for (int i = 0; i < classCount; i++) {
			liveArrays[i] = data.getExecutionData(Long.valueOf(800L + i),
					"ConcurrentSnapshotTarget" + i, 32).getProbes();
		}

		final AtomicBoolean stop = new AtomicBoolean(false);
		final CountDownLatch writerReady = new CountDownLatch(1);
		final ConcurrentLinkedQueue<RetainedPair> retained = new ConcurrentLinkedQueue<RetainedPair>();
		final ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			final Future<Void> writer = pool.submit(new Callable<Void>() {
				public Void call() {
					int step = 0;
					while (!stop.get()) {
						final boolean[] probes = liveArrays[step % classCount];
						probes[step % probes.length] = true;
						if (step == 0) {
							writerReady.countDown();
						}
						if (step % 17 == 0) {
							data.setSessionId("concurrent-" + step);
						}
						step++;
					}
					return null;
				}
			});
			assertTrue(writerReady.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
			final Future<Void> resetter = pool.submit(new Callable<Void>() {
				public Void call() {
					while (!stop.get()) {
						data.reset();
					}
					return null;
				}
			});
			final Future<Integer> collector = pool
					.submit(new Callable<Integer>() {
						public Integer call() {
							final long deadline = System.nanoTime()
									+ TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
							int cycles = 0;
							while ((cycles < 150 || retained.isEmpty())
									&& System.nanoTime() < deadline) {
								data.collectHitsAndReset(
										new IExecutionDataVisitor() {
											public void visitClassExecution(
													final ExecutionData ed) {
												retained.add(new RetainedPair(
														ed, ed.getProbes()
																.clone()));
											}
										}, new ISessionInfoVisitor() {
											public void visitSessionInfo(
													final SessionInfo info) {
												assertNotNull(info.getId());
											}
										});
								cycles++;
							}
							return Integer.valueOf(cycles);
						}
					});

			assertTrue(collector.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
					.intValue() >= 150);
			stop.set(true);
			writer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
			resetter.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		} finally {
			stop.set(true);
			pool.shutdownNow();
		}

		assertFalse(
				"Expected at least one collected snapshot during concurrent stress",
				retained.isEmpty());

		// Final mutations and reset after threads stop must still leave every
		// retained snapshot identical to its delivery-time contents.
		for (int i = 0; i < classCount; i++) {
			Arrays.fill(liveArrays[i], true);
		}
		data.reset();

		for (final RetainedPair pair : retained) {
			assertArrayEquals(pair.expectedProbes, pair.delivered.getProbes());
		}
	}

	private static final class RetainedPair {
		final ExecutionData delivered;
		final boolean[] expectedProbes;

		RetainedPair(final ExecutionData delivered,
				final boolean[] expectedProbes) {
			this.delivered = delivered;
			this.expectedProbes = expectedProbes;
		}
	}

	@Test
	public void should_preserve_active_instrumented_frame_probe_array_across_collect_hits_and_reset()
			throws Exception {
		final LoggerRuntime runtime = new LoggerRuntime();
		runtime.startup(data);
		try {
			final String className = "org/jacoco/core/runtime/FusedActiveFrameTarget";
			final byte[] original = generateActiveFrameTargetBytes(className);
			final long classId = CRC64.classId(original);
			final byte[] instrumented = new Instrumenter(runtime)
					.instrument(original, className);

			final TargetLoader loader = new TargetLoader();
			final ActiveFrameTarget target = (ActiveFrameTarget) loader
					.add(className.replace('/', '.'), instrumented)
					.getDeclaredConstructor().newInstance();

			// Collect constructor hit
			final ExecutionDataStore initStore = new ExecutionDataStore();
			data.collectHitsAndReset(initStore, new SessionInfoStore());
			assertNotNull(initStore.get(classId));

			// Run method that triggers collectHitsAndReset mid-frame, then
			// executes a post-reset probe using its cached boolean[] local.
			final ExecutionDataStore midStore = new ExecutionDataStore();
			target.runAcrossReset(true, new Runnable() {
				public void run() {
					data.collectHitsAndReset(midStore, new SessionInfoStore());
				}
			});

			final ExecutionData midSnapshot = midStore.get(classId);
			assertNotNull(midSnapshot);
			final boolean[] midExpected = new boolean[] { false, false, true,
					false };
			assertArrayEquals(midExpected, midSnapshot.getProbes());

			// Post-reset probe hit must be recorded in the next collection, and
			// the earlier retained snapshot must remain unchanged.
			final ExecutionDataStore afterStore = new ExecutionDataStore();
			data.collectHitsAndReset(afterStore, new SessionInfoStore());
			final ExecutionData afterSnapshot = afterStore.get(classId);
			assertNotNull(afterSnapshot);
			assertArrayEquals(new boolean[] { false, false, false, true },
					afterSnapshot.getProbes());
			assertArrayEquals(midExpected, midSnapshot.getProbes());
		} finally {
			runtime.shutdown();
		}
	}

	private static byte[] generateActiveFrameTargetBytes(
			final String className) {
		final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
		writer.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC, className, null,
				"java/lang/Object",
				new String[] { Type.getInternalName(ActiveFrameTarget.class) });

		MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
				"()V", null, null);
		mv.visitCode();
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>",
				"()V", false);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "runAcrossReset",
				"(ZLjava/lang/Runnable;)V", null, null);
		mv.visitCode();
		final Label afterIf = new Label();
		mv.visitVarInsn(Opcodes.ILOAD, 1);
		mv.visitJumpInsn(Opcodes.IFEQ, afterIf);
		mv.visitInsn(Opcodes.NOP);
		mv.visitLabel(afterIf);
		mv.visitVarInsn(Opcodes.ALOAD, 2);
		mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/lang/Runnable", "run",
				"()V", true);
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();

		writer.visitEnd();
		return writer.toByteArray();
	}

	public interface ActiveFrameTarget {
		void runAcrossReset(boolean takeBranch, Runnable onReset);
	}

}
