---
kind: story
title: A view of processes
state: draft
slug: process-view
id: AK-026
tags: [processes]
---

# A view of processes

As a [senior developer](../user-journeys/akashi-personas.md#senior-developer), I want a view of what runs, as a tree with the graph around it, so that I find out what makes my machine slow and where it came from.

## Requirements

- A window with the tree of processes, and how much memory and processor time each and its children use.
- Beside it a graph of what has to do with the one selected: window, folder, repository, container.
- The actions that the inspector has now.

## Acceptance criteria

- [ ] A process that keeps one core busy is at the top within ten seconds.
- [ ] From it, its window and the repository it works in are one click away.
- [ ] After an hour in which nothing starts or ends, the log has no new events because of this view.

## Constraints

- Must not: record memory and processor use. They change all the time.
- Must: ask before ending something, in the main process, as now.

## Priorities and preferences

Like the map of workspaces: a level to go into, and not one long list.

## Related tickets

- [Ports and connections on the graph](network-on-the-graph.md) adds ports.
- [See what agents and programs are doing](agents-and-programs-at-work.md)

## Tasks

- [ ] Read use only while the window is open.
- [ ] Window, view and panel, as the table in the README says.
- [ ] A trial for what it costs to have it open.
