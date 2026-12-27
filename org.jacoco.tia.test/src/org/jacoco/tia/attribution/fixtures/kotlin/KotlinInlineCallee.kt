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
 * Cross-class Kotlin `inline` callee whose original source lines are inlined
 * into callers and attributed via SMAP fragments rather than caller lines.
 */
inline fun inlineScale(value: Int, transform: (Int) -> Int): Int {
    val doubled = value * 2
    return transform(doubled)
}

@Suppress("NOTHING_TO_INLINE") inline fun inlineClamp(value: Int, limit: Int): Int {
    if (value > limit) {
        return limit
    }
    return value
}
