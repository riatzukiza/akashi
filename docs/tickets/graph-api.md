---
kind: story
title: Ask the graph with GraphQL
state: draft
slug: graph-api
id: AK-021
tags: [api]
---

# Ask the graph with GraphQL

As an [agent](../user-journeys/akashi-personas.md#agent), I want to ask the graph questions in GraphQL, so that I get what I need in one answer and don't have to read the disk of the app.

## Requirements

- One thing by its id, with its attributes and links. Search by words. The queries of rules. Problems by cause. The way from one thing to another. What happened to something.
- It says what there is to ask about: kinds, attributes, relations, rules.
- It says whether the graph is whole and live, and which sources can't be reached.
- Long lists come in parts, with how many there are.

## Acceptance criteria

- [ ] Every example query of the graph views gives the same through the API.
- [ ] A query that takes too long ends with an error that says so, and windows go on.
- [ ] Nothing can be changed: the schema has no mutations.
- [ ] Another user of the computer can't connect.

## Dependencies

- [A stable Akashi runs from the moment i3 starts](stable-beside-dev.md): to have something to ask that is always there. It can be built and tested without.

## Constraints

- Must not: give out what is only in memory or asked for on the spot, like window titles and command lines, before there are rules for who may see it.
- Must: answer from the same rules and index as the windows, and not from a second copy.

## Related tickets

- [Questions don't hold up the windows](api-stays-quick.md)
- [People and agents may do what you allow](who-may-do-what.md) before it can change anything.

## Tasks

- [ ] Schema and answers.
- [ ] Limits on time and size.
- [ ] A command to ask from a terminal.
- [ ] Describe it in the README.
