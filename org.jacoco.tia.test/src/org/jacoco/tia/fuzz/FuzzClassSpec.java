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

import java.util.List;
import java.util.Optional;

import org.objectweb.asm.Opcodes;

/**
 * Immutable specification of a generated class or interface produced by jqwik
 * arbitraries and compiled to bytecode by {@link FuzzClassGenerator}.
 */
public record FuzzClassSpec(ClassKind classKind, int bytecodeVersion,
		boolean includeDebugInfo, Optional<ClinitSpec> clinit,
		List<ConstructorSpec> constructors, List<MethodSpec> methods) {

	/**
	 * Top-level type shape.
	 */
	public enum ClassKind {
		CONCRETE_CLASS, ABSTRACT_CLASS, INTERFACE_V8, INTERFACE_V11;

		public boolean isInterface() {
			return this == INTERFACE_V8 || this == INTERFACE_V11;
		}

		public boolean isAbstractClass() {
			return this == ABSTRACT_CLASS;
		}

		public String superInternalName() {
			return isInterface() ? "java/lang/Object"
					: FuzzSuperBase.class.getName().replace('.', '/');
		}
	}

	/**
	 * Implicit exception category triggered at method entry before any standard
	 * probe executes.
	 */
	public enum ImplicitTriggerKind {
		NULL_DEREF(NullPointerException.class), DIV_BY_ZERO(
				ArithmeticException.class), ARRAY_BOUNDS(
						ArrayIndexOutOfBoundsException.class), CLASS_CAST(
								ClassCastException.class), CALLEE_THROW(
										IllegalStateException.class);

		private final Class<? extends Throwable> expectedException;

		ImplicitTriggerKind(
				final Class<? extends Throwable> expectedException) {
			this.expectedException = expectedException;
		}

		public Class<? extends Throwable> expectedException() {
			return expectedException;
		}
	}

	/**
	 * Control-flow structure executed inside a constructor before calling
	 * {@code super(int)} while {@code uninitializedThis} is live.
	 */
	public enum PreSuperFlow {
		NONE, IF_ELSE, IF_ELSE_STACK_THIS, TABLE_SWITCH_STACK_THIS, LOOKUP_SWITCH_STACK_THIS, LOOP, LOOP_TO_FIRST_INSN, TRY_CATCH
	}

	/**
	 * Method declaration kind.
	 */
	public enum MethodKind {
		ABSTRACT, NATIVE, CONCRETE_INSTANCE, CONCRETE_STATIC, CONCRETE_SYNC_INSTANCE, CONCRETE_SYNC_STATIC, INTERFACE_DEFAULT, INTERFACE_STATIC, INTERFACE_PRIVATE_INSTANCE, INTERFACE_PRIVATE_STATIC;

		public boolean hasBody() {
			return this != ABSTRACT && this != NATIVE;
		}

		public boolean isStatic() {
			return this == CONCRETE_STATIC || this == CONCRETE_SYNC_STATIC
					|| this == INTERFACE_STATIC
					|| this == INTERFACE_PRIVATE_STATIC;
		}

		public boolean isSynchronized() {
			return this == CONCRETE_SYNC_INSTANCE
					|| this == CONCRETE_SYNC_STATIC;
		}

		public boolean isPrivate() {
			return this == INTERFACE_PRIVATE_INSTANCE
					|| this == INTERFACE_PRIVATE_STATIC;
		}

		public int accessFlags() {
			return switch (this) {
			case ABSTRACT -> Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT;
			case NATIVE -> Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE;
			case CONCRETE_INSTANCE, INTERFACE_DEFAULT -> Opcodes.ACC_PUBLIC;
			case CONCRETE_STATIC, INTERFACE_STATIC ->
				Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
			case CONCRETE_SYNC_INSTANCE ->
				Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNCHRONIZED;
			case CONCRETE_SYNC_STATIC -> Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC
					| Opcodes.ACC_SYNCHRONIZED;
			case INTERFACE_PRIVATE_INSTANCE -> Opcodes.ACC_PRIVATE;
			case INTERFACE_PRIVATE_STATIC ->
				Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC;
			};
		}
	}

	/**
	 * Method body category: proven-safe returns (skipped by
	 * {@code EntryProbePolicy.SELECTIVE}) or full CFG with an entry trigger.
	 */
	public enum BodyKind {
		PROVEN_SAFE_VOID, PROVEN_SAFE_INT_CONST, PROVEN_SAFE_STRING_CONST, PROVEN_SAFE_LONG_CONST, PROVEN_SAFE_NULL_CONST, ELIGIBLE_CFG;

		public boolean isProvenSafe() {
			return this != ELIGIBLE_CFG;
		}
	}

	/**
	 * Optional extra parameter type (exercises category-2 local slots and frame
	 * shifting).
	 */
	public enum ExtraParamKind {
		NONE(""), LONG("J"), DOUBLE("D");

		private final String descriptorFragment;

		ExtraParamKind(final String descriptorFragment) {
			this.descriptorFragment = descriptorFragment;
		}

		public String descriptorFragment() {
			return descriptorFragment;
		}

		public int slotSize() {
			return this == NONE ? 0 : 2;
		}
	}

	/**
	 * Return type for {@link BodyKind#ELIGIBLE_CFG} methods.
	 */
	public enum ReturnKind {
		INT("I"), VOID("V"), LONG("J"), DOUBLE("D"), STRING(
				"Ljava/lang/String;");

		private final String descriptor;

		ReturnKind(final String descriptor) {
			this.descriptor = descriptor;
		}

		public String descriptor() {
			return descriptor;
		}
	}

	/**
	 * Exception handler covering instruction 0 of a method.
	 */
	public enum HandlerAtStartKind {
		NONE, UNMATCHED_TRY_CATCH, MATCHING_TRY_CATCH, CATCH_ALL_RETHROW;

		public boolean catchesImplicitTrigger() {
			return this == MATCHING_TRY_CATCH;
		}

		public boolean interceptsWithStandardProbeOnThrow() {
			return this == MATCHING_TRY_CATCH || this == CATCH_ALL_RETHROW;
		}
	}

	/**
	 * Backward loop style targeting the first instruction of a method.
	 */
	public enum LoopToFirstKind {
		NONE, CONDITIONAL_BACK_EDGE, GOTO_BACK_EDGE
	}

	/**
	 * Composable CFG block emitted inside a method, constructor, or
	 * {@code <clinit>}.
	 */
	public enum CfgBlockKind {
		IF_ELSE_DIAMOND, IF_MULTI_COND, IF_EARLY_EXIT, TABLE_SWITCH_JOIN, LOOKUP_SWITCH_JOIN, INNER_LOOP, TRY_CATCH_INNER, NESTED_TRY_CATCH, SYNCHRONIZED_MONITOR
	}

	/**
	 * Specification for a static initializer ({@code <clinit>()V}).
	 */
	public record ClinitSpec(LoopToFirstKind loopToFirst,
			HandlerAtStartKind handlerAtStart, List<CfgBlockKind> blocks) {
	}

	/**
	 * Specification for a generated constructor.
	 */
	public record ConstructorSpec(ImplicitTriggerKind entryTrigger,
			ExtraParamKind extraParam, PreSuperFlow preSuperFlow,
			List<CfgBlockKind> postSuperBlocks) {

		public String descriptor() {
			return "(Ljava/lang/String;I[ILjava/lang/Object;"
					+ extraParam.descriptorFragment() + ")V";
		}
	}

	/**
	 * Specification for a generated method.
	 */
	public record MethodSpec(String name, MethodKind kind, BodyKind bodyKind,
			ImplicitTriggerKind entryTrigger, ExtraParamKind extraParam,
			ReturnKind returnKind, LoopToFirstKind loopToFirst,
			HandlerAtStartKind handlerAtStart, List<CfgBlockKind> blocks) {

		public String descriptor() {
			if (!kind.hasBody()) {
				return "(I)I";
			}
			return switch (bodyKind) {
			case PROVEN_SAFE_VOID -> "()V";
			case PROVEN_SAFE_INT_CONST -> "()I";
			case PROVEN_SAFE_STRING_CONST -> "()Ljava/lang/String;";
			case PROVEN_SAFE_LONG_CONST -> "()J";
			case PROVEN_SAFE_NULL_CONST -> "()Ljava/lang/Object;";
			case ELIGIBLE_CFG -> "(Ljava/lang/String;I[ILjava/lang/Object;"
					+ extraParam.descriptorFragment() + ")"
					+ returnKind.descriptor();
			};
		}

		public boolean isExpectedEntryEligible() {
			return kind.hasBody() && !bodyKind.isProvenSafe();
		}
	}

}
