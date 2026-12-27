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
 * Kotlin compile-time `const val` declarations inlined by `kotlinc` into
 * callers, leaving zero runtime probes in this class.
 */
object KotlinInlinedConstants {
    const val INLINED_MULTIPLIER: Int = 7
    const val INLINED_TAG: String = "KT_INLINED_V1"
}
