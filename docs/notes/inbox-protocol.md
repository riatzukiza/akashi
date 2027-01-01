---
slug: inbox-protocol
id: 2027.01.01.14.56.35
kind: process
---

# Inbox Protocol


Text files are placed into the inbox to be dealt with later by breaking them down, composing them, or synthesizing new inbox messages from them.
Most files will be date formatted `YYYY.MM.DD.hh.mm.ss.{extension}`
Some may be given names if copied there or a specific intent was had.

Ideally, we want to be following zettelkasten method as it naturally turns the way I already write notes into a graph
if applied well.

## Structure of an inbox note

- slug
- id
- kind

## Procedure

When an inbox sort is requested:
1. stage and commit any untracked changes in the inbox
2. update markdown frontmatter
3. Rename/move the files with their new slugs
3. stage and commit the updated frontmatter
4. 
