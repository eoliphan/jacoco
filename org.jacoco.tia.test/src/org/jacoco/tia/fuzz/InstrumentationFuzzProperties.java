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
package org.jacoco.tia.fuzz;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.jacoco.tia.fuzz.FuzzClassSpec.BodyKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.CfgBlockKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.ClassKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.ClinitSpec;
import org.jacoco.tia.fuzz.FuzzClassSpec.ConstructorSpec;
import org.jacoco.tia.fuzz.FuzzClassSpec.ExtraParamKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.HandlerAtStartKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.ImplicitTriggerKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.LoopToFirstKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.MethodKind;
import org.jacoco.tia.fuzz.FuzzClassSpec.MethodSpec;
import org.jacoco.tia.fuzz.FuzzClassSpec.PreSuperFlow;
import org.jacoco.tia.fuzz.FuzzClassSpec.ReturnKind;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.DiscoveryFilter;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.EngineExecutionListener;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.reporting.ReportEntry;
import org.objectweb.asm.Opcodes;

import net.jqwik.api.AfterFailureMode;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.RandomGenerator;
import net.jqwik.engine.JqwikTestEngine;

/**
 * jqwik property-based bytecode CFG fuzzer for JaCoCo instrumentation with
 * standard and tail-appended method-entry probes.
 *
 * <p>
 * Every generated class is verified before instrumentation so generator defects
 * stay separate from instrumentation defects. After instrumentation, each class
 * is verified across instrumentation/counting/analysis Probe ID parity,
 * standard-prefix equality with entry probes off and on, entry-hit recording on
 * implicit exceptions, ASM {@code CheckClassAdapter}, strict JVM verification
 * ({@code -Xverify:all}), and recomputed stack map frame equivalence.
 */
class InstrumentationFuzzProperties {

	private static final String FUZZ_PKG = "org/jacoco/tia/fuzz/generated/";
	private static final AtomicInteger CLASS_SEQ = new AtomicInteger(1);

	@Provide
	Arbitrary<FuzzClassSpec> mixedClasses() {
		return FuzzClassArbitraries.mixedClasses();
	}

	@Provide
	Arbitrary<FuzzClassSpec> java8And11Interfaces() {
		return FuzzClassArbitraries.java8And11Interfaces();
	}

	@Provide
	Arbitrary<FuzzClassSpec> noDebugClasses() {
		return FuzzClassArbitraries.classesWithoutDebugInfo();
	}

