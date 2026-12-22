# Infer coverage from sparse probes

This fork inherits JaCoCo’s [sparse probe placement](../../org.jacoco.doc/docroot/doc/flow.html)
because observing every edge would increase class size and execution time.
A hit establishes that the instructions required to reach that point ran.
An [implicit exception](../../org.jacoco.doc/docroot/doc/faq.html) can leave
executed instructions without a subsequent hit, so a missed instruction in a
report does not prove that execution never reached it.
