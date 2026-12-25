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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataReader;
import org.jacoco.core.data.ExecutionDataWriter;
import org.jacoco.core.data.IExecutionDataVisitor;
import org.jacoco.core.data.ISessionInfoVisitor;
import org.jacoco.core.data.SessionInfo;
import org.junit.Test;

/**
 * Concurrency regression tests for {@link RuntimeData}. Records current stock
 * behavior under concurrent lookups, probe writes, session ID changes,
 * collections with reset, and standalone resets without claiming lossless
 * collection during racing writes (ADR-0011).
 */
public class RuntimeDataConcurrencyTest {

	private static final int WORKER_COUNT = 16;

	private static final int HOT_CLASS_COUNT = 64;

	private static final int CLASS_COUNT = 256;

	private static final long CLASS_ID_BASE = 0x10000000L;

	private static final String CLASS_NAME_PREFIX = "org/jacoco/core/runtime/ConcurrentTarget";

	private static final String SESSION_PREFIX = "session-";

	private static final int MIXED_ITERATIONS_PER_WORKER = 512;

	private static final int ROLE_ITERATIONS_PER_WORKER = 640;

	private static final long TIMEOUT_SECONDS = 30L;

	private static final int[] PROBE_COUNTS = new int[] { 0, 1, 2, 7, 8, 9, 16,
			32, 64, 129 };

	@Test
	public void should_handle_concurrent_lookup_probe_writes_session_updates_collect_with_reset_and_reset()
			throws Exception {
		final RuntimeData data = new RuntimeData();
		final AtomicInteger lookups = new AtomicInteger();
		final AtomicInteger probeWrites = new AtomicInteger();
		final AtomicInteger sessionUpdates = new AtomicInteger();
		final AtomicInteger collectWithResets = new AtomicInteger();
		final AtomicInteger resets = new AtomicInteger();

		final WorkerTask[] tasks = new WorkerTask[WORKER_COUNT];
		for (int i = 0; i < WORKER_COUNT; i++) {
			tasks[i] = new WorkerTask() {
				public void run(final int workerId, final long deadlineNanos) {
					final boolean[][] cachedProbes = new boolean[CLASS_COUNT][];
					for (int iter = 0; iter < MIXED_ITERATIONS_PER_WORKER; iter++) {
						assertWithinDeadline(deadlineNanos,
								"mixed worker " + workerId);

						final int classIndex = selectClassIndex(workerId, iter,
								MIXED_ITERATIONS_PER_WORKER);
						final boolean[] probes = lookupProbes(data, classIndex,
								(workerId + iter) % 3);
						if (cachedProbes[classIndex] != null) {
							assertSame(cachedProbes[classIndex], probes);
						}
						cachedProbes[classIndex] = probes;
						lookups.incrementAndGet();

						if (probes.length > 0) {
							probes[(workerId + iter) % probes.length] = true;
							probeWrites.incrementAndGet();
						}

						final int cachedIndex = (classIndex + 1) % CLASS_COUNT;
						final boolean[] cached = cachedProbes[cachedIndex];
						if (cached != null && cached.length > 0) {
							cached[iter % cached.length] = true;
							probeWrites.incrementAndGet();
						}

						if ((workerId + iter) % 3 == 0) {
							data.setSessionId(
									SESSION_PREFIX + workerId + "-" + iter);
							assertValidSessionId(data.getSessionId());
							sessionUpdates.incrementAndGet();
						}

						if ((workerId + iter) % 5 == 0) {
							final ValidatingCollector collector = new ValidatingCollector();
							data.collect(collector, collector, true);
							collector.assertValid();
							collectWithResets.incrementAndGet();
						}

						if ((workerId + iter) % 7 == 0) {
							data.reset();
							resets.incrementAndGet();
						}
					}
				}
			};
		}

		runConcurrently(tasks, TIMEOUT_SECONDS);

		assertTrue(lookups.get() > 0);
		assertTrue(probeWrites.get() > 0);
		assertTrue(sessionUpdates.get() > 0);
		assertTrue(collectWithResets.get() > 0);
		assertTrue(resets.get() > 0);

		data.reset();
		assertQuiescentNoHits(data, CLASS_COUNT);
	}

