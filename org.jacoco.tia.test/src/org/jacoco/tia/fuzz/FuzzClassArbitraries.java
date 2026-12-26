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

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
import org.objectweb.asm.Opcodes;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;

/**
 * Composable jqwik {@link Arbitrary} generators for {@link FuzzClassSpec}.
 */
public final class FuzzClassArbitraries {

	private FuzzClassArbitraries() {
	}

	/**
	 * Generates mixed concrete classes, abstract classes, and Java 8 / Java 11
	 * interfaces with or without debug data.
	 *
	 * @return arbitrary class specifications
	 */
	public static Arbitrary<FuzzClassSpec> mixedClasses() {
		return Arbitraries.of(ClassKind.values()).flatMap(
				kind -> forClassKind(kind, Arbitraries.of(true, false)));
	}

	/**
	 * Generates Java 8 and Java 11 interfaces with mixed abstract, default,
	 * static, private (Java 11), and {@code <clinit>} shapes.
	 *
	 * @return arbitrary interface specifications
	 */
	public static Arbitrary<FuzzClassSpec> java8And11Interfaces() {
		return Arbitraries.of(ClassKind.INTERFACE_V8, ClassKind.INTERFACE_V11)
				.flatMap(kind -> forClassKind(kind,
						Arbitraries.of(true, false)));
	}

	/**
	 * Generates mixed classes and interfaces with missing debug information (no
	 * source file and no line number tables).
	 *
	 * @return arbitrary class specifications without debug data
	 */
	public static Arbitrary<FuzzClassSpec> classesWithoutDebugInfo() {
		return Arbitraries.of(ClassKind.values())
				.flatMap(kind -> forClassKind(kind, Arbitraries.just(false)));
	}

	private static Arbitrary<FuzzClassSpec> forClassKind(final ClassKind kind,
			final Arbitrary<Boolean> debugInfoArb) {
		final Arbitrary<Integer> versionArb = switch (kind) {
		case INTERFACE_V8 -> Arbitraries.just(Integer.valueOf(Opcodes.V1_8));
		case INTERFACE_V11 -> Arbitraries.just(Integer.valueOf(Opcodes.V11));
		case CONCRETE_CLASS, ABSTRACT_CLASS ->
			Arbitraries.of(Integer.valueOf(Opcodes.V1_8),
					Integer.valueOf(Opcodes.V11), Integer.valueOf(Opcodes.V21));
		};

		final Arbitrary<Optional<ClinitSpec>> clinitArb = clinitSpecs()
				.optional();
		final Arbitrary<List<ConstructorSpec>> ctorsArb = kind.isInterface()
				? Arbitraries.just(Collections.emptyList())
				: constructorLists();
		final Arbitrary<List<MethodSpec>> methodsArb = methodLists(kind);

		return Combinators
				.combine(versionArb, debugInfoArb, clinitArb, ctorsArb,
						methodsArb)
				.as((version, debugInfo, clinit, ctors,
						methods) -> new FuzzClassSpec(kind, version.intValue(),
								debugInfo.booleanValue(), clinit, ctors,
								methods));
	}

	private static Arbitrary<ClinitSpec> clinitSpecs() {
		return Combinators.combine(Arbitraries.of(LoopToFirstKind.values()),
				Arbitraries.of(HandlerAtStartKind.values()),
				Arbitraries.of(CfgBlockKind.values()).list().ofMinSize(0)
						.ofMaxSize(3))
				.as(ClinitSpec::new);
	}

	private static Arbitrary<List<ConstructorSpec>> constructorLists() {
		// Ensure distinct ExtraParamKind per constructor so generated
		// constructors never collide on descriptor.
		final Arbitrary<List<ExtraParamKind>> paramKindsArb = Arbitraries
				.of(ExtraParamKind.values()).set().ofMinSize(1).ofMaxSize(3)
				.map(set -> new ArrayList<>(set));

		return paramKindsArb.flatMap(extraParams -> {
			final List<Arbitrary<ConstructorSpec>> perCtor = new ArrayList<>(
					extraParams.size());
			for (final ExtraParamKind extra : extraParams) {
				perCtor.add(constructorSpec(extra));
			}
			return Combinators.combine(perCtor).as(ArrayList::new);
		});
	}

	private static Arbitrary<ConstructorSpec> constructorSpec(
			final ExtraParamKind extraParam) {
		return Combinators
				.combine(Arbitraries.of(ImplicitTriggerKind.values()),
						Arbitraries.of(PreSuperFlow.values()),
						Arbitraries.of(CfgBlockKind.values()).list()
								.ofMinSize(0).ofMaxSize(2))
				.as((trigger, preSuper, postBlocks) -> new ConstructorSpec(
						trigger, extraParam, preSuper, postBlocks));
	}

