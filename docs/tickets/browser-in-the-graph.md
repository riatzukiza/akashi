---
kind: epic
title: The browser in the graph
state: draft
slug: browser-in-the-graph
id: AK-008
tags: [browser, privacy]
---

# The browser in the graph

As a [researcher](../user-journeys/akashi-personas.md#researcher), I want the tabs I have open and the way I came to each on the graph, so that I can close them without losing what I found.

## Requirements

- Windows, tabs, pages visited, the path through each tab, and what those pages link to are on the graph.
- You decide what is never told.

## Acceptance criteria

- [ ] From a note that names a page, the tab it is open in is one click away, and so is the page that led there.
- [ ] Nothing of a private window ever reaches Akashi.

## Dependencies

It is done when these stories are:

- [Open tabs, and how you got to them](browser-tabs.md): what is open, and how you got there.
- [Pages you visit are linked to what they point at](pages-link-to-things.md): what those pages lead to.

## Blockers

README and code promise now that "which pages you read isn't recorded". The owner has to agree to change that for who installs the extension.

## Related tickets

- [How a browser talks to Akashi](browser-bridge.md) is the line between the two, and comes first.
