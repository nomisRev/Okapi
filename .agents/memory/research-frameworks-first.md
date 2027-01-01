---
name: research-frameworks-first
description: A claim about another framework is read from tools/review/research-frameworks/, never from memory or the web alone
metadata:
  type: feedback
---

A claim about what another framework or library does is read from its source in `tools/review/research-frameworks/` (links and shallow clones, listed in its `README.md`) and cites a path. A missing reference is cloned there and given a row.

**Why:** On 2026-12-25 I told Simon that PAR, DPoP, introspection and request objects were things "none of the mainstream client libraries do by default". He asked "Did you really review the reference frameworks in ~/Developer?" I had not: the claim was from memory. The sources show PAR on by default in ASP.NET Core, Duende and OpenIddict, and introspection in Ktor, Spring, Quarkus. He then asked for the subfolder ("take the subfolder approach for our research") and to extend it with strong references.

**How to apply:** Before a comparison, check `tools/review/research-frameworks/oauth-matrix.md` or read the source; say which claims were opened by hand and which a helper reported. Related: [[typed-http-how-to-ask]], [[strictness-needs-a-standard]].
