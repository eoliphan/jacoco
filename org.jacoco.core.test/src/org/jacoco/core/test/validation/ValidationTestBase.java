/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Marc R. Hoffmann - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.core.test.validation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Writer;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IBundleCoverage;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICounter;
import org.jacoco.core.analysis.ICoverageNode;
import org.jacoco.core.analysis.ILine;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.IPackageCoverage;
import org.jacoco.core.analysis.ISourceFileCoverage;
import org.jacoco.core.data.ExecutionData;
import org.jacoco.core.data.ExecutionDataStore;
import org.jacoco.core.data.SessionInfo;
import org.jacoco.core.internal.analysis.CounterImpl;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.test.InstrumentingLoader;
import org.jacoco.core.test.TargetLoader;
import org.jacoco.core.test.snapshot.MethodSnapshot;
import org.jacoco.core.test.validation.Source.Line;
import org.jacoco.core.test.validation.targets.Stubs;
import org.jacoco.report.DirectorySourceFileLocator;
import org.jacoco.report.FileMultiReportOutput;
import org.jacoco.report.IReportVisitor;
import org.jacoco.report.ISourceFileLocator;
import org.jacoco.report.html.HTMLFormatter;
import org.junit.Before;
import org.junit.Test;
import org.junit.runners.model.MultipleFailureException;
import org.objectweb.asm.util.ASMifier;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceClassVisitor;

/**
 * Base class for validation tests. It executes the given class under code
 * coverage and provides the coverage results for validation.
 */
public abstract class ValidationTestBase {

	public static final String ENTRY_PROBES_PROPERTY = "jacoco.validation.entryprobes";

	public static final String COVERAGE_SNAPSHOT_DIR_PROPERTY = "jacoco.validation.coverage.dir";

	protected static final boolean isJDKCompiler = Compiler.DETECT.isJDK();

	public static boolean isEntryProbesEnabled() {
		return parseEntryProbesFlag(System.getProperty(ENTRY_PROBES_PROPERTY));
	}

	static boolean parseEntryProbesFlag(final String rawValue) {
		if (rawValue == null) {
			return false;
		}
		final String trimmed = rawValue.trim();
		if (trimmed.length() == 0 || "false".equals(trimmed)) {
			return false;
		}
		if ("true".equals(trimmed)) {
			return true;
		}
		throw new IllegalArgumentException(
				"Invalid value for " + ENTRY_PROBES_PROPERTY + ": '" + rawValue
						+ "' (expected 'true' or 'false')");
	}

	private static final String[] STATUS_NAME = new String[4];

	{
		STATUS_NAME[ICounter.EMPTY] = "EMPTY";
		STATUS_NAME[ICounter.NOT_COVERED] = "NOT_COVERED";
		STATUS_NAME[ICounter.FULLY_COVERED] = "FULLY_COVERED";
		STATUS_NAME[ICounter.PARTLY_COVERED] = "PARTLY_COVERED";
	}

	private final Class<?> target;

	private final File asmDir;

	private Source source;

	private IBundleCoverage bundle;

	private InstrumentingLoader loader;

	protected ValidationTestBase(final Class<?> target) {
		this.target = target;
		this.asmDir = new File("target/asm/" + target.getSimpleName());
	}

	@Before
	public void setup() throws Exception {
		asmDir.mkdirs();
		// Without cleanup bytecode representation might be in
		// a weird misleading mixed state after multiple runs
		// during construction/modification of validation test in IDE:
		for (File f : asmDir.listFiles()) {
			f.delete();
		}

		final ExecutionDataStore store = execute();
		analyze(store);
	}

	private ExecutionDataStore execute() throws Exception {
		loader = new InstrumentingLoader(target, isEntryProbesEnabled());
		loader.setDefaultAssertionStatus(true);
		run(loader.loadClass(target.getName()));
		return loader.collect();
	}

	protected void run(final Class<?> targetClass) throws Exception {
		targetClass.getMethod("main", String[].class).invoke(null,
				(Object) new String[0]);
	}

	protected Collection<String> additionalClassesForAnalysis() {
		return Collections.emptyList();
	}

