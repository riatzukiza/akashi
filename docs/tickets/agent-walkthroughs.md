---
kind: story
title: An agent walks you through something
state: draft
slug: agent-walkthroughs
id: AK-052
tags: [agents, windows, i3]
---

# An agent walks you through something

As an [orchestrator](../user-journeys/akashi-personas.md#orchestrator), I want an agent to open what it talks about beside each other on an empty workspace, say there what it is about, and get my answer there, so that I can decide without looking everything up.

## Requirements

- The agent says what is shown, at which part, and how it is arranged.
- What it says is in the windows, and I can answer in them.
- My own windows are left alone.

## Acceptance criteria

- [x] Two documents and a file of code are open at once, each at the part it is about, on a workspace that had nothing of mine.
- [x] What I type or click reaches the agent, also when it wasn't waiting at that moment.
- [x] Closing the guide ends it, and the agent is told.
- [x] A later step doesn't take me away from another workspace.
- [x] Nothing that was said is in the log.
- [ ] Two agents can each have one.

## Constraints

- Must: show only what is in the folders that were added, in worktrees of those, or on the graph.
- Must: show what an agent writes as text, without HTML, pictures or links.

## Priorities and preferences

One at a time for now. The views are windows of their own and not Documents or inspectors, so that they never take yours away.

## Related tickets

- [Agent sessions on the graph](agent-sessions.md)
- [Several documents open at once](many-documents.md) is the same for documents that you open yourself.
- [Skills for agents](agent-skills.md)

## Tasks

- [x] `POST /walk`, and `akashi walk`.
- [x] The guide and the views.
- [x] A skill.
- [ ] More than one at a time, and which session each is from.