	@Test
	public void should_handle_dedicated_concurrent_writers_collectors_and_resetters()
			throws Exception {
		final RuntimeData data = new RuntimeData();
		final AtomicInteger lookups = new AtomicInteger();
		final AtomicInteger probeWrites = new AtomicInteger();
		final AtomicInteger sessionUpdates = new AtomicInteger();
		final AtomicInteger collectWithResets = new AtomicInteger();
		final AtomicInteger resets = new AtomicInteger();

		final WorkerTask[] tasks = new WorkerTask[WORKER_COUNT];
		for (int i = 0; i < WORKER_COUNT; i++) {
			if (i < 4) {
				// Lookup + probe write workers
				tasks[i] = new WorkerTask() {
					public void run(final int workerId,
							final long deadlineNanos) {
						for (int iter = 0; iter < ROLE_ITERATIONS_PER_WORKER; iter++) {
							assertWithinDeadline(deadlineNanos,
									"lookup worker " + workerId);
							final int classIndex = selectClassIndex(workerId,
									iter, ROLE_ITERATIONS_PER_WORKER);
							final boolean[] probes = lookupProbes(data,
									classIndex, iter % 3);
							lookups.incrementAndGet();
							if (probes.length > 0) {
								probes[(workerId + iter)
										% probes.length] = true;
								probeWrites.incrementAndGet();
							}
						}
					}
				};
			} else if (i < 8) {
				// Cached-array probe writer workers racing without store lock
				tasks[i] = new WorkerTask() {
					public void run(final int workerId,
							final long deadlineNanos) {
						final boolean[][] cached = new boolean[HOT_CLASS_COUNT][];
						for (int c = 0; c < HOT_CLASS_COUNT; c++) {
							cached[c] = lookupProbes(data, c, 0);
							lookups.incrementAndGet();
						}
						for (int iter = 0; iter < ROLE_ITERATIONS_PER_WORKER; iter++) {
							assertWithinDeadline(deadlineNanos,
									"cached-writer worker " + workerId);
							for (int c = 0; c < HOT_CLASS_COUNT; c++) {
								final boolean[] probes = cached[c];
								if (probes.length > 0) {
									probes[(workerId + iter)
											% probes.length] = true;
									probeWrites.incrementAndGet();
								}
							}
						}
					}
				};
			} else if (i < 10) {
				// Session ID update workers
				tasks[i] = new WorkerTask() {
					public void run(final int workerId,
							final long deadlineNanos) {
						for (int iter = 0; iter < ROLE_ITERATIONS_PER_WORKER; iter++) {
							assertWithinDeadline(deadlineNanos,
									"session worker " + workerId);
							data.setSessionId(
									SESSION_PREFIX + workerId + "-" + iter);
							assertValidSessionId(data.getSessionId());
							sessionUpdates.incrementAndGet();
						}
					}
				};
			} else if (i < 14) {
				// Collect-with-Reset workers using ExecutionDataWriter
				// round-trip
				tasks[i] = new WorkerTask() {
					public void run(final int workerId,
							final long deadlineNanos) throws IOException {
						for (int iter = 0; iter < ROLE_ITERATIONS_PER_WORKER
								/ 2; iter++) {
							assertWithinDeadline(deadlineNanos,
									"collector worker " + workerId);
							final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
							final ExecutionDataWriter writer = new ExecutionDataWriter(
									buffer);
							data.collect(writer, writer, true);
							writer.flush();

							final ValidatingCollector collector = new ValidatingCollector();
							final ExecutionDataReader reader = new ExecutionDataReader(
									new ByteArrayInputStream(
											buffer.toByteArray()));
							reader.setSessionInfoVisitor(collector);
							reader.setExecutionDataVisitor(collector);
							assertFalse(reader.read());
							collector.assertValid();
							collectWithResets.incrementAndGet();
						}
					}
				};
			} else {
				// Standalone Reset workers
				tasks[i] = new WorkerTask() {
					public void run(final int workerId,
							final long deadlineNanos) {
						for (int iter = 0; iter < ROLE_ITERATIONS_PER_WORKER; iter++) {
							assertWithinDeadline(deadlineNanos,
									"reset worker " + workerId);
							data.reset();
							resets.incrementAndGet();
						}
					}
				};
			}
		}

		runConcurrently(tasks, TIMEOUT_SECONDS);

		assertTrue(lookups.get() > 0);
		assertTrue(probeWrites.get() > 0);
		assertTrue(sessionUpdates.get() > 0);
		assertTrue(collectWithResets.get() > 0);
		assertTrue(resets.get() > 0);

		data.reset();
		assertQuiescentNoHits(data, CLASS_COUNT);
	}

