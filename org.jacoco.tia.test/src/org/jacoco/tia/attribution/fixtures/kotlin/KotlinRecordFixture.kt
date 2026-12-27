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
 * Kotlin JVM record fixture (`@JvmRecord data class`) exercising record
 * boilerplate (filtered under `STANDARD`, retained under `TIA_SAFE`) alongside
 * a custom method.
 */
@JvmRecord
data class KotlinMetricRecord(val key: String, val score: Int) {

    fun weightedScore(weight: Int): Int {
        if (weight <= 0) {
            return 0
        }
        return score * weight
    }

    fun untouchedLabel(): String {
        return "$key=$score"
    }
}
