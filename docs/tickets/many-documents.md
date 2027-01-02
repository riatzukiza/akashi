---
kind: story
title: Several documents open at once
state: draft
slug: many-documents
id: AK-034
tags: [documents, windows]
---

# Several documents open at once

As a [researcher](../user-journeys/akashi-personas.md#researcher), I want several documents open beside each other, so that I can compare them and keep one in view while I follow links in another.

There is one Documents window with one trail. The next document takes the place of the one before.

## Requirements

- "Open beside" on a link and in the inspector gives another window, with a trail of its own.
- Each view sends to the one you choose, as graphs do with inspectors, and a document can be held.
- A file can be edited in one of them at a time.

## Acceptance criteria

- [ ] Two Markdown files, a PDF and a web page are open at once. Each goes back and forward by itself.
- [ ] Ten of them don't make the app use ten times as much. Lists of links are worked out once.

## Constraints

- Must: documents that are elsewhere are still fetched only when you go to them.
- Should: use `inspectors.cljc`, or what it does, and not a third way to tie windows together.

## Related tickets

- [New windows open where they belong](new-windows-have-a-place.md) says where they go.
- [Windows come back after a restart](what-you-had-open-comes-back.md) has to keep all of them.
- [Many viewers open, each in its place](viewers-side-by-side.md)

## Tasks

- [ ] `:documents` in the session becomes several, each with an id.
- [ ] Windows, views and events by that id.
- [ ] Ties and holding.
