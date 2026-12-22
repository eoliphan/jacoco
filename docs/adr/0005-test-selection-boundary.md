# Supply execution evidence to an external test selector

This fork will attribute runtime evidence to tests and leave the rerun
decision to a downstream selector. Even complete probe attribution can miss
a dependency such as a constant inlined into a caller at compile time.
The selector must be able to combine runtime evidence with
[static dependency information](../tia-architecture-and-roadmap.md).
