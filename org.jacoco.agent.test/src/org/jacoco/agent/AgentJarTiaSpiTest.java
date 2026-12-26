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
package org.jacoco.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.After;
import org.junit.Test;

/**
 * Verifies the unshaded TIA SPI exposed by the packaged/shaded
 * {@code jacocoagent.jar}, including signature hygiene, packaging isolation,
 * compile-time compatibility against {@code jacocoagent.jar} alone, and live
 * {@code -javaagent} execution.
 */
public class AgentJarTiaSpiTest {

	private static final Set<String> EXPECTED_PUBLIC_SPI_CLASSES = new HashSet<String>(
			Arrays.asList("org/jacoco/agent/rt/TiaRT.class",
					"org/jacoco/agent/rt/ITiaAgent.class",
					"org/jacoco/agent/rt/ITiaEvidenceListener.class",
					"org/jacoco/agent/rt/TiaCollectionRequest.class",
					"org/jacoco/agent/rt/TiaCollectionRequest$Builder.class",
					"org/jacoco/agent/rt/TiaEvidenceMetadata.class",
					"org/jacoco/agent/rt/TiaClassLayoutProvenance.class",
					"org/jacoco/agent/rt/TiaClassHits.class",
					"org/jacoco/agent/rt/TiaEvidenceSnapshot.class",
					"org/jacoco/agent/rt/TiaCollectionOutcome.class",
					"org/jacoco/agent/rt/TiaCollectionStatus.class",
					"org/jacoco/agent/rt/TiaDeliveryOutcome.class",
					"org/jacoco/agent/rt/TiaEvidenceCompleteness.class",
					"org/jacoco/agent/rt/TiaUncertaintyScope.class",
					"org/jacoco/agent/rt/TiaEntryProbePolicy.class"));

	private final List<File> tempFiles = new ArrayList<File>();

	@After
	public void teardown() {
		for (final File f : tempFiles) {
			deleteRecursively(f);
		}
		tempFiles.clear();
	}

	@Test
	public void shaded_agent_jar_should_expose_unshaded_tia_spi_without_shaded_or_forbidden_types()
			throws Exception {
		final File agentJar = extractAgentJar();

		final Set<String> publicRtEntries = new HashSet<String>();
		boolean foundShadedTiaAgent = false;
		final ZipInputStream zip = new ZipInputStream(
				new FileInputStream(agentJar));
		try {
			ZipEntry entry;
			while ((entry = zip.getNextEntry()) != null) {
				final String name = entry.getName();
				if (name.startsWith("org/jacoco/agent/rt/")
						&& name.endsWith(".class")
						&& !name.substring("org/jacoco/agent/rt/".length())
								.contains("/")) {
					publicRtEntries.add(name);
				}
				if (name.startsWith("org/jacoco/agent/rt/internal_")
						&& name.endsWith("/TiaAgent.class")) {
					foundShadedTiaAgent = true;
				}
				if (entry.isDirectory()) {
					continue;
				}
				assertFalse(
						"Companion TIA class must not be in agent jar: " + name,
						name.startsWith("org/jacoco/tia/"));
				assertFalse("JUnit class must not be in agent jar: " + name,
						name.startsWith("org/junit/")
								|| name.startsWith("junit/"));
				assertFalse(
						"Coverage filter registry must remain stripped from agent jar: "
								+ name,
						name.endsWith(
								"/core/internal/analysis/filter/Filters.class")
								|| name.endsWith(
										"/core/internal/analysis/filter/IFilter.class"));
			}
		} finally {
			zip.close();
		}

		for (final String expected : EXPECTED_PUBLIC_SPI_CLASSES) {
			assertTrue("Missing unshaded SPI class in jacocoagent.jar: "
					+ expected, publicRtEntries.contains(expected));
		}
		assertTrue("Shaded internal TiaAgent.class missing in jacocoagent.jar",
				foundShadedTiaAgent);

		// Load all public org.jacoco.agent.rt classes from ONLY jacocoagent.jar
		// (bootstrap parent = null) and inspect every public/protected
		// signature.
		final URLClassLoader isolated = new URLClassLoader(
				new URL[] { agentJar.toURI().toURL() }, null);
		try {
			for (final String entryName : publicRtEntries) {
				final String className = entryName
						.substring(0, entryName.length() - ".class".length())
						.replace('/', '.');
				final Class<?> clazz = Class.forName(className, false,
						isolated);
				if (!Modifier.isPublic(clazz.getModifiers())) {
					continue;
				}
				assertCleanType(className, clazz.getGenericSuperclass());
				for (final Type iface : clazz.getGenericInterfaces()) {
					assertCleanType(className, iface);
				}
				for (final Field f : clazz.getDeclaredFields()) {
					if (isExposed(f.getModifiers())) {
						assertCleanType(className + "#" + f.getName(),
								f.getGenericType());
					}
				}
				for (final Constructor<?> c : clazz.getDeclaredConstructors()) {
					if (isExposed(c.getModifiers())) {
						for (final Type p : c.getGenericParameterTypes()) {
							assertCleanType(className + "<init>", p);
						}
						for (final Type ex : c.getGenericExceptionTypes()) {
							assertCleanType(className + "<init> throws", ex);
						}
					}
				}
				for (final Method m : clazz.getDeclaredMethods()) {
					if (isExposed(m.getModifiers())) {
						assertCleanType(className + "#" + m.getName(),
								m.getGenericReturnType());
						for (final Type p : m.getGenericParameterTypes()) {
							assertCleanType(className + "#" + m.getName(), p);
						}
						for (final Type ex : m.getGenericExceptionTypes()) {
							assertCleanType(
									className + "#" + m.getName() + " throws",
									ex);
						}
					}
				}
			}
		} finally {
			isolated.close();
		}
	}

