# 43. A documentation site on GitHub Pages

Material for MkDocs in `mkdocs.yml`, the pages in `docs/`, published by `.github/workflows/docs.yml` to
https://nomisrev.github.io/endpoint4k/. The motto is "Endpoint as a value".

A Kotlin sample on a page is a region of a file in `docs-samples`, included with `--8<-- "docs-samples/src/Start.kt:describe"`.
`./kotlin test` compiles those files and tests what the page says they do, so a page cannot show code that no longer compiles
(issue 14 was the opposite). `check_paths` fails the build of the site for a region that is gone.

`scripts/docs.sh serve` while writing, `scripts/docs.sh build` for what Pages publishes. `scripts/docs_links.py` points a link to a
file outside `docs/` (`../http/src/Part.kt`) at GitHub, so the same Markdown reads well in the repository and on the site.

## Done

- [x] Landing page, Getting started and Endpoint as a value, with their samples in `docs-samples`.
- [x] The existing pages as Guides (forms, validation, OpenAPI, Compose HTML) and Reference (engines, standards).
- [x] The workflow: test the samples, build with `--strict`, deploy to Pages.

## Open

- [ ] Simon's own words for "why" on the page Endpoint as a value: the placeholder under its title.
- [ ] The guides in the voice of the new pages. They are in the terse voice of the code.
- [ ] Guides for errors, security (bearer, OAuth, JWT), streaming, engines and kmp-config.
- [ ] API reference with Dokka for MkDocs (OpenSavvy, `dev.opensavvy.dokka.mkdocs`), below.
- [ ] Material for MkDocs ends its life on 2027-05-05. Zensical, its successor, reads the same `mkdocs.yml`; move when
      Dokka for MkDocs supports it.

## API reference: blocked on Dokka

Dokka for MkDocs is a Gradle plugin, and this build has no Gradle. Its renderer is a plain Dokka plugin
(`dev.opensavvy.dokka.mkdocs:renderer-jvm:0.6.4`), and Dokka's own CLI loads it. Tried on 2026-12-23 on `http`, with the
classpath of `scripts/jvm-classpath.py`:

- Dokka 2.3.1 and the dev build 2.3.0-dev-457 both fail with `TranslatorError` on `http/src/Format.kt:258`,
  `bytes`: "anonymous function Wire@… not analyzed". The function body is `Body([Wire(…)], null)`, a collection literal.
- Dokka's analysis has no way to turn on a language feature (`-XXLanguage:+CollectionLiterals`, `+CompanionBlocks`),
  and every module of ours uses both.

So the reference waits for a Dokka that analyses Kotlin 2.5 with these features. When it does: run the CLI for each module with
the renderer, then `aggregator-jvm` for the multi-module step, and let it write between the `EMBEDDED DOKKA` markers that
`mkdocs.yml` already has (`use_directory_urls: false` is set for it).
