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
package org.jacoco.tia.mutation;

import java.util.function.BiConsumer;

import org.jacoco.tia.attribution.fixtures.java.JavaAnnotatedFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaAsyncFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaConstantConsumer;
import org.jacoco.tia.attribution.fixtures.java.JavaImplicitExceptionFixture;
import org.jacoco.tia.attribution.fixtures.java.JavaOrderRecord;
import org.jacoco.tia.attribution.fixtures.java.JavaSharedInitFixture;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAnnotationsFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinAsyncFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinConstantConsumerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinImplicitExceptionFixtureKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinInlineCallerKt;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinMetricRecord;
import org.jacoco.tia.attribution.fixtures.kotlin.KotlinSharedInitFixture;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Self-contained JUnit 5 fixture suites over the declared Java and Kotlin
 * corpus from issue #52. Executed both inside the packaged-agent baseline JVM
 * and inside isolated child-first classloaders for each fixture mutant.
 */
public final class FixtureCorpusTestSuite {

	/**
	 * Optional shared-setup callback installed only during baseline TIA
	 * evidence collection (null during isolated full-suite mutant execution).
	 */
	public static volatile BiConsumer<String, String> sharedSetupHook;

	private FixtureCorpusTestSuite() {
	}

	public static class JavaSharedInitSuite {

		@BeforeAll
		static void setUpSharedContainer() {
			JavaSharedInitFixture.prepareContainerSetup(3);
			final BiConsumer<String, String> hook = sharedSetupHook;
			if (hook != null) {
				hook.accept("container-java-shared", "obs-java-shared-setup");
			}
		}

