---
kind: story
title: Open tabs, and how you got to them
state: draft
slug: browser-tabs
id: AK-042
tags: [browser]
---

# Open tabs, and how you got to them

As a [researcher](../user-journeys/akashi-personas.md#researcher), I want the tabs of my browser on the graph with the pages I came through, so that I can close forty of them and still find my way back.

## Requirements

- Browser windows and tabs are on the graph, linked to the window in i3 and to the page that is open.
- The pages of a tab are linked in the order you went through them, also to the tab it was opened from.
- A click goes to the tab, or opens the page again if it was closed.
- What you visited can be deleted for a day, a site, or all.

## Acceptance criteria

- [ ] Open a page, follow two links, open a third in a new tab, close all: the way is there.
- [ ] A page that a Markdown file links to is the same thing as the one in the tab.
- [ ] Deleting a site leaves nothing of it in any file beside the log.

## Dependencies

- [How a browser talks to Akashi](browser-bridge.md): how it gets here.

## Blockers

Events are never deleted now, but for what is older than 30 days. The owner has to decide whether visits go in the log, or in files of their own like key presses.

## Constraints

- Must: be off until you turn it on.
- Should: leave out pages you were on for only a few seconds, unless they are on the way to another.

## Related tickets

- [The browser in the graph](browser-in-the-graph.md)
- [Pages you visit are linked to what they point at](pages-link-to-things.md)

## Tasks

- [ ] The extension.
- [ ] An adapter, `main/browser.cljs`.
- [ ] Going to a tab, and deleting.
