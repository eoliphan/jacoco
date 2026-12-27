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
 * Kotlin non-inlined runtime constant initialized during `<clinit>` and
 * observed by runtime probes on access.
 */
object KotlinRuntimeConstants {
    val runtimeOffset: Int = computeInitialOffset()

    private fun computeInitialOffset(): Int {
        val base = 9
        return base * 3 + 2
    }
}
