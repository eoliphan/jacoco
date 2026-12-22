# Match execution data by class ID

JaCoCo uses a [class ID derived from the original class file](../../org.jacoco.doc/docroot/doc/classids.html)
because different versions of a class can share a name while assigning the
same probe ID to different methods. This inherited choice allows multiple
versions to run together, at the cost of requiring matching class files for
analysis. A report can show zero coverage when only a different version ran.