	private static Arbitrary<List<MethodSpec>> methodLists(
			final ClassKind classKind) {
		final Set<MethodKind> allowedKinds = allowedMethodKinds(classKind);
		final Arbitrary<MethodTemplate> templateArb = Arbitraries
				.of(allowedKinds).flatMap(FuzzClassArbitraries::methodTemplate);
		return templateArb.list().ofMinSize(1).ofMaxSize(6).map(templates -> {
			final List<MethodSpec> named = new ArrayList<>(templates.size());
			for (int i = 0; i < templates.size(); i++) {
				named.add(templates.get(i).toSpec("m" + i));
			}
			return named;
		});
	}

	private static Set<MethodKind> allowedMethodKinds(
			final ClassKind classKind) {
		return switch (classKind) {
		case CONCRETE_CLASS -> EnumSet.of(MethodKind.NATIVE,
				MethodKind.CONCRETE_INSTANCE, MethodKind.CONCRETE_STATIC,
				MethodKind.CONCRETE_SYNC_INSTANCE,
				MethodKind.CONCRETE_SYNC_STATIC);
		case ABSTRACT_CLASS -> EnumSet.of(MethodKind.ABSTRACT,
				MethodKind.NATIVE, MethodKind.CONCRETE_INSTANCE,
				MethodKind.CONCRETE_STATIC, MethodKind.CONCRETE_SYNC_INSTANCE,
				MethodKind.CONCRETE_SYNC_STATIC);
		case INTERFACE_V8 -> EnumSet.of(MethodKind.ABSTRACT,
				MethodKind.INTERFACE_DEFAULT, MethodKind.INTERFACE_STATIC);
		case INTERFACE_V11 -> EnumSet.of(MethodKind.ABSTRACT,
				MethodKind.INTERFACE_DEFAULT, MethodKind.INTERFACE_STATIC,
				MethodKind.INTERFACE_PRIVATE_INSTANCE,
				MethodKind.INTERFACE_PRIVATE_STATIC);
		};
	}

	private static Arbitrary<MethodTemplate> methodTemplate(
			final MethodKind kind) {
		if (!kind.hasBody()) {
			return Arbitraries.just(new MethodTemplate(kind,
					BodyKind.ELIGIBLE_CFG, ImplicitTriggerKind.NULL_DEREF,
					ExtraParamKind.NONE, ReturnKind.INT, LoopToFirstKind.NONE,
					HandlerAtStartKind.NONE, Collections.emptyList()));
		}

		// Proven-safe returns only for non-synchronized methods so every
		// entry-eligible method has an implicit-exception entry trigger.
		final Arbitrary<BodyKind> bodyKindArb = kind.isSynchronized()
				? Arbitraries.just(BodyKind.ELIGIBLE_CFG)
				: Arbitraries.frequencyOf(
						net.jqwik.api.Tuple.of(5,
								Arbitraries.just(BodyKind.ELIGIBLE_CFG)),
						net.jqwik.api.Tuple.of(1,
								Arbitraries.of(BodyKind.PROVEN_SAFE_VOID,
										BodyKind.PROVEN_SAFE_INT_CONST,
										BodyKind.PROVEN_SAFE_STRING_CONST,
										BodyKind.PROVEN_SAFE_LONG_CONST,
										BodyKind.PROVEN_SAFE_NULL_CONST)));

		return bodyKindArb.flatMap(bodyKind -> {
			if (bodyKind.isProvenSafe()) {
				return Arbitraries.just(new MethodTemplate(kind, bodyKind,
						ImplicitTriggerKind.NULL_DEREF, ExtraParamKind.NONE,
						ReturnKind.VOID, LoopToFirstKind.NONE,
						HandlerAtStartKind.NONE, Collections.emptyList()));
			}
			return Combinators
					.combine(Arbitraries.of(ImplicitTriggerKind.values()),
							Arbitraries.of(ExtraParamKind.values()),
							Arbitraries.of(ReturnKind.values()),
							Arbitraries.of(LoopToFirstKind.values()),
							Arbitraries.of(HandlerAtStartKind.values()),
							Arbitraries.of(CfgBlockKind.values()).list()
									.ofMinSize(0).ofMaxSize(4))
					.as((trigger, extra, ret, loopToFirst, handler,
							blocks) -> new MethodTemplate(kind, bodyKind,
									trigger, extra, ret, loopToFirst, handler,
									blocks));
		});
	}

	private record MethodTemplate(MethodKind kind, BodyKind bodyKind,
			ImplicitTriggerKind entryTrigger, ExtraParamKind extraParam,
			ReturnKind returnKind, LoopToFirstKind loopToFirst,
			HandlerAtStartKind handlerAtStart, List<CfgBlockKind> blocks) {

		MethodSpec toSpec(final String name) {
			return new MethodSpec(name, kind, bodyKind, entryTrigger,
					extraParam, returnKind, loopToFirst, handlerAtStart,
					blocks);
		}
	}

}
