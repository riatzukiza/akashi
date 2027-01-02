---
kind: story
title: Windows come back after a restart
state: draft
slug: what-you-had-open-comes-back
id: AK-031
tags: [state, windows]
---

# Windows come back after a restart

As a [senior developer](../user-journeys/akashi-personas.md#senior-developer), I want the windows, documents and cameras I had to come back when Akashi starts, so that an update or a crash costs me nothing.

Kept now are graph views, inspectors, remembered workspaces, and whether you record. Not kept are which panels have a window of their own, the document that is read and the way to it, the selection, the camera and which bundles are open.

## Requirements

- All of these come back, and windows come back where they were, as far as i3 or the system lets them.
- A file that is damaged or from an older version costs only what is in it.

## Acceptance criteria

- [ ] With Documents, the activity and an inspector in windows of their own, and a graph zoomed in, a restart shows the same.
- [ ] It works after the app was killed.
- [ ] A document that is gone is left out, without an error.

## Constraints

- Must not: start slower. Windows that were open come after the main one.
- Must not: keep the text of files that were edited but not saved, unless the owner wants that. It is another question.

## Priorities and preferences

In small files beside the log, like `graphs.edn`. That works whatever is decided for [Akashi is on its own graph](akashi-on-its-own-graph.md).

## Related tickets

- [Akashi comes back as you left it](everything-comes-back.md)
- [Put a workspace back as it was at a moment](workspace-as-it-was.md)

## Tasks

- [ ] Keep `:detached` and `:documents` with `keep!`.
- [ ] Have windows tell of their camera now and then, and when they close.
- [ ] A test that starts a session from what was kept.
