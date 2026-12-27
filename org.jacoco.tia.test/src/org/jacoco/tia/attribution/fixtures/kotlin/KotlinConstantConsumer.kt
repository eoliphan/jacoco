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
 * Kotlin consumer comparing compile-time inlined `const val` dependencies
 * (selector responsibility) against non-inlined runtime `val` dependencies.
 */
fun applyKotlinInlinedMultiplier(value: Int): String {
    val product = value * KotlinInlinedConstants.INLINED_MULTIPLIER
    return "${KotlinInlinedConstants.INLINED_TAG}:$product"
}

fun applyKotlinRuntimeOffset(value: Int): Int {
    return value + KotlinRuntimeConstants.runtimeOffset
}
