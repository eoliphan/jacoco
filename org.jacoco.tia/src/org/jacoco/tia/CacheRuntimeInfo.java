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

import java.util.Objects;

import org.jacoco.core.JaCoCo;
import org.jacoco.core.internal.instr.InstrSupport;
import org.objectweb.asm.Opcodes;

/**
 * Runtime and format identity metadata stamped onto every cached probe mapping.
 *
 * @param formatVersion
 *            cache format version
 * @param jacocoVersion
 *            JaCoCo version string
 * @param jacocoCommit
 *            JaCoCo source commit identifier
 * @param asmVersion
 *            ASM version string
 */
public record CacheRuntimeInfo(int formatVersion, String jacocoVersion,
		String jacocoCommit, String asmVersion) {

	/**
	 * Current cache format version.
	 */
	public static final int FORMAT_VERSION = 1;

	private static final CacheRuntimeInfo CURRENT = new CacheRuntimeInfo(
			FORMAT_VERSION, JaCoCo.VERSION, JaCoCo.COMMITID,
			detectAsmVersion());

	/**
	 * Validates all runtime identity fields.
	 */
	public CacheRuntimeInfo {
		if (formatVersion <= 0) {
			throw new IllegalArgumentException(
					"formatVersion must be positive: " + formatVersion);
		}
		requireNonBlank(jacocoVersion, "jacocoVersion");
		requireNonBlank(jacocoCommit, "jacocoCommit");
		requireNonBlank(asmVersion, "asmVersion");
	}

	/**
	 * Returns the runtime identity of the currently loaded JaCoCo and ASM
	 * libraries.
	 *
	 * @return current runtime identity
	 */
	public static CacheRuntimeInfo current() {
		return CURRENT;
	}

	private static String detectAsmVersion() {
		final Package asmPackage = Opcodes.class.getPackage();
		final String implVersion = asmPackage == null ? null
				: asmPackage.getImplementationVersion();
		final String apiTag = "api-"
				+ Integer.toHexString(InstrSupport.ASM_API_VERSION);
		if (implVersion == null || implVersion.isBlank()) {
			return apiTag;
		}
		return implVersion + "/" + apiTag;
	}

	private static void requireNonBlank(final String value, final String name) {
		Objects.requireNonNull(value, name + " must not be null");
		if (value.isBlank()) {
			throw new IllegalArgumentException(name + " must not be blank");
		}
	}

}