	@Test
	public void external_listener_compiled_against_shaded_agent_jar_should_collect_hits_and_outcomes()
			throws Exception {
		final File agentJar = extractAgentJar();
		final File workDir = createTempDir("shaded-tia-spi");

		final File targetSource = new File(workDir, "SampleTarget.java");
		writeUtf8(targetSource,
				"public class SampleTarget {\n"
						+ "  public static int compute(int x) {\n"
						+ "    if (x > 0) {\n" + "      return x * 2;\n"
						+ "    }\n" + "    return -x;\n" + "  }\n" + "}\n");

		final File harnessSource = new File(workDir, "ShadedSpiHarness.java");
		writeUtf8(harnessSource, "import java.util.*;\n"
				+ "import org.jacoco.agent.rt.*;\n"
				+ "public class ShadedSpiHarness {\n"
				+ "  public static void main(String[] args) {\n"
				+ "    String expectedPolicy = args[0];\n"
				+ "    if (!TiaRT.isAvailable()) throw new AssertionError(\"TiaRT unavailable\");\n"
				+ "    ITiaAgent agent = TiaRT.getAgent();\n"
				+ "    if (!expectedPolicy.equals(agent.getEntryProbePolicy().name())) {\n"
				+ "      throw new AssertionError(\"Unexpected policy: \" + agent.getEntryProbePolicy());\n"
				+ "    }\n"
				+ "    // Clear startup noise before test interval\n"
				+ "    agent.collectHitsAndReset(TiaCollectionRequest.quiescent(TiaUncertaintyScope.JVM),\n"
				+ "        new ITiaEvidenceListener() {\n"
				+ "          public void onCollectionStart(TiaEvidenceMetadata m) {}\n"
				+ "          public void onClassHits(long id, String name, boolean[] p, TiaClassLayoutProvenance l) {}\n"
				+ "          public void onCollectionEnd(TiaEvidenceMetadata m) {}\n"
				+ "        });\n" + "    int res = SampleTarget.compute(5);\n"
				+ "    if (res != 10) throw new AssertionError(\"bad result\");\n"
				+ "    final List<String> names = new ArrayList<String>();\n"
				+ "    final Map<String, TiaClassLayoutProvenance> layouts = new HashMap<String, TiaClassLayoutProvenance>();\n"
				+ "    final Map<String, boolean[]> received = new HashMap<String, boolean[]>();\n"
				+ "    TiaCollectionRequest req = TiaCollectionRequest.builder()\n"
				+ "        .quiescent(true).scope(TiaUncertaintyScope.INVOCATION)\n"
				+ "        .testRunId(\"run-shaded\").invocationId(\"inv-1\").attemptId(\"att-1\").build();\n"
				+ "    TiaCollectionOutcome outcome = agent.collectHitsAndReset(req, new ITiaEvidenceListener() {\n"
				+ "      public void onCollectionStart(TiaEvidenceMetadata m) {\n"
				+ "        if (!\"run-shaded\".equals(m.getTestRunId())) throw new AssertionError(\"missing testRunId\");\n"
				+ "      }\n"
				+ "      public void onClassHits(long id, String name, boolean[] probes, TiaClassLayoutProvenance layout) {\n"
				+ "        names.add(name);\n"
				+ "        layouts.put(name, layout);\n"
				+ "        received.put(name, probes.clone());\n"
				+ "        Arrays.fill(probes, false);\n" + "      }\n"
				+ "      public void onCollectionEnd(TiaEvidenceMetadata m) {}\n"
				+ "    });\n"
				+ "    if (!outcome.isCollectionSucceeded() || !outcome.isDelivered() || !outcome.isComplete()) {\n"
				+ "      throw new AssertionError(\"Expected complete delivery: \" + outcome);\n"
				+ "    }\n"
				+ "    if (outcome.getAffectedScope() != null) throw new AssertionError(\"Expected null affectedScope\");\n"
				+ "    if (!names.contains(\"SampleTarget\")) throw new AssertionError(\"SampleTarget missing: \" + names);\n"
				+ "    for (String n : names) {\n"
				+ "      if (n.startsWith(\"org/jacoco/agent/rt/\")) throw new AssertionError(\"SPI self-instrumented: \" + n);\n"
				+ "    }\n"
				+ "    TiaClassLayoutProvenance lp = layouts.get(\"SampleTarget\");\n"
				+ "    if (!lp.hasFingerprint() || lp.getFingerprintVersion() != 1 || lp.getFingerprint().length() != 64) {\n"
				+ "      throw new AssertionError(\"Invalid layout provenance: \" + lp);\n"
				+ "    }\n"
				+ "    if (!expectedPolicy.equals(lp.getEntryProbePolicy().name())) {\n"
				+ "      throw new AssertionError(\"Policy mismatch: \" + lp);\n"
				+ "    }\n" + "    boolean anyHit = false;\n"
				+ "    for (boolean b : received.get(\"SampleTarget\")) { if (b) anyHit = true; }\n"
				+ "    if (!anyHit) throw new AssertionError(\"No probe hit recorded\");\n"
				+ "    // Verify listener mutation did not corrupt retained snapshot\n"
				+ "    boolean snapHit = false;\n"
				+ "    for (TiaClassHits h : outcome.getSnapshot().getClassHits()) {\n"
				+ "      if (\"SampleTarget\".equals(h.getClassName())) {\n"
				+ "        for (boolean b : h.getProbes()) { if (b) snapHit = true; }\n"
				+ "      }\n" + "    }\n"
				+ "    if (!snapHit) throw new AssertionError(\"Snapshot mutated by listener\");\n"
				+ "    // Zero-hit quiescent collection\n"
				+ "    TiaCollectionOutcome zero = agent.collectHitsAndReset(\n"
				+ "        TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),\n"
				+ "        new ITiaEvidenceListener() {\n"
				+ "          public void onCollectionStart(TiaEvidenceMetadata m) {}\n"
				+ "          public void onClassHits(long id, String name, boolean[] p, TiaClassLayoutProvenance l) {\n"
				+ "            if (\"SampleTarget\".equals(name)) throw new AssertionError(\"Stale hit\");\n"
				+ "          }\n"
				+ "          public void onCollectionEnd(TiaEvidenceMetadata m) {}\n"
				+ "        });\n"
				+ "    if (!zero.isComplete() || !zero.isDelivered() || zero.hasHits()) throw new AssertionError(\"Zero-hit failed: \" + zero);\n"
				+ "    // Failing listener must not become empty success\n"
				+ "    SampleTarget.compute(-3);\n"
				+ "    TiaCollectionOutcome failed = agent.collectHitsAndReset(\n"
				+ "        TiaCollectionRequest.quiescent(TiaUncertaintyScope.INVOCATION),\n"
				+ "        new ITiaEvidenceListener() {\n"
				+ "          public void onCollectionStart(TiaEvidenceMetadata m) {}\n"
				+ "          public void onClassHits(long id, String name, boolean[] p, TiaClassLayoutProvenance l) {\n"
				+ "            throw new RuntimeException(\"simulated listener failure\");\n"
				+ "          }\n"
				+ "          public void onCollectionEnd(TiaEvidenceMetadata m) {}\n"
				+ "        });\n"
				+ "    if (!failed.isCollectionSucceeded() || failed.isDelivered() || failed.isComplete()) {\n"
				+ "      throw new AssertionError(\"Bad failed outcome: \" + failed);\n"
				+ "    }\n"
				+ "    if (failed.getDeliveryOutcome() != TiaDeliveryOutcome.FAILED_UNCERTAIN) {\n"
				+ "      throw new AssertionError(\"Expected FAILED_UNCERTAIN: \" + failed);\n"
				+ "    }\n"
				+ "    if (failed.getCompleteness() != TiaEvidenceCompleteness.UNKNOWN) {\n"
				+ "      throw new AssertionError(\"Expected UNKNOWN: \" + failed);\n"
				+ "    }\n"
				+ "    if (failed.getAffectedScope() != TiaUncertaintyScope.INVOCATION) {\n"
				+ "      throw new AssertionError(\"Expected INVOCATION: \" + failed);\n"
				+ "    }\n"
				+ "    if (failed.getSnapshot() == null || !failed.hasHits()) {\n"
				+ "      throw new AssertionError(\"Retained snapshot lost\");\n"
				+ "    }\n"
				+ "    System.out.println(\"FP=\" + lp.getFingerprint() + \" PROBES=\" + lp.getProbeCount());\n"
				+ "  }\n" + "}\n");

		final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK compiler required for shaded agent test", compiler);
		final int compileExit = compiler.run(null, null, null, "-cp",
				agentJar.getAbsolutePath(), "-d", workDir.getAbsolutePath(),
				targetSource.getAbsolutePath(),
				harnessSource.getAbsolutePath());
		assertEquals(
				"External listener failed to compile against jacocoagent.jar alone",
				0, compileExit);

		final String noneOut = runHarnessProcess(agentJar, workDir, false);
		final String selectiveOut = runHarnessProcess(agentJar, workDir, true);

		assertTrue("Unexpected NONE output: " + noneOut,
				noneOut.contains("FP="));
		assertTrue("Unexpected SELECTIVE output: " + selectiveOut,
				selectiveOut.contains("FP="));
		assertFalse(
				"NONE and SELECTIVE must produce distinct layout fingerprints: "
						+ noneOut + " vs " + selectiveOut,
				noneOut.trim().equals(selectiveOut.trim()));
	}

