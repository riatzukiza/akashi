---
kind: story
title: New windows open where they belong
state: draft
slug: new-windows-have-a-place
id: AK-037
tags: [i3, windows]
---

# New windows open where they belong

As an [emacser](../user-journeys/akashi-personas.md#emacser), I want windows that Akashi opens to go to the right place in i3, so that I don't have to move each of them.

## Requirements

- For each kind of window you can say where it goes: beside the one it was opened from, as a tab with others like it, on a workspace, or floating.
- It learns nothing by itself. What you choose holds until you change it.
- Files opened in Emacs follow the same rules, where that needs a new frame.

## Acceptance criteria

- [ ] With "documents as tabs together" set, the third document is a tab beside the second, whatever has the focus.
- [ ] A window that is opened in the background doesn't take the focus.
- [ ] Without i3 nothing changes.

## Dependencies

- [Several documents open at once](many-documents.md): until then there is one window of each kind, and little to place.

## Constraints

- Must: only move Akashi's own windows, and frames it asked for.
- Should: be set on the map of workspaces, and not in a file.

## Related tickets

- [Many viewers open, each in its place](viewers-side-by-side.md)
- [Put a workspace back as it was at a moment](workspace-as-it-was.md)

## Tasks

- [ ] Rules and what they come to as i3 commands in `desktop.cljc`, with tests.
- [ ] Have `window/open` tell what it was opened from.
