# Carry a versioned probe layout fingerprint with TIA evidence

Two policies can assign different meanings to the same number of probes in
the same class. Store a versioned fingerprint of the instrumentation policy
and ordered probe meanings with TIA evidence and cached mappings, leaving
the standard `.exec` format unchanged.

Reject reuse across layouts unless the relevant observations have
[verified compatible meanings](0010-probe-layout-compatibility.md).
An extended layout can have a different fingerprint yet share a verified
standard prefix. A missing tail supplies no method-entry evidence.
