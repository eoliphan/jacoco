# Preserve individual attempts and combine their evidence

The fork will keep each attempt's evidence and use the union of all attempts
for the invocation. Keeping only the final result could erase a dependency on
an error path exercised by a failed attempt. Keeping only the union would
lose which attempt exercised that path.

Retries share an invocation identity within a run. Cross-build test identity
is separate and can remain unknown when a reliable match is unavailable.