	private static boolean[] lookupProbes(final RuntimeData data,
			final int classIndex, final int mode) {
		final Long id = Long.valueOf(classId(classIndex));
		final String name = className(classIndex);
		final int probeCount = probeCount(classIndex);
		final boolean[] probes;
		if (mode == 0) {
			final ExecutionData ed = data.getExecutionData(id, name,
					probeCount);
			assertNotNull(ed);
			assertEquals(id.longValue(), ed.getId());
			assertEquals(name, ed.getName());
			probes = ed.getProbes();
		} else if (mode == 1) {
			final Object[] args = new Object[] { id, name,
					Integer.valueOf(probeCount) };
			data.getProbes(args);
			probes = (boolean[]) args[0];
		} else {
			final Object[] args = new Object[] { id, name,
					Integer.valueOf(probeCount) };
			data.equals(args);
			probes = (boolean[]) args[0];
		}
		assertNotNull(probes);
		assertEquals(probeCount, probes.length);
		return probes;
	}

	private static void runConcurrently(final WorkerTask[] tasks,
			final long timeoutSeconds) throws InterruptedException {
		assertEquals(WORKER_COUNT, tasks.length);

		final CountDownLatch ready = new CountDownLatch(tasks.length);
		final CountDownLatch start = new CountDownLatch(1);
		final ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<Throwable>();
		final long deadlineNanos = System.nanoTime()
				+ TimeUnit.SECONDS.toNanos(timeoutSeconds);
		final Thread[] workers = new Thread[tasks.length];

		for (int i = 0; i < tasks.length; i++) {
			final int workerIndex = i;
			final WorkerTask task = tasks[i];
			final Thread worker = new Thread(new Runnable() {
				public void run() {
					try {
						ready.countDown();
						final long waitNanos = deadlineNanos
								- System.nanoTime();
						if (waitNanos <= 0L || !start.await(waitNanos,
								TimeUnit.NANOSECONDS)) {
							errors.add(new AssertionError("Worker "
									+ workerIndex
									+ " timed out waiting for start signal"));
							return;
						}
						task.run(workerIndex, deadlineNanos);
					} catch (final Throwable t) {
						errors.add(t);
					}
				}
			}, "runtime-data-worker-" + workerIndex);
			worker.setDaemon(true);
			worker.setUncaughtExceptionHandler(
					new Thread.UncaughtExceptionHandler() {
						public void uncaughtException(final Thread t,
								final Throwable e) {
							errors.add(e);
						}
					});
			workers[workerIndex] = worker;
		}

		try {
			for (final Thread worker : workers) {
				worker.start();
			}

			final long readyWaitNanos = deadlineNanos - System.nanoTime();
			if (readyWaitNanos <= 0L
					|| !ready.await(readyWaitNanos, TimeUnit.NANOSECONDS)) {
				fail("Timed out waiting for workers to become ready: "
						+ describeAliveWorkers(workers));
			}

			start.countDown();

			for (final Thread worker : workers) {
				final long remainingNanos = deadlineNanos - System.nanoTime();
				if (remainingNanos > 0L) {
					final long millis = remainingNanos / 1000000L;
					final int nanos = (int) (remainingNanos % 1000000L);
					worker.join(millis, nanos);
				}
				if (worker.isAlive()) {
					fail("Timed out waiting for workers to finish (possible deadlock): "
							+ describeAliveWorkers(workers));
				}
			}
		} finally {
			start.countDown();
			for (final Thread worker : workers) {
				if (worker != null && worker.isAlive()) {
					worker.interrupt();
				}
			}
		}

		if (!errors.isEmpty()) {
			final Throwable first = errors.peek();
			final AssertionError failure = new AssertionError(
					errors.size() + " worker failure(s); first: " + first);
			failure.initCause(first);
			throw failure;
		}
	}

	private static void assertQuiescentNoHits(final RuntimeData data,
			final int expectedClassCount) throws IOException {
		final QuiescentNoHitsCollector directCollector = new QuiescentNoHitsCollector();
		data.collect(directCollector, directCollector, false);
		directCollector.assertValid(expectedClassCount);

		final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		final ExecutionDataWriter writer = new ExecutionDataWriter(buffer);
		data.collect(writer, writer, false);
		writer.flush();

		final QuiescentNoHitsCollector serializedCollector = new QuiescentNoHitsCollector();
		final ExecutionDataReader reader = new ExecutionDataReader(
				new ByteArrayInputStream(buffer.toByteArray()));
		reader.setSessionInfoVisitor(serializedCollector);
		reader.setExecutionDataVisitor(serializedCollector);
		assertFalse(reader.read());
		serializedCollector.assertValid(0);
	}

	private static void assertWithinDeadline(final long deadlineNanos,
			final String workerLabel) {
		if (deadlineNanos - System.nanoTime() <= 0L) {
			fail("Timed out during execution in " + workerLabel);
		}
	}

