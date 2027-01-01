# 43. A documentation site on GitHub Pages

Material for MkDocs in `mkdocs.yml`, the pages in `docs/`, published by `.github/workflows/docs.yml` to
https://nomisrev.github.io/endpoint4k/. The motto is "Endpoint as a value".

A Kotlin sample on a page is a region of a file in `docs-samples`, included with `--8<-- "examples/docs-samples/src/Start.kt:describe"`.
`./kotlin test` compiles those files and tests what the page says they do, so a page cannot show code that no longer compiles
(issue 14 was the opposite). `check_paths` fails the build of the site for a region that is gone.

`scripts/docs.sh serve` while writing, `scripts/docs.sh build` for what Pages publishes. `scripts/docs_links.py` points a link to a
file outside `docs/` (`../http/src/Part.kt`) at GitHub, so the same Markdown reads well in the repository and on the site.

## Done

- [x] Landing page, Getting started and Endpoint as a value, with their samples in `docs-samples`.
- [x] The existing pages as Guides (forms, validation, OpenAPI, Compose HTML) and Reference (engines, standards).
- [x] The workflow: test the samples, build with `--strict`, deploy to Pages.
- [x] API reference with Dokka for MkDocs (OpenSavvy), its Gradle plugin ported to the Toolchain in `tools/`, below.

## Open

- [ ] Simon's own words for "why" on the page Endpoint as a value: the placeholder under its title.
- [ ] The guides in the voice of the new pages. They are in the terse voice of the code.
- [ ] Guides for errors, security (bearer, OAuth, JWT), streaming, engines and kmp-config.
- [ ] `http-fetch` on the reference: a `kmp` module of one platform, `wasmJs`, whose code is not common code. It needs a source set
      for `wasm`, with the klibs of its libraries.
- [ ] The code of a `kmp` module for one platform (`src@jvm`): a source set per platform, with its klibs (the `.module` of each
      library names them) and the Kotlin/Native distribution for the native ones. Done by hand on `http` on 2026-12-23: it works,
      and the pages show nothing more while all the code is common. Modules with platform sources opt into documenting
      just `src` with `commonOnly: true` until the renderer supports those source sets.
- [ ] Delete `tools/dokka-analysis-patch` when Dokka passes the language features of a module to its analysis
      (Kotlin/dokka#4644, #4665).
- [ ] Material for MkDocs ends its life on 2027-05-05. Zensical, its successor, reads the same `mkdocs.yml`; move when
      Dokka for MkDocs supports it.

## API reference: Dokka for MkDocs on the Toolchain

Dokka for MkDocs is a Gradle plugin, and this build has no Gradle. Its renderer and aggregator are plain Dokka plugins, which
Dokka's CLI loads, so `tools/` ports the Gradle part to two plugins of the Toolchain:

- `tools/dokka-mkdocs`, enabled in `http`, `http-openapi`, `http-netty`, `http-java`, `http-okhttp`, `kmp-jwt` and `http-jwt`: the task
  `document` runs Dokka's CLI with the renderer on the module, into `build/dokka-mkdocs/modules/<module>`, templates left for the
  next step. `./kotlin do dokka -m http` runs it alone.
  - A `kmp` module is its common code, analysed as common code against the `commonMain` klib of each library: the metadata jar
    that the library's Gradle module metadata names, unpacked as the Kotlin Gradle plugin unpacks it. A page tags its
    declarations `common`, as Gradle's Dokka does for a `commonMain`.
  - The Toolchain gives a plugin no jar and no klib of the modules of this project, so the code of the modules a module depends
    on is a source set of its own, analysed and not documented (`perPackageOptions` suppresses all of it). A link to them goes to
    their own pages.
  - A page links to the documentation of kotlinx.coroutines, kotlinx-io, kotlinx.serialization, kotlinx-datetime, Arrow,
    cryptography-kotlin and Netty when the library is on the classpath, and Dokka adds the standard library and the JDK. A module
    adds more with `links:` in `plugins: { dokka-mkdocs: ... }`. OkHttp and Okio publish no `package-list`, so they have no links.
- `tools/dokka-mkdocs-site`, enabled in `docs-samples` with the list of modules: `publish` puts them together with the aggregator,
  and `embed` copies the pages into `docs/api` (git ignores it) and writes their nav between the `EMBEDDED DOKKA` markers of
  `mkdocs.yml`. `./kotlin do embedDokka -m docs-samples` runs all three; `./kotlin do removeDokka -m docs-samples` undoes the
  last two, so that `mkdocs.yml` is the committed one again. The nav is OpenSavvy's code, ported (Apache 2.0).

Dokka 2.3.1 alone fails on our code: `TranslatorError` on the collection literal of `http/src/Format.kt:258`. Its analysis
turns on no language feature but `MultiPlatformProjects`, and the compiler arguments of a module do not reach it
(Kotlin/dokka#4644, #4665). `tools/dokka-analysis-patch` is Dokka's `KotlinAnalysis.kt` with one change: it also turns on the
features of the system property `dokka.languageFeatures`. Its class comes first on Dokka's plugin classpath, so it replaces
Dokka's own, and `document` sets the property from the module's `freeCompilerArgs`.

`scripts/docs_links.py` writes a link of an API page to a declaration without a page (an `internal` one, named by KDoc) as text,
as Dokka's HTML does: the renderer writes a link that leads nowhere, and `--strict` fails on it.
