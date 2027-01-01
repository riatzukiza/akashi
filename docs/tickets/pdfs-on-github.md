---
kind: story
title: PDFs on GitHub open in Documents
state: draft
slug: pdfs-on-github
id: AK-019
tags: [documents, github]
---

# PDFs on GitHub open in Documents

As a [researcher](../user-journeys/akashi-personas.md#researcher), I want PDFs in repositories on GitHub to open like those in my folders, so that I don't have to leave for the browser.

Pull request #13 does this, and one finding of its review is open: `raw/refs/heads/main/a.pdf` is read as a branch `refs`. At 7f060f3 the same goes for `blob/refs/heads/main/a.md`, which gives `github-file:o/n@refs:heads/main/a.md` (reproduced).

## Requirements

- Addresses with `refs/heads/` and `refs/tags/` lead to that branch or tag, for `blob`, `tree` and `raw`.
- #13 is merged.

## Acceptance criteria

- [ ] `remote_test` has each of these addresses.
- [ ] A PDF in a public repository opens from a link in a Markdown file.

## Constraints

- Should: a branch with a "/" in its name stays as unclear as it is. That takes asking GitHub.

## Related tickets

- [The log and the graph can be trusted](sound-foundation.md)
- [Several documents open at once](many-documents.md)

## Tasks

- [ ] Leave out the prefix in `main/address.cljs`.
- [ ] Bring `document-pdfs` up to date with `links-layout`, as both change the README.
- [ ] Answer the thread on #13.
