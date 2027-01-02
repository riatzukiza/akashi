---
kind: story
title: Pages you visit are linked to what they point at
state: draft
slug: pages-link-to-things
id: AK-043
tags: [browser, links]
---

# Pages you visit are linked to what they point at

As a [researcher](../user-journeys/akashi-personas.md#researcher), I want the pages I read linked to the papers, repositories and issues they mention, so that I see which of them lead to the same source.

## Requirements

- Links in the text of a page that you stayed on are on the graph, if they lead to something already there or to GitHub, a PDF or a site you chose.
- The rest can be seen in the inspector.

## Acceptance criteria

- [ ] Two articles that link to one repository are both linked to it.
- [ ] A page with a thousand links adds no more than a set number of things.

## Dependencies

- [Open tabs, and how you got to them](browser-tabs.md): which pages.

## Constraints

- Must not: read pages you are logged in to, unless you chose that site.
- Should: leave out menus and footers, as `web/extract` does.

## Related tickets

- [The browser in the graph](browser-in-the-graph.md)

## Tasks

- [ ] Find the links in the extension, in the part that is there to be read.
- [ ] Limits, and how they show.
