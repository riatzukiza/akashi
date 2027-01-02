---
kind: epic
title: People and agents may do what you allow
state: draft
slug: who-may-do-what
id: AK-009
tags: [policy, actors, security]
---

# People and agents may do what you allow

As an [administrator](../user-journeys/akashi-personas.md#administrator), I want to say what each person and agent may see and do, and to see who did what, so that I can let agents work without giving them everything.

## Requirements

- Every event says who it came from.
- Credentials are kept in one place, not in environments.
- What an agent may do is decided by rules, in the main process, and refused with a reason.

## Acceptance criteria

- [ ] An agent that asks for something it may not do is refused, and the refusal is in the log with its name.
- [ ] Taking back its access works at once.

## Dependencies

It is done when these stories are:

- [The log says who did it](actors-in-the-log.md): who.
- [Tokens are kept safely](tokens-out-of-the-environment.md): with what.

More stories follow once it is known what there is to build on.

## Blockers

The vision note names Axxium. By its README that is a server with a PostgreSQL database. The owner decided on 2027-01-01 to find out first what it can do.

## Related tickets

- [Find out what Axxium can do for Akashi](axxium-fit.md) comes first.
- [Tests for what strangers can send in](threat-checks.md) is about what strangers can send in, and needs none of this.
- [A stable Akashi that people and agents can ask](stable-service.md) only reads until this is there.
