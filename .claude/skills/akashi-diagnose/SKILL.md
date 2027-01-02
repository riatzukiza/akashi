---
name: akashi-diagnose
description: Find out what is wrong or what to do next across the user's projects with Akashi's graph - blocked pull requests, failing workflows, crashing containers, conflicting package versions, circular namespaces - and trace a problem to its cause and to what it affects. Use it for questions like "what needs my attention", "why is this blocked", "what breaks if I change this" or "is someone already working on this".
---

# Finding and reasoning about problems with Akashi

Read the skill `akashi-graph` first: it says how to ask, and what not to trust.

## What needs attention

```sh
akashi status
akashi ask '{problems {cause failing total}}'      # then resources(first: 5) {id label} of those that matter
```

Akashi groups by cause: many things with one cause are one problem. `failing` is broken now, and
`stopped` ended or needs a look. It only knows the kinds of problem it has rules for, so an empty
list doesn't mean that all is well.

## From a symptom to its cause

1. Get the thing, with what it waits for and what it is linked to:

   ```sh
   akashi ask 'query($id: ID!) {resource(id: $id) {label problem {severity cause}
     attributes {name value} relations {relation direction count} events(first: 10) {at type source}}}' '{"id": "ID"}'
   ```

2. See whether others have the same: the group in `problems`, or `find` by the attribute that stands out.
   The same cause in several places points to something they share.
3. Look for what they share with `path` between two of them, or `links` of each. Without `throughHubs`
   it leaves out people and repositories, which link everything and explain little.
4. See what changed before it began, with `events(about: ...)` of the thing and of what it depends on.
5. Check the cause at its source: the log, the diff, the run. Two things that are linked, or happened
   one after the other, are a lead and not yet a cause.

## What a change affects

`reach` with `direction: in` and the relations `requires`, `uses macros from`, `depends on` and `develops with`
gives all that needs a namespace, project or package, the nearest first. For a file, go by `links` to what it
defines and which pull requests change it. Files that Akashi didn't take in are missing, so compare those
next to it with grep. Report the total as "at least", and the kinds.

## Pull requests

- `github/waits-for` is what one waits for first, `github/waits-also` what else. Yours and open:
  `[?node :github/yours? true] [?node :github/state "open"] [?node :github/waits-for ?what] [(not= ?what "nobody")]`
- One that waits for `another pull request` is stacked on it. GitHub may still call it clean: merging it would
  only bring it into the branch below. This isn't in `problems`, and is often the commonest reason.
- To find what holds up most, take the open ones that wait for something else and ask for
  `links(relation: "stacked on", direction: in) {total}` of each. For the few that have any,
  `(held-up-by ?selected ?node)` with `selected` counts all that wait, all the way up.
- Before starting on something, look whether it is being done: `search` for its name among the kinds
  `issue`, `pull-request` and `branch`, and `(same-work ?selected ?node)`.

## What to report

- What is wrong, since when, and what it affects, each with the ids you go by.
- Which part the graph shows, which you checked at the source, and which is a guess.
- What you would do first, and why. Change nothing unless you were asked to.
