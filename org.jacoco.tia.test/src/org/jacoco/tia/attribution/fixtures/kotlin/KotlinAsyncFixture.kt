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
package org.jacoco.tia.attribution.fixtures.kotlin

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Kotlin fixture exercising both joined off-thread async work (directly
 * attributed at a quiescent boundary) and unjoined late work (attributed
 * conservatively as unresolved spillover).
 */
fun runKotlinJoinedAsync(input: Int): Int {
    val pool = Executors.newSingleThreadExecutor()
    try {
        val future = pool.submit(Callable { computeKotlinAsyncWork(input) })
        return future.get(10, TimeUnit.SECONDS)
    } finally {
        pool.shutdown()
        if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
            pool.shutdownNow()
        }
    }
}

fun launchKotlinUnjoinedLateWork(
    input: Int,
    releaseGate: CountDownLatch,
    completedLatch: CountDownLatch
): Thread {
    val startedLatch = CountDownLatch(1)
    val worker = Thread(
        {
            startedLatch.countDown()
            try {
                if (releaseGate.await(10, TimeUnit.SECONDS)) {
                    executeKotlinLateTask(input)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                completedLatch.countDown()
            }
        },
        "tia-kotlin-late-worker"
    )
    worker.isDaemon = true
    worker.start()
    try {
        if (!startedLatch.await(10, TimeUnit.SECONDS)) {
            throw IllegalStateException("Kotlin late worker thread did not start in time")
        }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
    }
    return worker
}
