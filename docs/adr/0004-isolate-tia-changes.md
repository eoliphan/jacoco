# Keep TIA changes to upstream modules small and opt-in

The [fork design](../tia-architecture-and-roadmap.md) puts new TIA functionality
in Java 21 companion modules and limits changes in JaCoCo core and the agent
runtime to integration points that need them. This lets the fork use modern
Java APIs while keeping upstream bytecode support and compiler filters easier
to merge. The design calls for preserving standard JaCoCo behavior when TIA
is disabled.
