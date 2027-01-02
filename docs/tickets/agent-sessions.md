---
kind: story
title: Agent sessions on the graph
state: draft
slug: agent-sessions
id: AK-024
tags: [agents]
---

# Agent sessions on the graph

As an [orchestrator](../user-journeys/akashi-personas.md#orchestrator), I want each session of an agent on the graph with what it did, so that I see in a few seconds what all of them are at.

## Requirements

- A session is a thing with the program, when it began, when it last did something, and whether it works, waits for you or has ended.
- It is linked to its process, its folder or worktree, the branch, the files it changed, its commits and pull requests, and the sessions it started.
- The inspector can show the last messages, fetched on the spot.

## Acceptance criteria

- [ ] With two sessions in two worktrees and one helper session, the graph has three, linked to the right folders and to each other.
- [x] One that waits for an answer is told apart from one that works.
- [x] A search of the whole journal finds no text from a session.

## What they write

| Program | Where | What |
|---|---|---|
| Claude Code | `~/.claude/projects/*/*.jsonl`, helpers in `*/subagents/`, `~/.claude/sessions/<pid>.json` while one runs | a line for each message and tool, added as it goes |
| OpenCode | `~/.local/share/opencode/opencode.db`, tables `session_v2` and `session_message` | tools are in the JSON of a message |
| Antigravity | `~/.gemini/antigravity*/conversation_summaries.db` and `brain/<id>/.system_generated/logs/transcript.jsonl` | the values of a tool are JSON in JSON |

None of this is a documented format, so an update of one of them can end it.

## Constraints

- Must not: write the text of a session to the log.
- Must: say where a link is a guess, as Activity does.
- Should: read only what was added to a file, as sessions get long.

## Priorities and preferences

Begin with files that an agent writes anyway. Asking agents to report themselves comes after that.

## Related tickets

- [See what agents and programs are doing](agents-and-programs-at-work.md)
- [The log says who did it](actors-in-the-log.md) gives them a name that can be trusted.

## Tasks

- [x] Find out what the first agent writes, and write that down here.
- [x] Kinds `:session`, and an adapter.
- [x] Links to processes, folders, files and pull requests.
- [x] Links to the repository on GitHub, for sessions whose folder is gone.
- [x] Links to the commits a session made.
- [x] Tell a command that changed a file from one that read it.
- [x] Hooks, so that it shows at once, and when a session waits for a permission.
- [x] A filter "Only agents", and an example rule.
