---
kind: story
title: The log says who did it
state: draft
slug: actors-in-the-log
id: AK-045
tags: [log, actors]
---

# The log says who did it

As an [administrator](../user-journeys/akashi-personas.md#administrator), I want every event to say which person or agent it came from, so that I can tell what an agent noted from what I did.

An event has a source: an adapter, or `:user`. Everything that is done through a window counts as the user.

## Requirements

- What comes from a person or an agent has an actor besides its source.
- The inspector and the history show it, and a rule can ask for it.
- Old events are from "you".

## Acceptance criteria

- [ ] A note by an agent and one by you are told apart, and "Notes by agents" is an example rule.
- [ ] A log from before this opens, and its graph is the same.

## Constraints

- Must: an agent can't say that it is someone else. What it says itself is no more than a name until [Find out what Axxium can do for Akashi](axxium-fit.md) is answered, and is shown as that.
- Must not: rewrite the journal.

## Related tickets

- [Agent sessions on the graph](agent-sessions.md)
- [People and agents may do what you allow](who-may-do-what.md)

## Tasks

- [ ] The actor in `event.cljc`, and where `store/->entry` puts it. Clio has an actor, which now has the source.
- [ ] The inspector, the history and a rule.
