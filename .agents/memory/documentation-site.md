---
name: documentation-site
description: The GitHub Pages site of typed-http (endpoint4k) - its motto, its tools, its voice, and what Simon decided about it
metadata:
  type: project
---

Simon's words (2026-12-23): MkDocs, with "OpenSavvy Ivan Canet['s] dokka integration" for the API reference (Dokka for MkDocs);
"The "Endpoint as a value" needs to be the "motto" so use it and similar terminology"; samples in a new module (`docs-samples`);
the repository is https://github.com/nomisRev/endpoint4k over ssh. No preference between Material for MkDocs and Zensical.

**Voice.** He asked for "my voice" and expected a skill. None exists for docs: the closest is the blog voice in
`~/.claude/projects/-Users-simonvergauwen-Developer-presentations/memory/blog-voice-from-nomisrev-posts.md` (posts in
`~/Developer/nomisrev.github.io/posts/_posts`), which the first pages use. That the docs take the blog voice is my choice, not yet confirmed.

**How to apply:** a Kotlin sample on a page is a region of `docs-samples`, tested by `./kotlin test`; never paste code into a page.
His own opinions (why a value, the comparison with Tapir, http4k, Ktor) are left as placeholders, not written for him.
State is in [issue 43](https://github.com/nomisRev/Okapi/issues/43). The API reference comes from our Toolchain port of Dokka for MkDocs in `tools/` (`./kotlin do embedDokka -m docs-samples`); Dokka needs `tools/dokka-analysis-patch` for our language features until Kotlin/dokka#4644 is fixed.

Related: [[typed-http-goal]], [[typed-http-decisions]].
