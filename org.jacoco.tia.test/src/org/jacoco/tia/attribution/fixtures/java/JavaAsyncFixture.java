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
package org.jacoco.tia.attribution.fixtures.java;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Java fixture exercising both joined off-thread async work (directly
 * attributed at a quiescent boundary) and unjoined late work (attributed
 * conservatively as unresolved spillover).
 */
public final class JavaAsyncFixture {

	private JavaAsyncFixture() {
	}

	public static int runJoinedAsync(final int input) throws Exception {
		final ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			final Future<Integer> future = pool
					.submit(() -> JavaAsyncWorker.process(input));
			return future.get(10, TimeUnit.SECONDS);
		} finally {
			pool.shutdown();
			if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
				pool.shutdownNow();
			}
		}
	}

	public static Thread launchUnjoinedLateWork(final int input,
			final CountDownLatch releaseGate,
			final CountDownLatch completedLatch) {
		final CountDownLatch startedLatch = new CountDownLatch(1);
		final Thread worker = new Thread(() -> {
			startedLatch.countDown();
			try {
				if (releaseGate.await(10, TimeUnit.SECONDS)) {
					JavaLateSpilloverWorker.executeLateTask(input);
				}
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			} finally {
				completedLatch.countDown();
			}
		}, "tia-java-late-worker");
		worker.setDaemon(true);
		worker.start();
		try {
			if (!startedLatch.await(10, TimeUnit.SECONDS)) {
				throw new IllegalStateException(
						"Late worker thread did not start in time");
			}
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return worker;
	}

}