	private void analyze(final ExecutionDataStore store) throws IOException {
		final CoverageBuilder builder = new CoverageBuilder();
		final Analyzer analyzer = new Analyzer(store, builder);
		for (ExecutionData data : store.getContents()) {
			analyze(analyzer, data.getName());
		}
		for (String className : additionalClassesForAnalysis()) {
			analyze(analyzer, className);
		}
		final String testClassSimpleName = getClass().getSimpleName();
		bundle = builder.getBundle(testClassSimpleName);
		source = Source.load(target, bundle);
		writeCoverageSnapshotIfRequested(store);
	}

	private void writeCoverageSnapshotIfRequested(
			final ExecutionDataStore store) throws IOException {
		final String snapshotDirPath = System
				.getProperty(COVERAGE_SNAPSHOT_DIR_PROPERTY);
		if (snapshotDirPath == null || snapshotDirPath.trim().length() == 0) {
			return;
		}
		final File dir = new File(snapshotDirPath.trim());
		if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
			throw new IOException(
					"Failed to create coverage snapshot directory: " + dir);
		}
		final File out = new File(dir, getClass().getName() + ".txt");
		final String content = formatCoverageSnapshot(getClass().getName(),
				loader.isEntryProbes(), store, bundle);
		final Writer writer = new OutputStreamWriter(new FileOutputStream(out),
				"UTF-8");
		try {
			writer.write(content);
		} finally {
			writer.close();
		}
	}

	static String formatCoverageSnapshot(final String testClassName,
			final boolean entryProbes, final ExecutionDataStore store,
			final IBundleCoverage bundleCoverage) {
		final StringBuilder sb = new StringBuilder();
		sb.append("testClass=").append(testClassName).append('\n');
		sb.append("entryProbes=").append(entryProbes).append('\n');

		final TreeMap<String, Integer> probeCounts = new TreeMap<String, Integer>();
		for (final ExecutionData data : store.getContents()) {
			probeCounts.put(data.getName(),
					Integer.valueOf(data.getProbes().length));
		}
		for (final Map.Entry<String, Integer> entry : probeCounts.entrySet()) {
			sb.append("probeCount.").append(entry.getKey()).append('=')
					.append(entry.getValue()).append('\n');
		}

		sb.append("---COVERAGE---\n");
		appendNode(sb, "bundle", bundleCoverage.getName(), bundleCoverage);

		final List<IPackageCoverage> packages = new ArrayList<IPackageCoverage>(
				bundleCoverage.getPackages());
		Collections.sort(packages, new Comparator<IPackageCoverage>() {
			public int compare(final IPackageCoverage a,
					final IPackageCoverage b) {
				return a.getName().compareTo(b.getName());
			}
		});
		for (final IPackageCoverage pkg : packages) {
			appendNode(sb, "package", pkg.getName(), pkg);

			final List<IClassCoverage> classes = new ArrayList<IClassCoverage>(
					pkg.getClasses());
			Collections.sort(classes, new Comparator<IClassCoverage>() {
				public int compare(final IClassCoverage a,
						final IClassCoverage b) {
					return a.getName().compareTo(b.getName());
				}
			});
			for (final IClassCoverage cls : classes) {
				appendNode(sb, "class", cls.getName(), cls);

				final List<IMethodCoverage> methods = new ArrayList<IMethodCoverage>(
						cls.getMethods());
				Collections.sort(methods, new Comparator<IMethodCoverage>() {
					public int compare(final IMethodCoverage a,
							final IMethodCoverage b) {
						final int nameCmp = a.getName().compareTo(b.getName());
						if (nameCmp != 0) {
							return nameCmp;
						}
						return a.getDesc().compareTo(b.getDesc());
					}
				});
				for (final IMethodCoverage method : methods) {
					appendNode(sb, "method",
							method.getName() + method.getDesc(), method);
				}
			}

			final List<ISourceFileCoverage> sourceFiles = new ArrayList<ISourceFileCoverage>(
					pkg.getSourceFiles());
			Collections.sort(sourceFiles,
					new Comparator<ISourceFileCoverage>() {
						public int compare(final ISourceFileCoverage a,
								final ISourceFileCoverage b) {
							return a.getName().compareTo(b.getName());
						}
					});
			for (final ISourceFileCoverage src : sourceFiles) {
				appendNode(sb, "sourcefile", src.getName(), src);
				final int first = src.getFirstLine();
				final int last = src.getLastLine();
				if (first >= 0 && last >= first) {
					for (int nr = first; nr <= last; nr++) {
						final ILine line = src.getLine(nr);
						if (line.getStatus() != ICounter.EMPTY) {
							sb.append("line ").append(nr).append(" insn=")
									.append(line.getInstructionCounter()
											.getMissedCount())
									.append('/')
									.append(line.getInstructionCounter()
											.getCoveredCount())
									.append(" branch=")
									.append(line.getBranchCounter()
											.getMissedCount())
									.append('/').append(line.getBranchCounter()
											.getCoveredCount())
									.append('\n');
						}
					}
				}
			}
		}
		return sb.toString();
	}

	private static void appendNode(final StringBuilder sb, final String kind,
			final String name, final ICoverageNode node) {
		sb.append(kind).append(' ').append(name).append(" insn=")
				.append(node.getInstructionCounter().getMissedCount())
				.append('/')
				.append(node.getInstructionCounter().getCoveredCount())
				.append(" branch=")
				.append(node.getBranchCounter().getMissedCount()).append('/')
				.append(node.getBranchCounter().getCoveredCount())
				.append(" line=").append(node.getLineCounter().getMissedCount())
				.append('/').append(node.getLineCounter().getCoveredCount())
				.append(" complexity=")
				.append(node.getComplexityCounter().getMissedCount())
				.append('/')
				.append(node.getComplexityCounter().getCoveredCount())
				.append(" method=")
				.append(node.getMethodCounter().getMissedCount()).append('/')
				.append(node.getMethodCounter().getCoveredCount())
				.append(" class=")
				.append(node.getClassCounter().getMissedCount()).append('/')
				.append(node.getClassCounter().getCoveredCount()).append('\n');
	}

	private void analyze(final Analyzer analyzer, final String className)
			throws IOException {
		final byte[] bytes = TargetLoader
				.getClassDataAsBytes(target.getClassLoader(), className);
		analyzer.analyzeClass(bytes, className);
		saveBytecodeRepresentations(bytes, className);
	}

	private void saveBytecodeRepresentations(final byte[] classBytes,
			final String className) throws IOException {
		final String fileName = className.replace('/', '.');
		final PrintWriter textWriter = new PrintWriter(
				new File(asmDir, fileName + ".txt"));
		final PrintWriter asmWriter = new PrintWriter(
				new File(asmDir, fileName + ".java"));
		InstrSupport.classReaderFor(classBytes)
				.accept(new TraceClassVisitor(new TraceClassVisitor(null,
						new Textifier(), textWriter), new ASMifier(),
						asmWriter), 0);
		textWriter.close();
		asmWriter.close();
	}

	/**
	 * {@link MethodSnapshot#assertSnapshot(Class, String, File, File)} with
	 * predefined file paths.
	 */
	protected final void assertSnapshot(final Class<?> targetClass,
			final String targetMethod, String name) throws Exception {
		name = target.getSimpleName() + "/" + name;
		final String expected = "../org.jacoco.core.test/snapshots/" + name;
		final String actual = "target/snapshots/" + name;
		MethodSnapshot.assertSnapshot(targetClass, targetMethod,
				new File(expected), new File(actual));
	}

	/**
	 * Generates HTML report.
	 */
	@Test
	public final void generate_html_report() throws IOException {
		final File destination = new File("target/reports/" + bundle.getName());
		final IReportVisitor visitor = new HTMLFormatter()
				.createVisitor(new FileMultiReportOutput(destination));
		visitor.visitInfo(Collections.<SessionInfo> emptyList(),
				Collections.<ExecutionData> emptyList());
		final ISourceFileLocator sourceFileLocator = new DirectorySourceFileLocator(
				new File("src"), "UTF-8", 4);
		visitor.visitBundle(bundle, sourceFileLocator);
		visitor.visitEnd();
	}

	/**
	 * All single line comments are interpreted as statements in the following
	 * format:
	 *
	 * <pre>
	 * // statement1() statement2()
	 * </pre>
	 */
	@Test
	public void execute_assertions_in_comments() throws Exception {
		final ArrayList<Throwable> failedAssertions = new ArrayList<Throwable>();
		for (Line line : source.getLines()) {
			String exec = line.getComment();
			if (exec != null) {
				try {
					StatementParser.parse(exec,
							new StatementExecutor(this, line), line.toString());
				} catch (final AssertionError e) {
					failedAssertions.add(e);
				}
			}
		}
		MultipleFailureException.assertEmpty(failedAssertions);
	}

	/**
	 * Source files for validation tests should contain the license header,
	 * which can not contain executable lines, so this test allows to catch
	 * cases when the compiler generates wrong line numbers.
	 */
	@Test
	public void first_line_in_coverage_data_should_be_greater_than_one() {
		assertTrue("First line in coverage data should be greater than one",
				1 < source.getCoverage().getFirstLine());
	}

	@Test
	public void last_line_in_coverage_data_should_be_less_or_equal_to_number_of_lines_in_source_file() {
		assertTrue(String.format(
				"Last line in coverage data (%d) should be less or equal to number of lines in source file (%d)",
				Integer.valueOf(source.getCoverage().getLastLine()),
				Integer.valueOf(source.getLines().size())),
				source.getCoverage().getLastLine() <= source.getLines().size());
	}

	@Test
	public final void all_missed_instructions_should_have_line_number() {
		CounterImpl c = CounterImpl.COUNTER_0_0;
		for (Line line : source.getLines()) {
			c = c.increment(line.getCoverage().getInstructionCounter());
		}
		assertEquals(
				"sum of missed instructions of all lines should be equal to missed instructions of file",
				source.getCoverage().getInstructionCounter().getMissedCount(),
				c.getMissedCount());
	}

	@Test
	public final void all_branches_should_have_line_number() {
		CounterImpl c = CounterImpl.COUNTER_0_0;
		for (Line line : source.getLines()) {
			c = c.increment(line.getCoverage().getBranchCounter());
		}
		assertEquals(
				"sum of branch counters of all lines should be equal to branch counter of file",
				source.getCoverage().getBranchCounter(), c);
	}

	/*
	 * Predefined assertion methods:
	 */

	private void assertCoverage(final Line line, final int insnStatus,
			final int missedBranches, final int coveredBranches) {
		final ILine coverage = line.getCoverage();

		String msg = String.format("Instructions (%s)", line);
		final int actualStatus = coverage.getInstructionCounter().getStatus();
		assertEquals(msg, STATUS_NAME[insnStatus], STATUS_NAME[actualStatus]);

		msg = String.format("Branches (%s)", line);
		assertEquals(msg,
				CounterImpl.getInstance(missedBranches, coveredBranches),
				coverage.getBranchCounter());
	}

	public void assertFullyCovered(final Line line, final int missedBranches,
			final int coveredBranches) {
		assertCoverage(line, ICounter.FULLY_COVERED, missedBranches,
				coveredBranches);
	}

	public void assertFullyCovered(final Line line) {
		assertFullyCovered(line, 0, 0);
	}

	public void assertPartlyCovered(final Line line, final int missedBranches,
			final int coveredBranches) {
		assertCoverage(line, ICounter.PARTLY_COVERED, missedBranches,
				coveredBranches);
	}

	public void assertPartlyCovered(final Line line) {
		assertPartlyCovered(line, 0, 0);
	}

	public void assertNotCovered(final Line line, final int missedBranches,
			final int coveredBranches) {
		assertCoverage(line, ICounter.NOT_COVERED, missedBranches,
				coveredBranches);
	}

	public void assertNotCovered(final Line line) {
		assertNotCovered(line, 0, 0);
	}

	public void assertEmpty(final Line line) {
		assertCoverage(line, ICounter.EMPTY, 0, 0);
	}

	protected void assertLogEvents(String... events) throws Exception {
		final Method getter = Class
				.forName(Stubs.class.getName(), false, loader)
				.getMethod("getLogEvents");
		assertEquals("Log events", Arrays.asList(events), getter.invoke(null));
	}

	protected void assertMethodCount(final int expectedTotal) {
		assertEquals(expectedTotal,
				source.getCoverage().getMethodCounter().getTotalCount());
	}

}
