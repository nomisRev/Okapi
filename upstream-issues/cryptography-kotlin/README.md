# Findings in cryptography-kotlin 0.6.0

Two findings from building `http-jwt`, each with a reproducer and a draft of an issue. Nothing is filed: the drafts
are here to be reviewed first. `http-jwt` guards against both itself, so neither blocks this project.

| Folder | Finding | Reproduced |
|---|---|---|
| [`1-ecdsa-verify-ends-the-process-on-cryptokit`](1-ecdsa-verify-ends-the-process-on-cryptokit/ISSUE.md) | The CryptoKit provider ends the process when an ECDSA signature cannot be parsed (`try!` in `DwcEcdsa.swift`). | Yes, on `macosArm64`, for the RAW and the DER format. |
| [`2-mac-verify-stops-at-the-first-wrong-byte`](2-mac-verify-stops-at-the-first-wrong-byte/ISSUE.md) | Four providers compare a MAC with `contentEquals`, which stops at the first wrong byte. | The code is there in all four. The timing shows with the Apple and CryptoKit providers (21 to 34 ns), and barely or not with the JDK provider (0 to 4 ns). |

Each folder is a project of its own with the Kotlin Toolchain wrapper, and is not a module of `typed-http`. Run the
commands of its `ISSUE.md` inside the folder. The first run downloads the two libraries and, for macOS, links a native
program.

Both were read at tag `0.6.0` and on `main` at `f3fca54` (2026-12-10): the code is the same in both.
