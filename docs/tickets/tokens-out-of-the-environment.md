---
kind: story
title: Tokens are kept safely
state: draft
slug: tokens-out-of-the-environment
id: AK-046
tags: [credentials]
---

# Tokens are kept safely

As a [DevSecOps engineer](../user-journeys/akashi-personas.md#devsecops-engineer), I want to give Akashi a token once and have it kept where other programs can't read it, so that it isn't in an environment that everything I start can see.

The token of Discord is read from `DISCORD_BOT_TOKEN`. For GitHub, `gh` has its own login, and that is fine.

## Requirements

- A token can be entered in the app, and is kept by the keyring of the desktop.
- It can be seen that there is one, but not what it is. It can be deleted.
- The environment variable still works.

## Acceptance criteria

- [ ] Discord works after a restart without the variable.
- [ ] The token is in no file beside the log in a readable form.
- [ ] Without a keyring it says so and keeps nothing.

## Constraints

- Must: programs that Akashi starts don't get the token in their environment.

## Priorities and preferences

Electron's `safeStorage` before anything of our own. Whether it finds the keyring under i3 is to be tried first.

## Related tickets

- [Find out what Axxium can do for Akashi](axxium-fit.md) may take this over later.
- [A stable Akashi runs from the moment i3 starts](stable-beside-dev.md) starts without a terminal, and so without its environment.
- [People and agents may do what you allow](who-may-do-what.md)

## Tasks

- [ ] Try `safeStorage` under i3.
- [ ] A place to enter it, and a command that never logs it.
