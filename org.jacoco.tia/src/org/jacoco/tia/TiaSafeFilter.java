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
package org.jacoco.tia;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jacoco.core.internal.analysis.filter.IFilter;
import org.jacoco.core.internal.analysis.filter.IFilterContext;
import org.jacoco.core.internal.analysis.filter.IFilterOutput;
import org.jacoco.core.internal.analysis.filter.KotlinSMAP;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * {@link IFilter} adapter implementing {@link FilterPolicy#TIA_SAFE} without
 * modifying upstream filter classes in {@code org.jacoco.core}.
 * <p>
 * Delegates to a fresh per-class upstream {@code Filters.all()} instance while
 * suppressing only {@code RecordsFilter}, {@code EnumFilter} and
 * {@code AnnotationGeneratedFilter} (ADR-0012). All other upstream structural
 * and Kotlin filters remain active with unchanged inputs.
 */
final class TiaSafeFilter implements IFilter {

	private static final String RECORD_SUPER_NAME = "java/lang/Record";
	private static final String ENUM_SUPER_NAME = "java/lang/Enum";

	private final IFilter delegate;
	private IFilterContext cachedContext;
	private Set<String> cachedFilteredClassAnnotations;

	TiaSafeFilter(final IFilter delegate) {
		this.delegate = delegate;
	}

	@Override
	public void filter(final MethodNode methodNode,
			final IFilterContext context, final IFilterOutput output) {
		final boolean maskSuper = shouldMaskSuperClassName(methodNode, context);
		final Set<String> filteredClassAnnotations = getFilteredClassAnnotations(
				context);
		final IFilterContext adaptedContext = (maskSuper
				|| filteredClassAnnotations != null)
						? new AdaptedFilterContext(context, maskSuper,
								filteredClassAnnotations)
						: context;

		final List<AnnotationNode> originalVisible = methodNode.visibleAnnotations;
		final List<AnnotationNode> originalInvisible = methodNode.invisibleAnnotations;
		final List<AnnotationNode> filteredVisible = stripGeneratedMethodAnnotations(
				originalVisible);
		final List<AnnotationNode> filteredInvisible = stripGeneratedMethodAnnotations(
				originalInvisible);

		if (filteredVisible == originalVisible
				&& filteredInvisible == originalInvisible) {
			delegate.filter(methodNode, adaptedContext, output);
			return;
		}

		methodNode.visibleAnnotations = filteredVisible;
		methodNode.invisibleAnnotations = filteredInvisible;
		try {
			delegate.filter(methodNode, adaptedContext, output);
		} finally {
			methodNode.visibleAnnotations = originalVisible;
			methodNode.invisibleAnnotations = originalInvisible;
		}
	}

	/**
	 * Determines whether masking {@link IFilterContext#getSuperClassName()}
	 * disables only {@code RecordsFilter} or {@code EnumFilter} for the given
	 * method without affecting {@code PrivateEmptyNoArgConstructorFilter},
	 * {@code EnumEmptyConstructorFilter} or {@code KotlinEnumFilter}.
	 */
	private static boolean shouldMaskSuperClassName(final MethodNode methodNode,
			final IFilterContext context) {
		final String superName = context.getSuperClassName();
		if (RECORD_SUPER_NAME.equals(superName)) {
			// RecordsFilter never matches constructors; keeping superName on
			// <init> preserves PrivateEmptyNoArgConstructorFilter on private
			// zero-component records.
			return !"<init>".equals(methodNode.name);
		}
		if (ENUM_SUPER_NAME.equals(superName)) {
			final String className = context.getClassName();
			if ("values".equals(methodNode.name)
					&& ("()[L" + className + ";").equals(methodNode.desc)) {
				return true;
			}
			if ("valueOf".equals(methodNode.name)
					&& ("(Ljava/lang/String;)L" + className + ";")
							.equals(methodNode.desc)) {
				return true;
			}
		}
		return false;
	}

	private Set<String> getFilteredClassAnnotations(
			final IFilterContext context) {
		if (context != cachedContext) {
			cachedContext = context;
			cachedFilteredClassAnnotations = stripGeneratedClassAnnotations(
					context.getClassAnnotations());
		}
		return cachedFilteredClassAnnotations;
	}

	private static Set<String> stripGeneratedClassAnnotations(
			final Set<String> annotations) {
		if (annotations == null || annotations.isEmpty()) {
			return null;
		}
		Set<String> filtered = null;
		for (final String desc : annotations) {
			if (isGeneratedAnnotation(desc)) {
				if (filtered == null) {
					filtered = new HashSet<>(annotations);
				}
				filtered.remove(desc);
			}
		}
		return filtered;
	}

	private static List<AnnotationNode> stripGeneratedMethodAnnotations(
			final List<AnnotationNode> annotations) {
		if (annotations == null || annotations.isEmpty()) {
			return annotations;
		}
		List<AnnotationNode> filtered = null;
		for (int i = 0; i < annotations.size(); i++) {
			final AnnotationNode annotation = annotations.get(i);
			if (annotation != null && isGeneratedAnnotation(annotation.desc)) {
				if (filtered == null) {
					filtered = new ArrayList<>(annotations.size() - 1);
					for (int j = 0; j < i; j++) {
						filtered.add(annotations.get(j));
					}
				}
			} else if (filtered != null) {
				filtered.add(annotation);
			}
		}
		return filtered == null ? annotations : filtered;
	}

	/**
	 * Matches the same descriptor predicate used by JaCoCo's upstream
	 * {@code AnnotationGeneratedFilter}: simple annotation name contains
	 * {@code "Generated"}.
	 */
	static boolean isGeneratedAnnotation(final String desc) {
		if (desc == null) {
			return false;
		}
		final String name = desc.substring(
				Math.max(desc.lastIndexOf('/'), desc.lastIndexOf('$')) + 1);
		return name.contains("Generated");
	}

	private static final class AdaptedFilterContext implements IFilterContext {

		private final IFilterContext delegate;
		private final boolean maskSuperClassName;
		private final Set<String> filteredClassAnnotations;

		AdaptedFilterContext(final IFilterContext delegate,
				final boolean maskSuperClassName,
				final Set<String> filteredClassAnnotations) {
			this.delegate = delegate;
			this.maskSuperClassName = maskSuperClassName;
			this.filteredClassAnnotations = filteredClassAnnotations;
		}

		@Override
		public String getClassName() {
			return delegate.getClassName();
		}

		@Override
		public String getSuperClassName() {
			return maskSuperClassName ? null : delegate.getSuperClassName();
		}

		@Override
		public Set<String> getClassAnnotations() {
			return filteredClassAnnotations != null ? filteredClassAnnotations
					: delegate.getClassAnnotations();
		}

		@Override
		public Set<String> getClassAttributes() {
			return delegate.getClassAttributes();
		}

		@Override
		public int getClassAccess() {
			return delegate.getClassAccess();
		}

		@Override
		public String getSourceFileName() {
			return delegate.getSourceFileName();
		}

		@Override
		public KotlinSMAP getKotlinSMAP() {
			return delegate.getKotlinSMAP();
		}
	}

}
