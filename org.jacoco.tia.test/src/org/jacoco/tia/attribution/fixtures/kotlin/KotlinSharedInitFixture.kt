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

/**
 * Kotlin fixture exercising shared initialization (`<clinit>` on object init
 * and container setup) separate from per-test methods.
 */
object KotlinSharedInitFixture {

    private val sharedEntries: Map<Int, String> = seedInitialEntries()

    private var containerSeed: Int = 0

    private fun seedInitialEntries(): Map<Int, String> {
        val entries = HashMap<Int, String>()
        entries[1] = "kt-alpha"
        entries[2] = "kt-beta"
        return entries
    }

    @JvmStatic
    fun prepareContainerSetup(seed: Int) {
        containerSeed = seed * 10
    }

    @JvmStatic
    fun readForConsumerA(key: Int): String {
        val value = sharedEntries[key] ?: "missing"
        return "KA:$value:$containerSeed"
    }

    @JvmStatic
    fun readForConsumerB(key: Int): String {
        val value = sharedEntries[key] ?: "missing"
        return "KB:$value:$containerSeed"
    }
}
