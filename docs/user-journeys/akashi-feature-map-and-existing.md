# What Akashi does today

Checked on 2027-01-01 at commit `7f060f3`, in the code and the [README](../../README.md). All 339 tests pass there. The app itself
was not started for this, and nothing was tried on macOS or Windows.

- **Implemented**: it does what the README says, and has tests.
- **Partial**: part of what the vision asks for is there. The gaps say what isn't.
- **Missing**: nothing in the code does it.

Namespaces are written without `akashi.`, so `main.git` is `src/akashi/main/git.cljs`. Tests are in `test/akashi/`, and the
[trials of Olympiad](../../README.md#olympiad) in `trials/akashi/`. "No trial" means that nothing measures it. Gaps link to a ticket where there is one.

What only exists on another branch is not in here, such as the PDFs on GitHub of pull request #13, or the stable daemon and its
API, which were finished later on the same day: see [the stable one](../../README.md#a-stable-one-beside-it) and
[asking from other programs](../../README.md#asking-from-other-programs). They are in `main/api.cljs`, `main/windows.cljs`
and `scripts/akashi.mjs`, tested by `api_test`.

## In short

| Part | Status | Largest gap |
|---|---|---|
| [Log and graph](#log-and-graph) | implemented | a failed write can leave something out for good |
| [Start and background work](#start-and-background-work) | partial | a full disk or a damaged cache can stop it halfway |
| [Time travel](#time-travel) | implemented | 30 days at most |
| [Graph views and rules](#graph-views-and-rules) | implemented | |
| [Layouts and folding](#layouts-and-folding) | partial | by links stops at 10,000 things |
| [Inspectors and notes](#inspectors-and-notes) | implemented | |
| [What is kept between starts](#what-is-kept-between-starts) | partial | open windows and cameras are forgotten |
| [Files and Markdown links](#files-and-markdown-links) | implemented | 5,000 entries per folder |
| [Documents](#documents) | partial | one window, so one document at a time |
| [Editing](#editing) | implemented | up to 256 KB |
| [Git](#git) | partial | no view of its own |
| [GitHub](#github) | partial | no list or view of its own |
| [Dependencies](#dependencies) | implemented | source files of Clojure only |
| [Processes](#processes) | partial | no view of its own, no memory or processor use |
| [Docker](#docker) | implemented | |
| [Network](#network) | missing | |
| [Problems](#problems) | implemented | |
| [Workspaces and i3](#workspaces-and-i3) | partial | new windows land wherever i3 puts them |
| [Emacs](#emacs) | implemented | the only editor |
| [Activity](#activity) | implemented | X only |
| [Discord](#discord) | implemented | |
| [Race to Zero](#race-to-zero) | implemented | |
| [Browser](#browser) | missing | |
| [Agents](#agents) | missing | |
| [Tickets](#tickets) | missing | |
| [Global view](#global-view) | missing | |
| [Who may do what](#who-may-do-what) | partial | one user, who may do everything |
| [Without a mouse or colors](#without-a-mouse-or-colors) | partial | the graph is only a canvas |
| [Measuring](#measuring) | implemented | nothing at the size of a real graph |

## The graph itself

### Log and graph

**Implemented.** Everything that happens is an event with a schema, in a journal of Clio. The graph is a fold over it, in
DataScript. Adapters tell all they see of a thing, and only what is different is recorded.

- Where: `event`, `log`, `projection`, `main.store`, `main.known`, `main.old-log`, `main.index`, and the changed DataScript in `vendor/`.
- Tests: `store`, `projection`, `index`, `disk`, `rebuild`. Trials: `log-trial/recording`, `graph-trial/from-the-log`, `graph-trial/nodes-and-links`, `graph-trial/what-the-index-holds`.
- Gaps: [a failed write can leave an event out of what is known, and close the log for the session](../tickets/log-after-a-failed-write.md).
  [A save can cost an earlier graph its pages](../tickets/saved-tree-keeps-its-pages.md). [A journal can't be created off Linux](../tickets/journal-beyond-linux.md).

### Start and background work

**Partial.** The page comes first. Then the saved graph is read from `graph.db` and goes on with the events since. A log over 8 MB without a
saved graph is gone through in another process, and meanwhile up to some 60,000 things are shown.

- Where: `main.core`, `main.disk`, `main.partial`, `main.rebuild`, `main.background`, `main.session`.
- Tests: `disk`, `rebuild`, `windows`. Trial: `app-trial/a-day-with-it` (a start within 2.5 s with six clones of 2,000 commits).
- Gaps: [five ways in which that other process can end without a whole graph, or with one that is wrong](../tickets/graph-made-in-the-background.md).
  [No trial has a log that is long enough for it](../tickets/trials-at-full-size.md). Node 22.13 is said to be enough, but [it takes 22.15](../tickets/small-review-findings.md).

### Time travel

**Implemented.** The timeline goes to any event of the last 30 days, and all windows with it. Checkpoints make it quick.

- Where: `main.session`, `projection`. In the window: `renderer.panels`.
- Tests: `windows`, `projection`. Trial: `app-trial/a-day-with-it` looks back.
- Gaps: none known besides what the README lists under Limits.

### Graph views and rules

**Implemented.** Up to 8 graphs with a name, hidden kinds, rules and a layout each. Rules are words or DataScript queries that show only, hide,
light up or color. One that takes over a second is stopped.

- Where: `graphs`, `main.views`, `main.feeds`, `wire`, `patch`, `renderer.graph`, `renderer.controls`, `renderer.kinds`.
- Tests: `graphs`, `views`, `windows`, `patch`, `wire`. Trials: `graph-trial/to-a-window`, `graph-trial/what-sending-leaves`.
- Gaps: the drawing itself (`renderer.graph`) has no tests of its own.

### Layouts and folding

**Partial.** "By place" packs things into what they belong to, and folds 500 or more alike. "By links" is a force layout that works 12 ms at a time
and folds 5 or more leaves. What is selected, found or in trouble shows on its bundle. A window of sliders tries out the layout.

- Where: `renderer.layout`, `renderer.force`, `renderer.bundles`, `renderer.playground`.
- Tests: `layout`, `force`, `bundles`. Trials: `graph-trial/usual-layout`, `graph-trial/links-that-pull`.
- Gaps: [above 10,000 things, bundles counted as one, by links isn't done and says so](../tickets/by-links-at-any-size.md). Folding goes by kind and
  place, never by what you look at. [Two graphs can spoil each other's bundles, and sizes can jump back](../tickets/bundles-and-their-layout.md).

### Inspectors and notes

**Implemented.** Any number of inspectors, each taking from the views you choose, and "Hold". Notes, tags and links of your own go in the log and
outlive what they are about.

- Where: `inspectors`, `renderer.facts`, `renderer.panels`, `renderer.ties`, `command`, `main.commands`.
- Tests: `inspectors`, `facts`, `main`, `projection`. No trial.

### What is kept between starts

**Partial.** Kept in small files beside the log: graph views with their rules and the choice of layout (`graphs.edn`), inspectors (`inspectors.edn`),
remembered workspaces (`workspaces.edn`), and whether you record (`recording.edn`). They are left out of the log on purpose: "how you look at things,
not something that happened" (`main.core`).

- Where: `main.core` (`keep!`), `main.graphs`.
- Tests: `graphs`, `desktop`.
- Gaps: [which windows and panels were open, which document you read, the camera and where things were are lost](../tickets/what-you-had-open-comes-back.md).
  [Nothing of this is on the graph](../tickets/akashi-on-its-own-graph.md), which the vision asks for.

## What is on the graph

### Files and Markdown links

**Implemented.** Folders you add are watched. What git ignores is left out. Markdown files are linked to what they point at, wiki links too.

- Where: `main.files`, `main.ignore`, `main.markdown`, `markdown`, `main.address`.
- Tests: `main`, `documents`, `util`. No trial.
- Gaps: a link with `blob/refs/heads/` in it [is read as a branch named `refs`](../tickets/pdfs-on-github.md).

### Git

**Partial.** Clones, branches, up to 20,000 commits each, the files they changed, submodules, and how far a clone is behind. You can stage all, commit,
fetch and switch. Selecting a commit shows what it changed. Quiet clones are hardly asked.

- Where: `main.git`, `main.commands`, `renderer.diff`, `renderer.code`.
- Tests: `git`, `review`. Trials: `git-trial/nothing-new`, `one-commit`, `first-look`, `what-history-holds`.
- Gaps: [there is no git window](../tickets/git-view.md), and staging is all or nothing. [A file can stay away after Emacs closes it](../tickets/small-review-findings.md).

### GitHub

**Partial.** Issues, pull requests with all that was said, reviews, threads, checks, what each pull request waits for and who has to move, stacks,
workflows, runs, self-hosted runners and alerts. Diffs, conversations and the jobs of a run show in the inspector. It never writes to GitHub.

- Where: `main.github`, `main.conversations`, `main.review`, `renderer.review`, `health`.
- Tests: `github`, `conversations`, `review`, `health`, `facts`. Trials: `github-trial/nothing-new`, `some-news`, `what-stays-in-memory`.
- Gaps: [no list of pull requests by what they wait for, and no window of its own](../tickets/github-view.md). Which runner a run is on isn't known.
  Only github.com.

### Dependencies

**Implemented.** Projects, packages from npm and Maven, and Clojure namespaces with what they require.

- Where: `main.deps`. Tests: `main`. No trial.
- Gaps: 300 packages per project. Source files of other languages aren't read.

### Processes

**Partial.** Your own processes after 30 seconds, with their parent, the folder they work in and the window they belong to. The inspector shows the command
line, which is never recorded. Pause, resume, terminate and kill, after a question.

- Where: `main.processes`, `main.commands`, `contents`. Tests: `main`, `contents`. No trial.
- Gaps: [no view of its own, and memory and processor use only as text for one at a time](../tickets/process-view.md).

### Docker

**Implemented.** Containers and images, which folders they mount and which of those are gone, logs, start, stop, restart and remove.

- Where: `main.docker`, `main.mounts`. Tests: `main`. No trial.
- Gaps: [networks and ports aren't read](../tickets/network-on-the-graph.md).

### Network

**Missing.** Nothing reads sockets, ports or connections. Ticket: [Network on the graph](../tickets/network-on-the-graph.md).

### Problems

**Implemented.** What is in trouble has a ring, and the panel groups it by cause. It is worked out and not stored, so better rules also hold for the past.

- Where: `health`, `main.views`, `renderer.panels`. Tests: `health`, `views`, `main`. No trial.

### Discord

**Implemented.** Servers, channels and messages that a bot can see, linked to what they mention. The text is only in a database of its own. It
keeps to the limits that Discord gives.

- Where: `main.discord`, `main.messages`, `renderer.discord`. Tests: `discord`. No trial.
- Gaps: the token comes from [an environment variable](../tickets/tokens-out-of-the-environment.md). [Its pull request had no review](../tickets/late-reviews.md).

### Race to Zero

**Implemented.** Races, cases, solutions, a scoreboard, and where to look next. What isn't merged is drawn as a claim.

- Where: `race`, `classes`, `main.race`, `main.attempts`, `main.plans`, `main.shapes`, `renderer.race`.
- Tests: `race`, `standings`, `attempts`, `classes`, `plans`, `shapes`. No trial.

## Windows and programs

### Documents

**Partial.** One window to read Markdown, issues, pull requests and files on GitHub, web pages as text, and PDFs of up to 40 MB, with what links to it
and what it links to. Find, go back, edit, create what a link points to. Web pages are fetched without cookies or scripts, and never from
your own network.

- Where: `main.documents`, `main.remote`, `main.web`, `main.address`, `renderer.documents`, `renderer.around`, `renderer.prose`, `renderer.pdf`.
- Tests: `documents`, `remote`, `web`, `around`, `prose`. No trial. The [plan](../document-view.md) has what is next.
- Gaps: [one document at a time](../tickets/many-documents.md). [PDFs on GitHub open in the browser](../tickets/pdfs-on-github.md), until #13 is in.

### Editing

**Implemented.** An editor with Vim keys in the inspector, the closer look and Documents. It won't save over a file that changed meanwhile.

- Where: `renderer.editor`, `main.files`. Tests: `main`, `windows`. No trial.

### Workspaces and i3

**Partial.** A map of all workspaces that follows i3's tree, with graphs about what is in each window. Go to, move, float or close a window.
Remember a workspace and put it back, sizes included. Workspaces, windows and layouts are on the graph.

- Where: `desktop`, `main.i3`, `main.windows`, `contents`, `renderer.desktop`, `renderer.tiles`, `renderer.zoom`.
- Tests: `desktop`, `zoom`, `contents`. No trial.
- Gaps: [new windows go wherever i3 puts them](../tickets/new-windows-have-a-place.md). [Only what you remembered can be put back, not how it was at a moment](../tickets/workspace-as-it-was.md).
  Programs aren't started. [Three small faults of the map](../tickets/map-of-workspaces-leftovers.md).

### Emacs

**Implemented.** A map of frames, windows and buffers. Go to one, show, split, save, close, and open files from Akashi. Open files are on the graph.

- Where: `emacs`, `main.emacs` with `emacs.el` and `emacs-act.el`, `renderer.emacs`. Tests: `emacs`, one with a real Emacs. No trial.
- Gaps: no other editor is known.

### Activity

**Implemented.** Off until you start it. Keys, i3 and Emacs commands, and what led to what. Keys are deleted after 30 days, or right away with one button.
A report says which layers of Spacemacs you use.

- Where: `activity`, `main.activity`, `emacs-watch.el`, `emacs-setup.el`, `renderer.activity`. Tests: `activity`. No trial.
- Gaps: not under Wayland. Files are readable by your user only, but not encrypted. [The fixes from its review weren't reviewed themselves](../tickets/late-reviews.md).

### Browser

**Missing.** Akashi opens addresses in your browser and knows nothing of its tabs. Epic: [Browser in the graph](../tickets/browser-in-the-graph.md).

### Agents

**Missing.** You see what an agent leaves behind: processes, files, branches, commits and pull requests. Nothing says that they belong to one session.
Ticket: [Agent sessions](../tickets/agent-sessions.md).

### Tickets

**Missing.** Issues and Markdown files are on the graph, but not as tickets with a state and dependencies.
Epic: [Tickets in Akashi](../tickets/tickets-in-akashi.md).

### Global view

**Missing.** There is one selection that all views share. No view is about all that is open. Ticket: [Global view](../tickets/global-view.md).

## Across all of it

### Who may do what

**Partial.** Windows are sandboxed and only our own page may talk to the app. Commands have closed schemas, name things by id, and ask before
anything destructive. Paths that lead out of your folders are refused. Command lines, environments and keys stay out of the log.

- Where: `command`, `main.commands`, `main.windows`, `main.files`, `main.web`, `app/preload.js`. Tests: `main`, `web`, `documents`, `windows`.
- Gaps: an event says which adapter it came from, or that it was you, but [not which person or agent](../tickets/actors-in-the-log.md). Axxium isn't used.
  [Events from windows that aren't commands have no schema](../tickets/threat-checks.md).

### Without a mouse or colors

**Partial.** Panels are ordinary buttons, lists and fields with names for screen readers, and a visible focus. Claims are hollow. Movement is less when your
system asks for that.

- Where: `renderer.*`, `app/public/style.css`. Tests: none about this. No trial.
- Gaps: [the graph is a canvas that no key or screen reader gets into](../tickets/graph-as-a-list.md). [Kinds, and how bad a problem is, differ mostly by color](../tickets/told-without-color.md).

### Measuring

**Implemented.** Olympiad has 16 trials at three levels, with bounds, baselines, profiles and a count of what no trial covers. CI runs those without a screen.

- Where: `olympiad/`, `trials/`. Tests: `test/olympiad/`.
- Gaps: [no trial at the size of a real graph, and none of how smoothly it draws](../tickets/trials-at-full-size.md). The job isn't required for a merge, as CI computers are shared.
