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
package org.jacoco.agent.rt;

/**
 * Immutable detached hit record for a single class captured during TIA
 * collection.
 */
public final class TiaClassHits {

	private final long classId;

	private final String className;

	private final boolean[] probes;

	private final TiaClassLayoutProvenance layoutProvenance;

	/**
	 * Creates an immutable class hit record with a defensive copy of the given
	 * probe array.
	 *
	 * @param classId
	 *            CRC64 class identifier
	 * @param className
	 *            VM name of the class
	 * @param probes
	 *            recorded probe hit array
	 * @param layoutProvenance
	 *            per-class probe layout provenance
	 */
	public TiaClassHits(final long classId, final String className,
			final boolean[] probes,
			final TiaClassLayoutProvenance layoutProvenance) {
		if (className == null) {
			throw new NullPointerException("className");
		}
		if (probes == null) {
			throw new NullPointerException("probes");
		}
		if (layoutProvenance == null) {
			throw new NullPointerException("layoutProvenance");
		}
		this.classId = classId;
		this.className = className;
		this.probes = probes.clone();
		this.layoutProvenance = layoutProvenance;
	}

	/**
	 * Returns the class identifier.
	 *
	 * @return CRC64 class identifier
	 */
	public long getClassId() {
		return classId;
	}

	/**
	 * Returns the VM class name.
	 *
	 * @return VM class name
	 */
	public String getClassName() {
		return className;
	}

	/**
	 * Returns an owned copy of the detached probe hit array for this class.
	 * Callers may safely retain or mutate the returned array without affecting
	 * this record or live runtime probes.
	 *
	 * @return owned copy of the probe hit array
	 */
	public boolean[] getProbes() {
		return probes.clone();
	}

	/**
	 * Returns the length of the probe array.
	 *
	 * @return probe count
	 */
	public int getProbeCount() {
		return probes.length;
	}

	/**
	 * Returns whether the probe at the given index recorded a hit.
	 *
	 * @param probeId
	 *            zero-based probe identifier
	 * @return <code>true</code> if the probe was hit
	 */
	public boolean isProbeHit(final int probeId) {
		return probes[probeId];
	}

	/**
	 * Returns the per-class probe layout provenance.
	 *
	 * @return layout provenance
	 */
	public TiaClassLayoutProvenance getLayoutProvenance() {
		return layoutProvenance;
	}

	@Override
	public String toString() {
		return String.format(
				"TiaClassHits[classId=%d, className=%s, probeCount=%d, layout=%s]",
				Long.valueOf(classId), className,
				Integer.valueOf(probes.length), layoutProvenance);
	}

}
