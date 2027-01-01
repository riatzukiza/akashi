---
kind: epic
title: A stable Akashi that people and agents can ask
state: draft
slug: stable-service
id: AK-002
tags: [service, api]
---

# A stable Akashi that people and agents can ask

As an [orchestrator](../user-journeys/akashi-personas.md#orchestrator), I want an Akashi that is always there and answers questions about the graph, so that I and my agents can find out what is wrong while the development app is being changed.

## Requirements

- It runs beside the development app, and neither notices the other.
- Programs can ask it, and can't change anything through it.
- Agents know when and how to ask.

## Acceptance criteria

- [ ] After logging in to i3, `status` of the API answers, without anything having been started by hand.
- [ ] An agent with the skills finds the cause of a problem that was set up for it, in the graph alone.

## Dependencies

It is done when these stories are:

- [A stable Akashi runs from the moment i3 starts](stable-beside-dev.md): the program that stays.
- [Ask the graph with GraphQL](graph-api.md): what it can be asked.
- [Agents know how to use the graph](agent-skills.md): how agents make use of that.

## Constraints

- Must not: be reachable from a web page, from the network or by another user of the computer.

## Related tickets

- [Questions don't hold up the windows](api-stays-quick.md) keeps it from getting in the way of the windows.
- [People and agents may do what you allow](who-may-do-what.md) comes before anything can be changed through it.