	private String runHarnessProcess(final File agentJar, final File workDir,
			final boolean entryProbes) throws Exception {
		final String javaBin = new File(System.getProperty("java.home"),
				"bin/java").getAbsolutePath();
		final String agentArg = "-javaagent:" + agentJar.getAbsolutePath()
				+ "=output=none,dumponexit=false,sessionid=shaded-spi,excludes=ShadedSpiHarness*,entryprobes="
				+ entryProbes;
		final ProcessBuilder pb = new ProcessBuilder(javaBin, agentArg, "-cp",
				workDir.getAbsolutePath(), "ShadedSpiHarness",
				entryProbes ? "SELECTIVE" : "NONE");
		pb.redirectErrorStream(true);
		final Process process = pb.start();
		final StringBuilder output = new StringBuilder();
		final BufferedReader reader = new BufferedReader(
				new InputStreamReader(process.getInputStream(), "UTF-8"));
		try {
			String line;
			while ((line = reader.readLine()) != null) {
				output.append(line).append('\n');
			}
		} finally {
			reader.close();
		}
		final int exit = process.waitFor();
		assertEquals("Shaded agent subprocess failed (entryProbes="
				+ entryProbes + "):\n" + output, 0, exit);
		return output.toString();
	}

	private File extractAgentJar() throws IOException {
		final File jar = AgentJar.extractToTempLocation();
		tempFiles.add(jar);
		return jar;
	}

