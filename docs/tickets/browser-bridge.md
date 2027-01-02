---
kind: chore
title: How a browser talks to Akashi
state: draft
slug: browser-bridge
id: AK-041
tags: [browser, security]
---

# How a browser talks to Akashi

Before anything of the browser is on the graph, there has to be a way for an extension to tell it that no web page can use.

## Requirements

- Works with Firefox and Chromium.
- Only the extension you installed can connect.
- It is written down what is sent, what is left out, and where that is decided: in the extension, before it leaves the browser.
- Private windows are never told, nor addresses with a key in them, nor sites you name.

## Acceptance criteria

- [ ] An extension that only says "I am here" is connected to the stable Akashi in both browsers.
- [ ] A page that tries the same gets nowhere.
- [ ] A list of addresses with keys in them, as in `web_test`, comes out without.

## Constraints

- Should: use native messaging, and not a port. A port is open to every page and program.
- Must: work with the development app and the stable one running together. One of them gets it.

## Related tickets

- [The browser in the graph](browser-in-the-graph.md)
- [Open tabs, and how you got to them](browser-tabs.md) is the first to use it.
- [Tests for what strangers can send in](threat-checks.md)

## Tasks

- [ ] Try native messaging in both browsers.
- [ ] What is sent, as a schema in `event.cljc`.
- [ ] Use `web/address` for what is left out, or the same rules.
