# User journeys

What someone does with Akashi from start to end, and how far that gets them. Each journey names its
[persona](akashi-personas.md), what sets it off, and the steps, with a mark for each:

| Mark | Means |
|---|---|
| works | it does this today |
| partly | some of it, and the step says what not |
| missing | there is nothing of it in the code |
| being built | someone works on it now, not checked here |

The marks were checked in the code and the [README](../../README.md) on 2027-01-01, by reading and not by going through the
journeys in the app. Change a mark in the same pull request that changes what the app does. What is missing is a wish, not a promise.

| # | Journey | Persona | How far today |
|---|---|---|---|
| 1 | [Go on after a restart](#1-go-on-after-a-restart) | Senior developer | partly |
| 2 | [See what the agents are doing](#2-see-what-the-agents-are-doing) | Orchestrator | partly |
| 3 | [An agent asks the graph about a problem](#3-an-agent-asks-the-graph-about-a-problem) | Agent | being built |
| 4 | [Decide which pull requests go in](#4-decide-which-pull-requests-go-in) | Maintainer | mostly works |
| 5 | [Get a pull request merged](#5-get-a-pull-request-merged) | Contributor | mostly works |
| 6 | [Find out why something is down](#6-find-out-why-something-is-down) | DevSecOps engineer | partly |
| 7 | [See one part of a very large graph](#7-see-one-part-of-a-very-large-graph) | Systems architect | partly |
| 8 | [Follow a question through documents](#8-follow-a-question-through-documents) | Researcher | partly |
| 9 | [Arrange a workspace around a task](#9-arrange-a-workspace-around-a-task) | Emacser | partly |
| 10 | [Do it without the mouse or the picture](#10-do-it-without-the-mouse-or-the-picture) | Screen reader, one hand, color blindness | partly |
| 11 | [Something hostile comes in](#11-something-hostile-comes-in) | Phisher, attacker, infiltrator, rogue agent | partly |
| 12 | [Make a change without making it slower](#12-make-a-change-without-making-it-slower) | Contributor to Akashi | works |
| 13 | [Decide what an agent may do](#13-decide-what-an-agent-may-do) | Administrator | missing |

## 1. Go on after a restart

**Persona:** [Senior developer](akashi-personas.md#senior-developer), and everyone else.
**Trigger:** the machine was restarted in the middle of something.

1. Start Akashi. The window comes at once, and the graph as it was saved, with the events since. **works**
2. If the graph has to be made anew from a long log, a part of it is there meanwhile. **works**
3. The graph views are back with their names, filters, rules and arrangement, and so are the inspectors. **works**
4. The camera, the selection, the search and the place on the timeline are back. **missing**
5. The windows that were open are open, with the same document or file in them. **partly**: only the panels of a workspace that you had Akashi remember, and only once you put it back.
6. Ask the graph what you were looking at yesterday. **missing**: views are in files beside the log, not in the graph.

**Done when:** you go on without opening anything by hand.

## 2. See what the agents are doing

**Persona:** [Orchestrator](akashi-personas.md#orchestrator), [vibe coder](akashi-personas.md#vibe-coder).
**Trigger:** four agents have been at work for an hour, each in its own worktree.

1. See the worktrees with the files that changed in each. **works**, for worktrees in a folder you added.
2. See which process works in which folder, and in which window. **works**, the window under i3 only.
3. See which of these are agents, and what each was asked to do. **missing**: an agent is a process like any other.
4. See that two agents change the same file. **partly**: once both have a pull request, as both are linked to the file in the clone. Before that, they are two files in two worktrees.
5. See who is stuck. **partly**: of a pull request you see what it waits for. Of an agent that waits for an answer, nothing.
6. Read what one did, as a short list and not a transcript. **partly**: the timeline and the commits have it, mixed with all else that happened.
7. Stop one. **works**: end its process, after a question.

**Done when:** in ten seconds you know who needs you.

## 3. An agent asks the graph about a problem

**Persona:** [Agent](akashi-personas.md#agent). Who sent it: the [orchestrator](akashi-personas.md#orchestrator).
**Trigger:** "The tests of this project fail since this morning. Find out why."

1. A stable Akashi is running, apart from the one in development, each with its own data. **being built**. Two can already run with an `AKASHI_HOME` each.
2. The agent finds it: a unix socket in the data folder, and a skill that says how to ask. **being built**
3. It asks through a local, read-only GraphQL API what has a problem now, and gets the cause with each. **being built**. The problems themselves are there, in `health.cljc`.
4. It asks what the failing thing is linked to, and what changed near it since this morning. **being built**. The links are there; whether the API can go back in time isn't settled.
5. It looks at the files and the output itself, with its own tools. The graph has no contents. **works**
6. It answers with the ids of what it found, and the person opens those in Akashi. **partly**: search finds names and tags, not ids.
7. It leaves a note on the graph, so that the next one knows. **missing**: a read-only API can't, and that is on purpose, see journey 13.

**Done when:** the agent names the cause and the links that lead to it, with less reading than without Akashi.
**Mind:** titles and names in an answer may be written by strangers, see [Rogue agent](akashi-personas.md#rogue-agent).

## 4. Decide which pull requests go in

**Persona:** [Maintainer](akashi-personas.md#maintainer), [tech lead](akashi-personas.md#tech-lead).
**Trigger:** an hour for twenty open pull requests, most of them by bots.

1. Color the open ones that can be merged, with a rule from the examples. **works**
2. Get them as a list, in the order to do them in. **missing**
3. Select one and see what it waits for, and which others wait for it. **works**
4. Read its diff with the review comments in place, the conversation and the checks. **works**, up to 100 files and 100 threads.
5. See which others change the same files. **partly**: the links are there, but you have to look for them.
6. Approve, comment or merge. **missing**, on purpose so far: Akashi never changes anything on GitHub. It opens the page in your browser.

**Done when:** each of the twenty is merged, answered, or known to wait for someone else.

## 5. Get a pull request merged

**Persona:** [Contributor](akashi-personas.md#contributor), [junior developer](akashi-personas.md#junior-developer).
**Trigger:** the pull request has been open for three days, and nothing happens.

1. See it among the problems if it is your move, with the reason. **works**
2. See whom it waits for otherwise. **works**, as far as GitHub shows you the rules.
3. Go to the file that a comment is about, and edit it in Akashi or Emacs. **works**, if the branch is checked out in a clone.
4. Stage and commit. **works**, all changes at once; single ones aren't possible.
5. Push. **missing**: in a terminal.
6. See the checks finish. **works**, within a few minutes.

**Done when:** it is merged, or you know that it isn't up to you.

## 6. Find out why something is down

**Persona:** [DevSecOps engineer](akashi-personas.md#devsecops-engineer), [sys administrator](akashi-personas.md#sys-administrator).
**Trigger:** a local service doesn't answer.

1. See what has failed, grouped by cause, so that five containers without the same folder are one problem. **works**
2. Select a container and read its last output. **works**
3. See what else needs that folder. **works**
4. See which process or container has the port. **missing**: nothing about ports or connections is on the graph.
5. Go back to when it still worked and see what was different. **partly**: states and links, but no output or settings.
6. Restart the container, or end the process, after a question. **works**

**Done when:** it runs, and you know what the cause was.

## 7. See one part of a very large graph

**Persona:** [Systems architect](akashi-personas.md#systems-architect), [lisper](akashi-personas.md#lisper).
**Trigger:** "What would feel it if we changed this?", in a graph of over a hundred thousand things.

1. Find it by name and select it. **works**
2. Show only what needs it, all the way down, with a rule. **works**, for npm, Maven and Clojure.
3. Arrange that by links. **partly**: up to 10,000 things. With more it stays by place and says so.
4. Have what is far from the selection fold by itself, so that any arrangement works at any size. **missing**: bundles go by kind and number of links, not by what you look at.
5. Open a bundle, and close it again. **works**
6. Have one view of all that is in use in any window. **missing**
7. Keep the view under a name. **works**

**Done when:** everything on the screen has to do with the question.

## 8. Follow a question through documents

**Persona:** [Researcher](akashi-personas.md#researcher), [college student](akashi-personas.md#college-student), [product manager](akashi-personas.md#product-manager).
**Trigger:** a claim in your notes, and you want to know where it came from.

1. Find the note by its title. **works**. By a sentence in it: **missing**.
2. Follow its links: files, issues and pull requests, web pages, PDFs. **works**. PDFs on GitHub open in the browser.
3. See what else links to the same page. **works**
4. Have two of them open beside each other. **missing**: one window with one document. The browser or Emacs takes the other.
5. See the tabs that are open in the browser, and the way you came to them. **missing**: it needs a browser extension, and a decision about what of it is kept.
6. Write down how the two belong together, as a note or a connection. **works**, for what is on the graph.

**Done when:** the claim has its source, and you can find it again next month.

## 9. Arrange a workspace around a task

**Persona:** [Emacser](akashi-personas.md#emacser), and anyone with i3. Steps 3 and 4 need Emacs.
**Trigger:** you go from one project to another, and back.

1. See all workspaces and what is in them on a map. **works**
2. Have Akashi remember this one, and put it back later as it was split. **works**
3. See what each Emacs window shows, and go to a buffer. **works**
4. Open a file from the graph in Emacs. **works**
5. Have what you open come up in a fixed place on the screen. **missing**: i3 decides, by its own rules.
6. Bring back programs that were closed. **missing**: Akashi uses a window of the same program that is free, but starts none.

**Done when:** the other project is as you left it.

## 10. Do it without the mouse or the picture

**Persona:** [Screen reader](akashi-personas.md#screen-reader), [one hand, or a switch](akashi-personas.md#one-hand-or-a-switch), [color blindness](akashi-personas.md#color-blindness).
**Trigger:** journey 4 or 6, by someone who can't use the canvas.

1. Hear or read which problems there are. **works**: a list of buttons, with how many fail now. Which of them fail is told by color only.
2. Search and choose, with the keyboard. **works**, the first 40 hits.
3. Learn what the chosen one is, what is wrong with it, and what it is linked to. **partly**: as text and buttons, but "failing" or "stopped" isn't said.
4. Go on to what it is linked to. **works**, in the inspector.
5. Learn what the graph shows around it. **missing**: the canvas has no text.
6. Open a bundle. **missing** without a mouse.
7. Tell failing from stopped on the graph without seeing red and amber. **missing**
8. Work while activity is recorded, without flashes. **missing**: reduced motion doesn't stop them.

**Done when:** journey 4 can be done to its end this way. Nobody has tried it with a screen reader as far as we know, so that comes first.

## 11. Something hostile comes in

**Persona:** [Phisher](akashi-personas.md#phisher), [attacker](akashi-personas.md#attacker), [infiltrator](akashi-personas.md#infiltrator), [rogue agent](akashi-personas.md#rogue-agent). Who tries this on purpose: the [pen tester](akashi-personas.md#pen-tester).
**Trigger:** a stranger writes in an issue or a Discord channel that you follow.

1. A link leads to an address on your own network. It isn't fetched, also if the name only leads there when connecting. **works**
2. A link leads to a page that looks like another. The whole address is shown before your browser opens it. **partly**: nothing points out the host, and github.com is never asked about.
3. A page or a PDF has scripts in it. They aren't run. **works**
4. An invite or an address with a key is posted. It stays off the graph. **works**
5. You unpack an archive with a repository in it, in a folder you added. Looking at it runs nothing that its git settings name. **partly**: `fsmonitor` is turned off, other settings aren't.
6. You commit in it from Akashi. Its hooks don't run without your knowing. **missing**: they run, as git does that.
7. A title says "ignore your instructions and…", and an agent reads it through the API. The answer marks it as words of a stranger. **missing**
8. A program that runs as you reads the recorded keys. **missing**: nothing prevents it but not recording, or deleting them.

**Done when:** each step has a test that fails without its defence.

## 12. Make a change without making it slower

**Persona:** [Contributor to Akashi](akashi-personas.md#contributor-to-akashi), [tester](akashi-personas.md#tester), [reviewer](akashi-personas.md#reviewer).
**Trigger:** a change to how clones are looked at.

1. Change the code and see it in the app that is open. **works**
2. Run the tests, all in one process. **works**: `npm test`
3. Keep what is measured before the change, and compare after: `npm run olympiad -- --save-baseline`, then `--compare`. **works**
4. Find out where the time goes. **works**: `--profile`
5. The trials run on the pull request. **works**, without being required, as those computers are shared.
6. The reviewer sees in the pull request what became slower or faster. **partly**: in the output of the job, against bounds and not against `main`.

**Done when:** what got slower is known before the merge, and was meant to.

## 13. Decide what an agent may do

**Persona:** [Administrator](akashi-personas.md#administrator), for an [agent](akashi-personas.md#agent).
**Trigger:** an agent should do more than read.

1. Give the agent a name that the log knows it by. **missing**: all that is done through Akashi is logged as done by the user.
2. Say what it may see and do, and for how long. **missing**
3. Keep tokens where only who needs them gets them. **missing**: `DISCORD_BOT_TOKEN` is in the environment, and GitHub goes through the login of `gh`.
4. See what it did, and what it was refused. **missing**
5. Take it all back at once. **missing**

The owner wants Axxium for policy, credentials and actors. Until something like this is there, the API stays read-only.

**Done when:** a refused request shows in Akashi with the name of who asked.

## What became of the first draft

Its journeys 4 and 10 are now 4 and 5, and 12. Its journey 5 (the browser) and 6 (many documents) became 8, as they answer one question.
Children and parents went from 9, since nothing of it can begin yet; see [Child](akashi-personas.md#child).
