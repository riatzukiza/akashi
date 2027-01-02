---
kind: story
title: One view of all that is open
state: draft
slug: global-view
id: AK-029
tags: [graph, focus]
---

# One view of all that is open

As an [orchestrator](../user-journeys/akashi-personas.md#orchestrator), I want one graph about everything that is open anywhere in Akashi, so that I see how the things I am busy with are connected.

## Requirements

- Every view tells what it is about: a selection, what an inspector holds, the document that is read, the channel, the buffer, the window.
- One view has all of these in focus, with what is between them.
- It can be seen which view something comes from, and a click goes there.

## Acceptance criteria

- [ ] With a pull request in a held inspector, a document open and a buffer in Emacs, all three are lit up, with the shortest links between them.
- [ ] Closing the document takes it out.
- [ ] Nothing of this is asked for while the view is closed.

## Dependencies

- [By links works at any size](by-links-at-any-size.md): this is mostly focus, and the rest has to fold.

## Related tickets

- [Several documents open at once](many-documents.md) adds more that can be open.
- [The graph folds itself around what you look at](fold-around-the-focus.md)

## Tasks

- [ ] One function in `main/views.cljs` for what each view is about.
- [ ] A way from one to the other that leaves out hubs, as `close` does.
- [ ] The view, with the same controls as the others.
