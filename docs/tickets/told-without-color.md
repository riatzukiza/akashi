---
kind: story
title: Nothing is told by color alone
state: draft
slug: told-without-color
id: AK-049
tags: [accessibility, graph]
---

# Nothing is told by color alone

As someone with [color blindness](../user-journeys/akashi-personas.md#color-blindness), I want problems and kinds to differ by more than color, so that I can tell red from amber.

On the graph, failing and stopped differ by the color of their ring, and failing ones are somewhat larger. Kinds are dots that differ by color and size. In the inspector tones have a shape as well.

## Requirements

- Failing and "needs a look" have different marks on the graph.
- Kinds can be told apart when you are close enough to read names, such as by the icons they have in the panels.
- Rules can mark with a shape besides a color.

## Acceptance criteria

- [ ] In a picture without color, two people can tell failing from stopped.
- [ ] Text has a contrast of at least 4.5 to 1 with what is behind it.
- [ ] Drawing takes no longer, by the trial for frames.

## Related tickets

- [Trials as large as a real graph](trials-at-full-size.md)
- [The graph as a list](graph-as-a-list.md)
- [Usable without a mouse, and without seeing colors](usable-without-the-picture.md)

## Tasks

- [ ] Find out what sigma can draw without a picture for each node.
- [ ] Measure contrast in `style.css`.