	private static void assertValidSessionId(final String sessionId) {
		assertNotNull("Session ID must not be null", sessionId);
		assertTrue("Unexpected session ID: " + sessionId,
				"<none>".equals(sessionId)
						|| sessionId.startsWith(SESSION_PREFIX));
	}

	private static int selectClassIndex(final int workerId, final int iter,
			final int totalIterations) {
		final int dynamicClassCount = CLASS_COUNT - HOT_CLASS_COUNT;
		if (iter % 2 == 0) {
			return (workerId * 7 + iter / 2) % HOT_CLASS_COUNT;
		}
		final int step = iter / 2;
		final int dynamicIndex = (int) (((long) step * dynamicClassCount)
				/ (totalIterations / 2));
		return HOT_CLASS_COUNT + Math.min(dynamicClassCount - 1, dynamicIndex);
	}

	private static long classId(final int classIndex) {
		return CLASS_ID_BASE + classIndex;
	}

	private static String className(final int classIndex) {
		return CLASS_NAME_PREFIX + classIndex;
	}

	private static int probeCount(final int classIndex) {
		return PROBE_COUNTS[classIndex % PROBE_COUNTS.length];
	}

	private static String describeAliveWorkers(final Thread[] workers) {
		final StringBuilder sb = new StringBuilder();
		for (final Thread worker : workers) {
			if (worker != null && worker.isAlive()) {
				if (sb.length() > 0) {
					sb.append("; ");
				}
				sb.append(worker.getName()).append('[')
						.append(worker.getState()).append(']');
				final StackTraceElement[] stack = worker.getStackTrace();
				if (stack.length > 0) {
					sb.append(" at ").append(stack[0]);
				}
			}
		}
		return sb.toString();
	}

	private interface WorkerTask {
		void run(int workerId, long deadlineNanos) throws Exception;
	}

	private static final class ValidatingCollector
			implements IExecutionDataVisitor, ISessionInfoVisitor {

		private int sessionInfoCount;

		private final Set<Long> visitedIds = new HashSet<Long>();

		public void visitSessionInfo(final SessionInfo info) {
			assertNotNull(info);
			assertValidSessionId(info.getId());
			sessionInfoCount++;
		}

		public void visitClassExecution(final ExecutionData data) {
			assertNotNull(data);
			final long id = data.getId();
			final long offset = id - CLASS_ID_BASE;
			assertTrue("Unexpected class ID: " + id,
					offset >= 0L && offset < CLASS_COUNT);
			final int classIndex = (int) offset;
			assertTrue("Duplicate class ID in single collection: " + id,
					visitedIds.add(Long.valueOf(id)));
			assertEquals(className(classIndex), data.getName());
			assertNotNull(data.getProbes());
			assertEquals(probeCount(classIndex), data.getProbes().length);
			// Exercise probe array read without asserting hit preservation
			// during racing writes (ADR-0011).
			data.hasHits();
		}

		public void assertValid() {
			assertEquals("Expected one session info per collection", 1,
					sessionInfoCount);
		}
	}

	private static final class QuiescentNoHitsCollector
			implements IExecutionDataVisitor, ISessionInfoVisitor {

		private int sessionInfoCount;

		private final Set<Long> visitedIds = new HashSet<Long>();

		public void visitSessionInfo(final SessionInfo info) {
			assertNotNull(info);
			assertValidSessionId(info.getId());
			sessionInfoCount++;
		}

		public void visitClassExecution(final ExecutionData data) {
			assertNotNull(data);
			final long id = data.getId();
			final long offset = id - CLASS_ID_BASE;
			assertTrue("Unexpected class ID: " + id,
					offset >= 0L && offset < CLASS_COUNT);
			final int classIndex = (int) offset;
			assertTrue("Duplicate class ID in quiescent collection: " + id,
					visitedIds.add(Long.valueOf(id)));
			assertEquals(className(classIndex), data.getName());
			final boolean[] probes = data.getProbes();
			assertNotNull(probes);
			assertEquals(probeCount(classIndex), probes.length);
			assertFalse(
					"Expected no hits after final reset for " + data.getName(),
					data.hasHits());
			for (int i = 0; i < probes.length; i++) {
				assertFalse("Expected probe " + i
						+ " to be false after final reset for "
						+ data.getName(), probes[i]);
			}
		}

		public void assertValid(final int expectedClassCount) {
			assertEquals("Expected one session info in quiescent collection", 1,
					sessionInfoCount);
			assertEquals(expectedClassCount, visitedIds.size());
		}
	}

}
