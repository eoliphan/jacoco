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
 * Runtime-retained Kotlin annotation whose simple name contains `Generated`,
 * triggering `AnnotationGeneratedFilter` under `STANDARD` while being retained
 * under `TIA_SAFE`.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class KotlinGenerated

/**
 * Source-retention Kotlin annotation discarded before bytecode generation. Any
 * dependency on this annotation is a selector responsibility.
 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class KotlinSourceMarker

@KotlinGenerated
fun kotlinGeneratedTransform(value: Int): Int {
    return if (value > 0) value * 4 + 1 else -value
}

@KotlinSourceMarker
fun kotlinSourceMarkedTransform(value: Int): Int {
    return value + 19
}