	@Property(tries = 150, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_classes_pass_pre_and_post_verification_and_probe_parity(
			@ForAll("mixedClasses") final FuzzClassSpec spec) throws Exception {
		verifyStaticPipeline(spec, "Mixed");
	}

	@Property(tries = 80, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_interfaces_v8_and_v11_pass_verification_and_probe_parity(
			@ForAll("java8And11Interfaces") final FuzzClassSpec spec)
			throws Exception {
		verifyStaticPipeline(spec, "Interface");
	}

	@Property(tries = 80, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void every_eligible_method_in_generated_classes_records_entry_hit_on_implicit_exception(
			@ForAll("mixedClasses") final FuzzClassSpec spec) throws Exception {
		verifyFullPipelineWithExecution(spec, "Exec");
	}

	@Property(tries = 60, afterFailure = AfterFailureMode.SAMPLE_FIRST)
	void generated_classes_without_debug_info_pass_verification_parity_and_entry_hits(
			@ForAll("noDebugClasses") final FuzzClassSpec spec)
			throws Exception {
		verifyFullPipelineWithExecution(spec, "NoDebug");
	}

	/**
	 * Deterministic coverage of every required bytecode construct: mixed
	 * abstract/native/concrete methods, all constructor pre-super control-flow
	 * patterns, {@code <clinit>}, loops to the first instruction, handlers at
	 * offset 0 and nested handlers, {@code tableswitch} and
	 * {@code lookupswitch}, missing debug data, and Java 8 and Java 11
	 * interfaces.
	 */
	@Example
	void all_required_bytecode_shapes_pass_full_pipeline() throws Exception {
		final List<FuzzClassSpec> requiredSpecs = List.of(
				// 1. Abstract Java 8 class mixing abstract/native/concrete,
				// constructors with control flow before super, <clinit>, loops
				// to offset 0, handlers, switches, with debug data.
				new FuzzClassSpec(ClassKind.ABSTRACT_CLASS, Opcodes.V1_8, true,
						Optional.of(new ClinitSpec(
								LoopToFirstKind.CONDITIONAL_BACK_EDGE,
								HandlerAtStartKind.UNMATCHED_TRY_CATCH,
								List.of(CfgBlockKind.IF_ELSE_DIAMOND,
										CfgBlockKind.TABLE_SWITCH_JOIN))),
						List.of(new ConstructorSpec(
								ImplicitTriggerKind.NULL_DEREF,
								ExtraParamKind.NONE,
								PreSuperFlow.IF_ELSE_STACK_THIS,
								List.of(CfgBlockKind.LOOKUP_SWITCH_JOIN)),
								new ConstructorSpec(
										ImplicitTriggerKind.DIV_BY_ZERO,
										ExtraParamKind.LONG,
										PreSuperFlow.TABLE_SWITCH_STACK_THIS,
										List.of(CfgBlockKind.INNER_LOOP)),
								new ConstructorSpec(
										ImplicitTriggerKind.ARRAY_BOUNDS,
										ExtraParamKind.DOUBLE,
										PreSuperFlow.LOOP_TO_FIRST_INSN,
										List.of(CfgBlockKind.NESTED_TRY_CATCH))),
						List.of(abstractMethod("m0"), nativeMethod("m1"),
								new MethodSpec("m2",
										MethodKind.CONCRETE_INSTANCE,
										BodyKind.ELIGIBLE_CFG,
										ImplicitTriggerKind.CLASS_CAST,
										ExtraParamKind.NONE, ReturnKind.INT,
										LoopToFirstKind.CONDITIONAL_BACK_EDGE,
										HandlerAtStartKind.UNMATCHED_TRY_CATCH,
										List.of(CfgBlockKind.TABLE_SWITCH_JOIN,
												CfgBlockKind.SYNCHRONIZED_MONITOR)),
								new MethodSpec("m3",
										MethodKind.CONCRETE_SYNC_STATIC,
										BodyKind.ELIGIBLE_CFG,
										ImplicitTriggerKind.CALLEE_THROW,
										ExtraParamKind.LONG, ReturnKind.STRING,
										LoopToFirstKind.GOTO_BACK_EDGE,
										HandlerAtStartKind.CATCH_ALL_RETHROW,
										List.of(CfgBlockKind.LOOKUP_SWITCH_JOIN,
												CfgBlockKind.TRY_CATCH_INNER)),
								provenSafeMethod("m4",
										MethodKind.CONCRETE_STATIC,
										BodyKind.PROVEN_SAFE_INT_CONST),
								abstractMethod("m5"), nativeMethod("m6"))),

				// 2. Concrete Java 11 class without debug info, pre-super
				// lookup switch and try-catch, matching catch handler at
				// offset 0.
				new FuzzClassSpec(ClassKind.CONCRETE_CLASS, Opcodes.V11, false,
						Optional.of(
								new ClinitSpec(LoopToFirstKind.GOTO_BACK_EDGE,
										HandlerAtStartKind.MATCHING_TRY_CATCH,
										List.of(CfgBlockKind.LOOKUP_SWITCH_JOIN,
												CfgBlockKind.INNER_LOOP))),
						List.of(new ConstructorSpec(
								ImplicitTriggerKind.CLASS_CAST,
								ExtraParamKind.NONE,
								PreSuperFlow.LOOKUP_SWITCH_STACK_THIS,
								List.of(CfgBlockKind.IF_EARLY_EXIT)),
								new ConstructorSpec(
										ImplicitTriggerKind.CALLEE_THROW,
										ExtraParamKind.DOUBLE,
										PreSuperFlow.TRY_CATCH,
										List.of(CfgBlockKind.SYNCHRONIZED_MONITOR))),
						List.of(nativeMethod("m0"), new MethodSpec("m1",
								MethodKind.CONCRETE_INSTANCE,
								BodyKind.ELIGIBLE_CFG,
								ImplicitTriggerKind.NULL_DEREF,
								ExtraParamKind.DOUBLE, ReturnKind.DOUBLE,
								LoopToFirstKind.GOTO_BACK_EDGE,
								HandlerAtStartKind.MATCHING_TRY_CATCH,
								List.of(CfgBlockKind.IF_MULTI_COND,
										CfgBlockKind.NESTED_TRY_CATCH)),
								provenSafeMethod("m2",
										MethodKind.CONCRETE_INSTANCE,
										BodyKind.PROVEN_SAFE_VOID))),

				// 3. Java 8 interface with <clinit>, abstract, default, static,
				// proven-safe, loops to offset 0, switches, handlers.
				new FuzzClassSpec(ClassKind.INTERFACE_V8, Opcodes.V1_8, true,
						Optional.of(new ClinitSpec(LoopToFirstKind.NONE,
								HandlerAtStartKind.UNMATCHED_TRY_CATCH,
								List.of(CfgBlockKind.IF_ELSE_DIAMOND))),
						Collections.emptyList(),
						List.of(abstractMethod("m0"), new MethodSpec("m1",
								MethodKind.INTERFACE_DEFAULT,
								BodyKind.ELIGIBLE_CFG,
								ImplicitTriggerKind.ARRAY_BOUNDS,
								ExtraParamKind.NONE, ReturnKind.LONG,
								LoopToFirstKind.CONDITIONAL_BACK_EDGE,
								HandlerAtStartKind.UNMATCHED_TRY_CATCH,
								List.of(CfgBlockKind.TABLE_SWITCH_JOIN)),
								new MethodSpec("m2",
										MethodKind.INTERFACE_STATIC,
										BodyKind.ELIGIBLE_CFG,
										ImplicitTriggerKind.DIV_BY_ZERO,
										ExtraParamKind.LONG, ReturnKind.INT,
										LoopToFirstKind.GOTO_BACK_EDGE,
										HandlerAtStartKind.CATCH_ALL_RETHROW,
										List.of(CfgBlockKind.LOOKUP_SWITCH_JOIN,
												CfgBlockKind.TRY_CATCH_INNER)),
								provenSafeMethod("m3",
										MethodKind.INTERFACE_DEFAULT,
										BodyKind.PROVEN_SAFE_STRING_CONST),
								abstractMethod("m4"))),

				// 4. Java 11 interface without debug data, with <clinit>,
				// abstract, default, static, and private instance/static
				// methods.
				new FuzzClassSpec(ClassKind.INTERFACE_V11, Opcodes.V11, false,
						Optional.of(new ClinitSpec(
								LoopToFirstKind.CONDITIONAL_BACK_EDGE,
								HandlerAtStartKind.NONE,
								List.of(CfgBlockKind.INNER_LOOP))),
						Collections.emptyList(),
						List.of(abstractMethod("m0"),
								new MethodSpec("m1",
										MethodKind.INTERFACE_PRIVATE_INSTANCE,
										BodyKind.ELIGIBLE_CFG,
										ImplicitTriggerKind.NULL_DEREF,
										ExtraParamKind.NONE, ReturnKind.INT,
										LoopToFirstKind.CONDITIONAL_BACK_EDGE,
										HandlerAtStartKind.UNMATCHED_TRY_CATCH,
										List.of(CfgBlockKind.NESTED_TRY_CATCH)),
								new MethodSpec("m2",
										MethodKind.INTERFACE_PRIVATE_STATIC,
										BodyKind.ELIGIBLE_CFG,
										ImplicitTriggerKind.CALLEE_THROW,
										ExtraParamKind.DOUBLE, ReturnKind.VOID,
										LoopToFirstKind.NONE,
										HandlerAtStartKind.CATCH_ALL_RETHROW,
										List.of(CfgBlockKind.TABLE_SWITCH_JOIN,
												CfgBlockKind.SYNCHRONIZED_MONITOR)),
								new MethodSpec("m3",
										MethodKind.INTERFACE_DEFAULT,
										BodyKind.ELIGIBLE_CFG,
										ImplicitTriggerKind.CLASS_CAST,
										ExtraParamKind.NONE, ReturnKind.STRING,
										LoopToFirstKind.NONE,
										HandlerAtStartKind.NONE,
										List.of(CfgBlockKind.IF_EARLY_EXIT)),
								provenSafeMethod("m4",
										MethodKind.INTERFACE_STATIC,
										BodyKind.PROVEN_SAFE_NULL_CONST))),

				// 5. Edge-case interfaces: abstract-only (0 probes) and
				// clinit-only (LocalProbeArrayStrategy).
				new FuzzClassSpec(ClassKind.INTERFACE_V8, Opcodes.V1_8, false,
						Optional.empty(), Collections.emptyList(),
						List.of(abstractMethod("m0"), abstractMethod("m1"))),
				new FuzzClassSpec(ClassKind.INTERFACE_V11, Opcodes.V11, true,
						Optional.of(new ClinitSpec(LoopToFirstKind.NONE,
								HandlerAtStartKind.NONE,
								List.of(CfgBlockKind.IF_ELSE_DIAMOND))),
						Collections.emptyList(),
						List.of(abstractMethod("m0"))));

		for (int i = 0; i < requiredSpecs.size(); i++) {
			verifyFullPipelineWithExecution(requiredSpecs.get(i),
					"KitchenSink" + i);
		}
	}

	/**
	 * Verifies that:
	 * <ol>
	 * <li>{@code jqwik.database} is configured for the Surefire run so failing
	 * seeds are retained on disk,</li>
	 * <li>generating a {@link FuzzClassSpec} and compiling it from a fixed seed
	 * is bit-for-bit reproducible, and</li>
	 * <li>when a jqwik property fails, jqwik persists the failing seed in its
	 * database and replays the exact same failing class specification on the
	 * next run.</li>
	 * </ol>
	 */
	@Example
	void failing_seeds_are_retained_in_jqwik_database_and_reproducible()
			throws Exception {
		// 1. Confirm Surefire configured jqwik.database for seed retention.
		final String configuredDb = System.getProperty("jqwik.database");
		assertNotNull(configuredDb,
				"jqwik.database system property must be configured so failing seeds are retained");
		assertFalse(configuredDb.isBlank());

		// 2. Confirm deterministic seed -> spec -> bytecode reproducibility.
		final long fixedSeed = 0x5EED_CAFE_1234L;
		final RandomGenerator<FuzzClassSpec> gen1 = FuzzClassArbitraries
				.mixedClasses().generator(100);
		final RandomGenerator<FuzzClassSpec> gen2 = FuzzClassArbitraries
				.mixedClasses().generator(100);
		final FuzzClassSpec spec1 = gen1.next(new Random(fixedSeed)).value();
		final FuzzClassSpec spec2 = gen2.next(new Random(fixedSeed)).value();
		assertEquals(spec1, spec2,
				"Same seed must produce equal FuzzClassSpec");
		final String deterministicName = FUZZ_PKG + "DeterministicSeedTarget";
		assertArrayEquals(FuzzClassGenerator.generate(spec1, deterministicName),
				FuzzClassGenerator.generate(spec2, deterministicName),
				"Same seed must produce byte-for-byte identical bytecode");

		// 3. Run a real jqwik property with an injected failure against an
		// isolated temporary jqwik database and confirm the failing seed is
		// persisted and replayed deterministically.
		final Path tempDir = Files.createTempDirectory("jqwik-seed-retention");
		final Path tempDb = tempDir.resolve("jqwik-database");
		try {
			SeedRetentionProbe.failOnNextRun = true;
			SeedRetentionProbe.observedSpecs.clear();
			final List<TestExecutionResult> firstResults = runJqwikClass(
					SeedRetentionProbe.class, tempDb);
			assertTrue(firstResults.stream().anyMatch(
					r -> r.getStatus() == TestExecutionResult.Status.FAILED),
					"Expected injected failure on first jqwik run");
			assertTrue(Files.exists(tempDb),
					"jqwik must persist failing seed database at " + tempDb);
			assertTrue(Files.size(tempDb) > 0,
					"Persisted jqwik database must be non-empty");
			final FuzzClassSpec failingSpecRun1 = SeedRetentionProbe.lastFailingSpec;
			assertNotNull(failingSpecRun1);

			// Replay against the same database: jqwik must immediately replay
			// the retained failing sample/seed first.
			SeedRetentionProbe.observedSpecs.clear();
			SeedRetentionProbe.lastFailingSpec = null;
			final List<TestExecutionResult> replayResults = runJqwikClass(
					SeedRetentionProbe.class, tempDb);
			assertTrue(replayResults.stream().anyMatch(
					r -> r.getStatus() == TestExecutionResult.Status.FAILED),
					"Expected replayed failure on second jqwik run");
			assertFalse(SeedRetentionProbe.observedSpecs.isEmpty());
			assertEquals(failingSpecRun1,
					SeedRetentionProbe.observedSpecs.get(0),
					"jqwik database replay must reproduce the exact retained failing FuzzClassSpec first");
		} finally {
			SeedRetentionProbe.failOnNextRun = false;
			SeedRetentionProbe.observedSpecs.clear();
			SeedRetentionProbe.lastFailingSpec = null;
			Files.deleteIfExists(tempDb);
			Files.deleteIfExists(tempDir);
		}
	}

	private static ProbeParityVerifier.ParityResult verifyStaticPipeline(
			final FuzzClassSpec spec, final String prefix) throws Exception {
		final String internalName = FUZZ_PKG + prefix
				+ CLASS_SEQ.getAndIncrement();
		final byte[] original = FuzzClassGenerator.generate(spec, internalName);

		// Separate generator verification before instrumentation.
		BytecodeVerificationSupport.verifyPreInstrumentation(internalName,
				original);

		// Instrumentation, counting, and analysis Probe ID parity + standard
		// prefix equality with entry probes off and on.
		final ProbeParityVerifier.ParityResult parity = ProbeParityVerifier
				.verify(internalName, original);

		// Post-instrumentation ASM CheckClassAdapter, strict JVM verification
		// (-Xverify:all), and recomputed frame equivalence.
		final String superName = spec.classKind().superInternalName();
		BytecodeVerificationSupport.verifyPostInstrumentation(internalName,
				parity.getStandardInstrumentedBytes(), superName);
		BytecodeVerificationSupport.verifyPostInstrumentation(internalName,
				parity.getEntryInstrumentedBytes(), superName);

		return parity;
	}

	private static void verifyFullPipelineWithExecution(
			final FuzzClassSpec spec, final String prefix) throws Exception {
		final String internalName = FUZZ_PKG + prefix
				+ CLASS_SEQ.getAndIncrement();
		final byte[] original = FuzzClassGenerator.generate(spec, internalName);

		BytecodeVerificationSupport.verifyPreInstrumentation(internalName,
				original);

		final ProbeParityVerifier.ParityResult parity = ProbeParityVerifier
				.verify(internalName, original);

		final String superName = spec.classKind().superInternalName();
		BytecodeVerificationSupport.verifyPostInstrumentation(internalName,
				parity.getStandardInstrumentedBytes(), superName);
		BytecodeVerificationSupport.verifyPostInstrumentation(internalName,
				parity.getEntryInstrumentedBytes(), superName);

		EntryHitExecutionVerifier.verifyAllEligibleMethodsRecordEntryHit(spec,
				internalName, original, parity);
	}

	private static MethodSpec abstractMethod(final String name) {
		return new MethodSpec(name, MethodKind.ABSTRACT, BodyKind.ELIGIBLE_CFG,
				ImplicitTriggerKind.NULL_DEREF, ExtraParamKind.NONE,
				ReturnKind.INT, LoopToFirstKind.NONE, HandlerAtStartKind.NONE,
				Collections.emptyList());
	}

	private static MethodSpec nativeMethod(final String name) {
		return new MethodSpec(name, MethodKind.NATIVE, BodyKind.ELIGIBLE_CFG,
				ImplicitTriggerKind.NULL_DEREF, ExtraParamKind.NONE,
				ReturnKind.INT, LoopToFirstKind.NONE, HandlerAtStartKind.NONE,
				Collections.emptyList());
	}

	private static MethodSpec provenSafeMethod(final String name,
			final MethodKind kind, final BodyKind bodyKind) {
		return new MethodSpec(name, kind, bodyKind,
				ImplicitTriggerKind.NULL_DEREF, ExtraParamKind.NONE,
				ReturnKind.VOID, LoopToFirstKind.NONE, HandlerAtStartKind.NONE,
				Collections.emptyList());
	}

	/**
	 * Nested helper container invoked explicitly by
	 * {@link #failing_seeds_are_retained_in_jqwik_database_and_reproducible()}
	 * against a temporary {@code jqwik.database} path (not discovered by
	 * Surefire because it is non-public/nested and its name does not match
	 * Surefire patterns).
	 */
	static class SeedRetentionProbe {

		static volatile boolean failOnNextRun = false;
		static final List<FuzzClassSpec> observedSpecs = new ArrayList<>();
		static volatile FuzzClassSpec lastFailingSpec = null;

		@Provide
		Arbitrary<FuzzClassSpec> specs() {
			return FuzzClassArbitraries.mixedClasses();
		}

		@Property(tries = 10, afterFailure = AfterFailureMode.SAMPLE_FIRST)
		void probe_retained_seed(@ForAll("specs") final FuzzClassSpec spec) {
			observedSpecs.add(spec);
			if (failOnNextRun) {
				lastFailingSpec = spec;
				throw new AssertionError("injected-seed-failure");
			}
		}
	}

	private static List<TestExecutionResult> runJqwikClass(
			final Class<?> containerClass, final Path databasePath) {
		final String previousDbProp = System.getProperty("jqwik.database");
		System.setProperty("jqwik.database", databasePath.toString());
		try {
			final JqwikTestEngine engine = new JqwikTestEngine();
			final DiscoverySelector selector = DiscoverySelectors
					.selectClass(containerClass);
			final EngineDiscoveryRequest discoveryRequest = new EngineDiscoveryRequest() {
				@Override
				public <T extends DiscoverySelector> List<T> getSelectorsByType(
						final Class<T> selectorType) {
					if (selectorType.isInstance(selector)) {
						return List.of(selectorType.cast(selector));
					}
					return Collections.emptyList();
				}

				@Override
				public <T extends DiscoveryFilter<?>> List<T> getFiltersByType(
						final Class<T> filterType) {
					return Collections.emptyList();
				}

				@Override
				public ConfigurationParameters getConfigurationParameters() {
					return new ConfigurationParameters() {
						@Override
						public Optional<String> get(final String key) {
							if ("jqwik.database".equals(key)) {
								return Optional.of(databasePath.toString());
							}
							return Optional.empty();
						}

						@Override
						public Optional<Boolean> getBoolean(final String key) {
							return Optional.empty();
						}

						@Override
						public int size() {
							return 1;
						}

						@Override
						public java.util.Set<String> keySet() {
							return Collections.singleton("jqwik.database");
						}
					};
				}
			};
			final TestDescriptor root = engine.discover(discoveryRequest,
					UniqueId.forEngine(engine.getId()));
			final List<TestExecutionResult> results = new ArrayList<>();
			final EngineExecutionListener listener = new EngineExecutionListener() {
				@Override
				public void dynamicTestRegistered(
						final TestDescriptor testDescriptor) {
				}

				@Override
				public void executionSkipped(
						final TestDescriptor testDescriptor,
						final String reason) {
				}

				@Override
				public void executionStarted(
						final TestDescriptor testDescriptor) {
				}

				@Override
				public void executionFinished(
						final TestDescriptor testDescriptor,
						final TestExecutionResult testExecutionResult) {
					if (testDescriptor.isTest()) {
						results.add(testExecutionResult);
					}
				}

				@Override
				public void reportingEntryPublished(
						final TestDescriptor testDescriptor,
						final ReportEntry entry) {
				}
			};
			engine.execute(new ExecutionRequest(root, listener,
					discoveryRequest.getConfigurationParameters()));
			return results;
		} finally {
			if (previousDbProp == null) {
				System.clearProperty("jqwik.database");
			} else {
				System.setProperty("jqwik.database", previousDbProp);
			}
		}
	}

}
