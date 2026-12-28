"""A hook of MkDocs for the links of the site.

- A link from a page to a file outside `docs/` goes to that file on GitHub. The pages in `docs/` link to the code as the
  repository shows it (`../http/src/Part.kt`), and those links work on GitHub; on the site they would lead nowhere.
- On a page of the API (`docs/api`, written by `./kotlin do embedDokka`), a link to a declaration that has no page is text.
  KDoc can name an `internal` declaration, which Dokka does not document: its HTML writes such a name as text, and the
  renderer of Dokka for MkDocs writes a link that leads nowhere. Every other page keeps the strict check of its links.
"""

import logging
import posixpath
import re

REPOSITORY = "https://github.com/nomisRev/endpoint4k/blob/main/"
LINK = re.compile(r"\]\((?!https?:|mailto:|#)([^)\s]+)\)")
API_LINK = re.compile(r"\[([^\]]*)\]\((?!https?:|mailto:|#)([^)\s]+\.md)(#[^)\s]*)?\)")

log = logging.getLogger("mkdocs.hooks.docs_links")


def on_page_markdown(markdown, page, config, files):
    folder = posixpath.dirname(page.file.src_uri)
    if page.file.src_uri.startswith("api/"):
        # Dokka generates these files locally. They have no edit target on GitHub.
        page.edit_url = None
        markdown = unlink_missing(markdown, page, folder, files)

    def rewrite(match):
        target = match.group(1)
        path, _, anchor = target.partition("#")
        # From the root of the repository: `docs/` and the folder of the page in it.
        resolved = posixpath.normpath(posixpath.join("docs", folder, path))
        if resolved.startswith("docs/") or resolved == "docs":
            return match.group(0)
        return "](" + REPOSITORY + resolved + ("#" + anchor if anchor else "") + ")"

    return LINK.sub(rewrite, markdown)


def unlink_missing(markdown, page, folder, files):
    def text(match):
        resolved = posixpath.normpath(posixpath.join(folder, match.group(2)))
        if files.get_file_from_path(resolved) is not None:
            return match.group(0)
        log.info("%s: no page for %s, so its link is text", page.file.src_uri, resolved)
        return match.group(1)

    return API_LINK.sub(text, markdown)
