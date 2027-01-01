---
kind: epic
title: See what agents and programs are doing
state: draft
slug: agents-and-programs-at-work
id: AK-003
tags: [agents, processes, network]
---

# See what agents and programs are doing

As an [orchestrator](../user-journeys/akashi-personas.md#orchestrator), I want to see what every agent and program on my machine is at and what it touches, so that I understand it without reading long session logs.

## Requirements

- An agent session is a thing on the graph, with what it did linked to it.
- Processes and the network have a view that starts from a question: what is this, what started it, what does it hold on to.

## Acceptance criteria

- [ ] With three agents at work in three worktrees, one view tells which is where, what each changed, and which waits for something.
- [ ] From a port that is taken, the process, its parent and its folder are each one click away.

## Dependencies

It is done when these stories are:

- [Agent sessions on the graph](agent-sessions.md): who is at work.
- [See where two agents change the same thing](agents-in-each-others-way.md): where that goes wrong.
- [A view of processes](process-view.md): what runs.
- [Ports and connections on the graph](network-on-the-graph.md): who talks to whom.

## Constraints

- Must not: record the text of sessions, command lines or environments in the log. They can hold secrets.
- Should: cost next to nothing while nothing happens, like the other adapters.

## Priorities and preferences

Sessions first. That is the heart of the vision, and nothing in the code does it yet.
