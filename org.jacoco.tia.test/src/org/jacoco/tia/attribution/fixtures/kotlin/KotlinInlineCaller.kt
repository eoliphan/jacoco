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
 * Kotlin caller invoking cross-class `inline` functions from
 * `KotlinInlineCallee.kt`, alongside a non-inlined method for isolation checks.
 */
fun runKotlinInlinedPipeline(input: Int): Int {
    val scaled = inlineScale(input) { it + 3 }
    return inlineClamp(scaled, 25)
}

fun runKotlinNonInlinedPath(input: Int): Int {
    val shifted = input + 11
    return shifted * 2
}