	private File createTempDir(final String prefix) throws IOException {
		final File dir = File.createTempFile(prefix, "");
		assertTrue(dir.delete());
		assertTrue(dir.mkdirs());
		tempFiles.add(dir);
		return dir;
	}

	private static void writeUtf8(final File file, final String content)
			throws IOException {
		final Writer writer = new OutputStreamWriter(new FileOutputStream(file),
				"UTF-8");
		try {
			writer.write(content);
		} finally {
			writer.close();
		}
	}

	private static void deleteRecursively(final File f) {
		if (f.isDirectory()) {
			final File[] children = f.listFiles();
			if (children != null) {
				for (final File child : children) {
					deleteRecursively(child);
				}
			}
		}
		f.delete();
	}

	private static boolean isExposed(final int modifiers) {
		return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
	}

	private static void assertCleanType(final String owner, final Type type) {
		if (type == null) {
			return;
		}
		final String description = type.toString();
		assertFalse(
				"Shaded/internal type leaked in " + owner + ": " + description,
				description.contains("internal"));
		assertFalse("Core type leaked in " + owner + ": " + description,
				description.contains("org.jacoco.core."));
		assertFalse("ASM type leaked in " + owner + ": " + description,
				description.contains("org.objectweb.asm."));
		assertFalse(
				"TIA companion type leaked in " + owner + ": " + description,
				description.contains("org.jacoco.tia."));
	}

}