		@Test
		void javaSharedInitConsumerA() {
			final String result = JavaSharedInitFixture.lookupForConsumerA(1);
			if (!"A:alpha:30".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void javaSharedInitConsumerB() {
			final String result = JavaSharedInitFixture.lookupForConsumerB(2);
			if (!"B:beta:30".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

	}

	public static class KotlinSharedInitSuite {

		@BeforeAll
		static void setUpSharedContainer() {
			KotlinSharedInitFixture.prepareContainerSetup(4);
			final BiConsumer<String, String> hook = sharedSetupHook;
			if (hook != null) {
				hook.accept("container-kotlin-shared",
						"obs-kotlin-shared-setup");
			}
		}

		@Test
		void kotlinSharedInitConsumerA() {
			final String result = KotlinSharedInitFixture.readForConsumerA(1);
			if (!"KA:kt-alpha:40".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void kotlinSharedInitConsumerB() {
			final String result = KotlinSharedInitFixture.readForConsumerB(2);
			if (!"KB:kt-beta:40".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

	}

	public static class CoreCorpusSuite {

		@Test
		void javaInlinedConstantTest() {
			final String result = JavaConstantConsumer.applyInlinedTax(200);
			if (!"JAVA_INLINED_V1:234".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void javaRuntimeConstantTest() {
			final int result = JavaConstantConsumer.applyRuntimeFactor(10);
			if (result != 130) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void kotlinInlinedConstantTest() {
			final String result = KotlinConstantConsumerKt
					.applyKotlinInlinedMultiplier(6);
			if (!"KT_INLINED_V1:42".equals(result)) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void kotlinRuntimeConstantTest() {
			final int result = KotlinConstantConsumerKt
					.applyKotlinRuntimeOffset(10);
			if (result != 39) {
				throw new AssertionError("Unexpected result: " + result);
			}
		}

		@Test
		void javaRecordTest() {
			final JavaOrderRecord rec = new JavaOrderRecord("SKU-1", 3);
			final JavaOrderRecord same = new JavaOrderRecord("SKU-1", 3);
			if (!"SKU-1".equals(rec.sku()) || rec.quantity() != 3
					|| !rec.equals(same) || rec.hashCode() != same.hashCode()
					|| !rec.toString().contains("SKU-1")
					|| rec.totalCents(500) != 1500) {
				throw new AssertionError("Unexpected record behavior");
			}
		}

		@Test
		void kotlinRecordTest() {
			final KotlinMetricRecord rec = new KotlinMetricRecord("latency",
					42);
			final KotlinMetricRecord same = new KotlinMetricRecord("latency",
					42);
			if (!"latency".equals(rec.key()) || rec.score() != 42
					|| !rec.equals(same) || rec.hashCode() != same.hashCode()
					|| !rec.toString().contains("latency")
					|| rec.weightedScore(2) != 84) {
				throw new AssertionError("Unexpected Kotlin record behavior");
			}
		}

		@Test
		void javaGeneratedAnnotationTest() {
			if (JavaAnnotatedFixture.generatedCompute(5) != 16) {
				throw new AssertionError("Unexpected generatedCompute result");
			}
		}

		@Test
		void javaSourceAnnotationTest() {
			if (JavaAnnotatedFixture.sourceAnnotatedCompute(8) != 50) {
				throw new AssertionError(
						"Unexpected sourceAnnotatedCompute result");
			}
		}

		@Test
		void kotlinGeneratedAnnotationTest() {
			if (KotlinAnnotationsFixtureKt.kotlinGeneratedTransform(5) != 21) {
				throw new AssertionError(
						"Unexpected kotlinGeneratedTransform result");
			}
		}

		@Test
		void kotlinSourceAnnotationTest() {
			if (KotlinAnnotationsFixtureKt
					.kotlinSourceMarkedTransform(8) != 27) {
				throw new AssertionError(
						"Unexpected kotlinSourceMarkedTransform result");
			}
		}

		@Test
		void javaJoinedAsyncTest() throws Exception {
			if (JavaAsyncFixture.runJoinedAsync(4) != 18) {
				throw new AssertionError("Unexpected Java async result");
			}
		}

		@Test
		void kotlinJoinedAsyncTest() {
			if (KotlinAsyncFixtureKt.runKotlinJoinedAsync(4) != 33) {
				throw new AssertionError("Unexpected Kotlin async result");
			}
		}

		@Test
		void javaImplicitNullPointerTest() {
			try {
				JavaImplicitExceptionFixture.dereferenceNull(null);
				throw new AssertionError("Expected NullPointerException");
			} catch (final NullPointerException expected) {
				// Expected implicit exception
			}
		}

		@Test
		void javaImplicitDivideByZeroTest() {
			try {
				JavaImplicitExceptionFixture.divideByZero(10, 0);
				throw new AssertionError("Expected ArithmeticException");
			} catch (final ArithmeticException expected) {
				// Expected implicit exception
			}
		}

		@Test
		void kotlinImplicitArrayBoundsTest() {
			try {
				KotlinImplicitExceptionFixtureKt
						.readKotlinArrayElement(new int[0], 3);
				throw new AssertionError(
						"Expected ArrayIndexOutOfBoundsException");
			} catch (final ArrayIndexOutOfBoundsException expected) {
				// Expected implicit exception
			}
		}

		@Test
		void kotlinImplicitDivideByZeroTest() {
			try {
				KotlinImplicitExceptionFixtureKt.divideKotlinNumbers(10, 0);
				throw new AssertionError("Expected ArithmeticException");
			} catch (final ArithmeticException expected) {
				// Expected implicit exception
			}
		}

		@Test
		void kotlinInlineFragmentsTest() {
			final int underLimit = KotlinInlineCallerKt
					.runKotlinInlinedPipeline(5);
			final int clamped = KotlinInlineCallerKt
					.runKotlinInlinedPipeline(20);
			if (underLimit != 13 || clamped != 25) {
				throw new AssertionError("Unexpected inline pipeline results: "
						+ underLimit + ", " + clamped);
			}
		}

		@Test
		void kotlinNonInlinedIsolationTest() {
			if (KotlinInlineCallerKt.runKotlinNonInlinedPath(5) != 32) {
				throw new AssertionError("Unexpected non-inlined result");
			}
		}

	}

}
