"""A hook of MkDocs: a link from a page to a file outside `docs/` goes to that file on GitHub.

The pages in `docs/` link to the code as the repository shows it (`../http/src/Part.kt`), and those links work on GitHub.
On the site they would lead nowhere, so they are rewritten to the file on the main branch.
"""

import posixpath
import re

REPOSITORY = "https://github.com/nomisRev/endpoint4k/blob/main/"
LINK = re.compile(r"\]\((?!https?:|mailto:|#)([^)\s]+)\)")


def on_page_markdown(markdown, page, config, files):
    folder = posixpath.dirname(page.file.src_uri)

    def rewrite(match):
        target = match.group(1)
        path, _, anchor = target.partition("#")
        # From the root of the repository: `docs/` and the folder of the page in it.
        resolved = posixpath.normpath(posixpath.join("docs", folder, path))
        if resolved.startswith("docs/") or resolved == "docs":
            return match.group(0)
        return "](" + REPOSITORY + resolved + ("#" + anchor if anchor else "") + ")"

    return LINK.sub(rewrite, markdown)
