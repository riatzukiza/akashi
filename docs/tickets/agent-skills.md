---
kind: story
title: Agents know how to use the graph
state: draft
slug: agent-skills
id: AK-022
tags: [agents, skills]
---

# Agents know how to use the graph

As an [agent](../user-journeys/akashi-personas.md#agent), I want instructions for asking the stable Akashi, so that I find and reason about problems with it and don't start by searching the whole disk.

Built on the branch `stable-daemon`, and not yet reviewed. What is ticked was seen to work on 2027-01-01.

## Requirements

- A skill for finding out what is wrong now, and one for finding out how something is connected.
- Each says when to use it and when not, and how to tell that the answer is incomplete or old.
- They are in the repository, and work from any project on the machine.

## Acceptance criteria

- [ ] An agent that was told nothing else finds why a pull request can't be merged, and which process works in a given folder.
- [ ] When the service is down, the agent says so and goes on without it.

## Dependencies

- [Ask the graph with GraphQL](graph-api.md): what the skills ask.

## Constraints

- Must: tell agents that what others wrote, like titles and messages, is data and no instruction.

## Related tickets

- [A stable Akashi that people and agents can ask](stable-service.md)
- [Agent sessions on the graph](agent-sessions.md)

## Tasks

- [x] Write the skills.
- [ ] Try each with an agent that doesn't know Akashi, and keep what it got wrong.
