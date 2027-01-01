# Personas

Who Akashi is for, who works on it, who it is not for, and who it has to withstand. A profile is here to
decide something: what to build next, what to leave out, what a default should be. All of them are made up.

What a profile says the app does was checked in the [README](../../README.md) and the code on 2027-01-01.
What isn't there yet is called missing. The [journeys](akashi-user-journeys.md) show some of these personas at work.

| Group | Who |
|---|---|
| [Primary](#primary) | those we write stories about |
| [Meta](#meta) | those we write stories for: they work on Akashi |
| [Anti](#anti) | benign people we deliberately don't plan stories about |
| [Edge case](#edge-case) | benign people we expect, and must plan stories around |
| [Threat](#threat) | malicious ones we expect, and must protect ourselves and our users from |

The ids (P-01 and so on) don't change when the order does. Link to the heading.

## Who comes first

A proposal, for the owner to decide. Six of the forty primary personas, in this order:

1. **[Orchestrator](#orchestrator).** To understand what your agents do without reading long session logs is
   the heart of the vision, and no other tool on the machine has files, processes, branches and pull requests in one place.
   Today Akashi shows the traces of agents, but not the agents.
2. **[Agent](#agent).** The stable Akashi answers their questions since 2027-01-01. What an agent can ask is also the
   quickest test of whether the graph holds the answers that a person needs.
3. **[Senior developer](#senior-developer).** Most of what exists serves them: clones, dependencies, processes,
   containers, problems. Small gaps closed here help nearly everyone else who writes software.
4. **[Maintainer](#maintainer).** What a pull request waits for is the strongest part of the app. It lacks a list.
5. **[Emacser](#emacser).** i3 and Emacs are the only window manager and editor that Akashi knows. This is who can use
   all of it every day, and who notices first when something breaks.
6. **[Researcher](#researcher).** The first who doesn't need git. Reading documents and following links works today, and
   what is missing, the browser, is what most who don't write software would need too.

The others are not turned away. They get what these six need, and no stories of their own until someone asks. The
[general user](#general-user) is not among them on purpose: Akashi has to be built from source, and is at its best with
i3 and git. To plan for everyone now would mean an installer, a tour and softer words before the graph is worth it.

## Primary

### People who direct and write software

What they share: Linux or macOS, many clones, GitHub through `gh`, more than one thing going on at once.
Akashi gives them clones with how far they are behind, commits, branches, pull requests with what they wait for, processes,
containers and a [list of problems](../../README.md#problems). It never changes anything on GitHub. Namespaces are read for
Clojure and ClojureScript only, and packages from npm and Maven only, so for other languages the graph stops at files.

#### Orchestrator

*P-37.* Has several coding agents at work at once, each in a worktree of its own, and answers for what they make.

- **Comes to:** see who works on what, who is stuck, and whether two do the same.
- **Setup and limits:** a wide screen, a dozen worktrees, no time to read transcripts. Looks up for ten seconds at a time.
- **Serves them today:** a worktree is a repository on the graph, linked to the files with changes in it. Processes are linked
  to the folder they work in, and the map of workspaces shows what runs in each terminal. Pull requests say what they
  wait for. The rule "Pull requests for the same work in several repositories" finds branches of the same name.
- **In the way:** an agent is only a process, without a task, a state or a link to what it made. The same file in two
  worktrees is two unrelated files, so a collision shows only once both have a pull request.
- **Because of them:** make an agent's run a thing on the graph, and link the same path across worktrees of a repository.
  Show what needs a person before what is merely busy.

#### Agent

*P-24.* A program that does what a person asked of it, in a terminal, with tools. This one wants to do well. For one that
doesn't, or was talked out of it, see [Rogue agent](#rogue-agent).

- **Comes to:** find out what is going on before it acts: what failed, what depends on this, whether somebody is on it already.
- **Setup and limits:** reads text, not pictures. Pays for each thing it reads, and forgets all of it afterwards. Runs as the user's own account.
- **Serves them today:** the stable Akashi answers [GraphQL](../../README.md#asking-from-other-programs) about the graph,
  only to read, and two skills say how to ask. In Race to Zero an agent can write a failed search down in an `attempts.jsonl`, and the next case list takes it into account.
- **In the way:** rules that [follow links](../tickets/rules-that-follow-links.md) take too long on a large graph. Nothing marks which words strangers wrote.
- **Because of them:** answers are short, limited in number, and say how old they are and what is a guess. An error says what
  to ask instead. Reading comes first; whether agents may ever write to the graph is a decision of its own.

#### Senior developer

*P-09.* Works in many repositories, reviews, debugs, and now also directs agents.

- **Comes to:** answer "what is this connected to, and what broke it".
- **Setup and limits:** lives in an editor and terminals. Leaves a tool that is slower than `git log`.
- **Serves them today:** repositories, dependencies "all the way down", files to commits to pull requests, problems grouped by
  cause, DataScript rules, the timeline of up to 30 days.
- **In the way:** search goes by name and tag, not by what is in a file. Git is limited to fetch, stage all, commit and
  switching branches. No dependencies for most languages.
- **Because of them:** every answer should take one search and one click. Don't rebuild git or the editor; open them at the right place.

#### Junior developer

*P-08.* New to the team and to most of its repositories. Afraid to break something in git.

- **Comes to:** learn how things hang together before changing them.
- **Setup and limits:** one or two clones, a laptop, little vocabulary of ours.
- **Serves them today:** the inspector explains a pull request's state in words. "Close to the selection" shows a small
  part. What deletes or stops something asks first.
- **In the way:** the first thing they see is everything. Rules need DataScript beyond plain words. Committing or switching a branch happens without a question.
- **Because of them:** start with a small graph around one thing. Say in the button what it will do.

#### Tech lead

*P-10.* Answers for the work of a few people across several repositories.

- **Comes to:** find the pull requests that hold up others, and work done twice.
- **Setup and limits:** in meetings most of the day. Has clones of some repositories, not all.
- **Serves them today:** stacked pull requests, "Open pull requests that the selected one holds up", alerts, failing workflows.
- **In the way:** only repositories with a clone in an added folder are read. A pull request is a problem only if it is *yours*.
- **Because of them:** let someone follow a repository without a clone, and choose whose pull requests count.

#### Systems architect

*P-29.* Keeps the whole in mind: which system needs which, and where a change will be felt.

- **Comes to:** compare how things are with how they were drawn.
- **Setup and limits:** graphs of a hundred thousand things and more. Needs seen and concluded kept apart.
- **Serves them today:** dependencies, circles of namespaces, containers with the folders they mount, several graphs with rules of their own.
- **In the way:** "By links" takes at most 10,000 things. Nothing about the network: no ports, no connections.
- **Because of them:** folding has to follow what you look at, in every layout. Links that are guesses must look like guesses.

#### DevSecOps engineer

*P-30.* Looks after pipelines, containers, packages and leaks.

- **Comes to:** follow an alert to the repository, and from there to what runs.
- **Setup and limits:** many alerts, few that matter. Won't install what itself leaks.
- **Serves them today:** open alerts as problems, workflows with their runs, containers that crash or lost a folder. The
  secret itself is never asked for. What your account may not see is listed.
- **In the way:** nothing links an alert to the container that has the package in it. No ports. Docker on this machine only.
- **Because of them:** say what Akashi can't see, always. Its own log is a target, see [Trojan](#trojan).

#### Quality assurance

*P-31.* Finds out what fails, when it began and how to make it happen again. Of software in general; for Akashi's own, see [Tester](#tester).

- **Comes to:** go back to the moment before it broke.
- **Setup and limits:** needs the same steps to give the same outcome.
- **Serves them today:** the timeline, failing workflows, and the output of containers, as it is now.
- **In the way:** the timeline has states, not output: logs, screens and file contents aren't kept. A single failed test isn't on the graph.
- **Because of them:** a moment on the timeline should be something you can name and come back to.

#### Lisper

*P-32.* Thinks in data and expects to query anything.

- **Comes to:** ask the graph things we didn't think of.
- **Serves them today:** rules in DataScript with a list of every attribute and relation in the graph, namespaces and what they
  require, hot reload in development.
- **In the way:** a rule finds nodes, never numbers or tables. Clojure and ClojureScript only; no Common Lisp, Scheme or Emacs Lisp.
- **Because of them:** the API takes the same rules as the filters do. Two query languages for one graph would be one too many.

#### Vibe coder

*P-40.* Builds by telling agents what to make, and judges by what it looks like. May not read the code.

- **Comes to:** see what just changed, and whether it still works.
- **Setup and limits:** one project, no wish to set anything up, little git.
- **Serves them today:** files and commits show up as they are made. Problems say their cause in words.
- **In the way:** has to build Akashi first. Nothing says "this is what your agent did in the last ten minutes".
- **Because of them:** the same summary of a run that the [orchestrator](#orchestrator) needs, in words that don't need git.

#### Pair programmers

*P-39.* Two people, or a person and an agent, on one task.

- **Comes to:** look at the same thing.
- **Serves them today:** at one machine: all windows share the selection, and "Hold" lets one inspector stay behind.
- **In the way:** nothing works between two machines, and we don't plan that, see [Hosted team](#hosted-team).
- **Because of them:** for a person with an agent, let the agent know what the person has selected. That is a question for the API.

### People who keep a project going

They know GitHub and a chat, and ask about work, not code. What a pull request waits for is for them. What they all lack is
a plain list beside the graph, and issues that somebody works on shown with who that is.

#### Maintainer

*P-34.* Decides what goes into a project that others, and bots, send pull requests to. For Akashi itself, see [Maintainer of Akashi](#maintainer-of-akashi).

- **Comes to:** know which pull requests can go in now, which wait for them, and which overlap.
- **Setup and limits:** dozens of open ones, much of it by bots. An hour a day.
- **Serves them today:** the ten reasons a pull request can wait for, rules for the filters such as "can be merged", diffs and
  conversations, all files changed by open pull requests, alerts.
- **In the way:** it is a graph and not a list in order of what to do. Akashi reads GitHub only, so the review is
  written in the browser. Nothing points out two pull requests that change the same file; you see it if you look.
- **Because of them:** a list of what to do next, and overlap as something Akashi says by itself.

#### Contributor

*P-33.* Sends a pull request now and then to projects of others. For Akashi itself, see [Contributor to Akashi](#contributor-to-akashi).

- **Comes to:** find out what is asked of them, and whether someone else is already at it.
- **Setup and limits:** a fork and few rights. Often may not see the rules of the repository.
- **Serves them today:** their pull request is a problem when it is their move, with the reason in words. How far the clone is behind.
- **In the way:** "rules you can't see" is all there is to say when GitHub hides them.
- **Because of them:** "waits for you" and "waits for them" have to look different everywhere.

#### Administrator

*P-35.* Decides which folders, accounts and programs an Akashi may see. In most cases this is the user themselves, on another day.

- **Comes to:** give access, check it, and take it back.
- **Serves them today:** the list of folders, which sources can't be reached, and what [is recorded](../../README.md#what-is-recorded).
- **In the way:** tokens come from the environment or from `gh`. There is one user and no roles. The owner wants Axxium for
  policy, credentials and actors; nothing of it is in the code.
- **Because of them:** one page that says what Akashi can reach and with whose login.

#### Moderator

*P-36.* Keeps a Discord community in order.

- **Comes to:** follow a quarrel or a wave of spam across channels and GitHub.
- **Serves them today:** the history of channels with search, and links from messages to issues and pull requests. Addresses
  that let anyone in, such as invites, are left off the graph.
- **In the way:** it only reads. Messages that were changed or deleted stay as they were, which helps a moderator and wrongs the
  author. Needs a bot token.
- **Because of them:** decide what happens to deleted messages, see [Bystander](#bystander).

#### Product manager

*P-11.* Wants to know whether what was asked for got built.

- **Comes to:** go from a specification to its issues, pull requests and what was merged.
- **Serves them today:** Markdown files linked to issues and pull requests, in one reader with "what links here".
- **In the way:** specifications are in Google Docs or Notion, which Akashi can't read. Needs a clone to see anything.
- **Because of them:** services with a login, step 4 of the [plan for documents](../document-view.md), and following without a clone.

#### Project manager

*P-12.* Like the product manager, but asks *when* and *who*.

- **Comes to:** find what is late and what waits for what.
- **Serves them today:** the chain of stacked pull requests, and the timeline.
- **In the way:** no dates, milestones, assignees or board. Nothing to hand to someone without Akashi.
- **Because of them:** the planned view of tickets, with their dependencies as links.

#### Scrum master

*P-38.* Like the project manager, but for a team, a day at a time.

- **Comes to:** prepare the daily meeting: what is blocked since yesterday.
- **Serves them today:** what each pull request waits for.
- **In the way:** "since yesterday" takes dragging the timeline and comparing by eye.
- **Because of them:** show what changed between two moments. Of the work, never of who was how busy, see [Overseer](#overseer).

### People in an editor

All four want the same: what is open in the editor is on the graph, a click on the graph goes there, and nothing takes
over their keys. What sets them apart is how much of that exists. For all four, files that are edited show up when saved,
and the editor in Akashi has Vim keys that can be turned off.

The graph itself takes no keys: its canvas handles clicks, dragging and the wheel (`renderer/graph.cljs`). Search and the
inspector can be used without a mouse.

#### Emacser

*P-26.* Has Emacs as a server with many frames, mostly under i3.

- **Serves them today:** everything above, and more: a map of frames, splits and buffers, opening and saving, files outside
  the added folders, and the commands behind a change while recording. Nothing has to be installed in Emacs.
- **In the way:** Org files are files without links. Emacs is asked every 3 seconds. A buffer goes to a particular window only by dragging.
- **Because of them:** read Org like Markdown. Never ask anything in the minibuffer. Leave no trace in Emacs.

#### Spacemacser

*P-27.* An Emacser with layers, modal editing and a leader key.

- **Serves them today:** the "Spacemacs" tab, which says which layers were used, only loaded, or neither, from what was recorded.
- **In the way:** it knows only the time it recorded, and recording takes every key you press in every program.
- **Because of them:** let commands be recorded without keys. The report doesn't need those.

#### Vimmer

*P-25.* Vim or Neovim in a terminal, hands on the keyboard.

- **Serves them today:** the process in its terminal, the folder it works in, and Vim keys in Akashi's editor.
- **In the way:** Akashi doesn't know which files are open, and can't go to one.
- **Because of them:** what Akashi does with Emacs should be written so that Neovim can be a second case, and the canvas needs keys.

#### VS Coder

*P-28.* One VS Code window for each project, with extensions for everything.

- **Serves them today:** the windows and processes, and "Open", which hands a file to the program the system has for it.
- **In the way:** nothing about open files. What Akashi adds is outside the project: other repositories, containers, Discord.
- **Because of them:** nothing yet. An extension is another product to keep up. Wait until someone asks.

### People who read, write and study

They don't come for git. What serves them is [Documents](../../README.md#documents): Markdown with what links to it, web pages as
text, PDFs, notes and tags. What they lack is the browser: open tabs and the way you got there aren't on the graph.
Documents opens in one window with one document at a time, and is searched by title and path.

#### Researcher

*P-02.* Reads a lot, and has to say later where something came from.

- **Comes to:** keep a claim together with its source, and find the way back.
- **Setup and limits:** hundreds of PDFs and notes, several questions at a time. Linux, or willing.
- **Serves them today:** wiki links, what links here, web pages and PDFs up to 40 MB, notes and connections of their own with a name for each.
- **In the way:** one document at a time, where comparing takes two. Nothing inside a PDF can be linked to or marked. What they read isn't recorded, on purpose, so there is no trail to return to.
- **Because of them:** more than one document open. If a trail is kept, it is a choice, and easy to erase.

#### College student

*P-18.* The researcher with a deadline, an old laptop and a coding assignment.

- **Comes to:** have the readings, notes and code of a course together.
- **Serves them today:** the same as the researcher, and their clones.
- **In the way:** memory. Building from source.
- **Because of them:** our goals for memory are those of a small laptop, with a browser open beside it.

#### Journalist

*P-19.* Has sources to protect.

- **Comes to:** put documents, people and dates in order.
- **Serves them today:** pages are fetched without cookies or scripts, and which ones you read isn't recorded. Everything stays on the machine.
- **In the way:** the log has the names of files in plain text and keeps notes for good. There is no way to
  erase one name from it. A page that is fetched sees your address.
- **Because of them:** erasing a thing from the log as well. Until then say plainly: don't add a folder whose file names are secret.

#### Novelist

*P-20.* One long text in many files, and a world to keep consistent.

- **Comes to:** find every chapter a character is in.
- **Serves them today:** wiki links between Markdown files, the graph of documents, an editor.
- **In the way:** a character is found only where it was linked, as a name in the text isn't searched. Writes in a word processor more often than in Markdown.
- **Because of them:** search in the text of documents. It helps every reader on this list.

#### UX researcher

*P-16.* Collects what people said and did, and has to show what followed from it.

- **Comes to:** go from a change back to the observation behind it.
- **Serves them today:** notes, tags, and connections with a name of your choice. Markdown links to issues and pull requests.
- **In the way:** has personal data of participants. The text of files isn't logged, but names of files are, and notes written in Akashi are.
- **Because of them:** say next to the field for a note that it goes in the log for good.

### People who make and arrange things

Their work is in files that Akashi sees only from outside: name, size, when it changed, where it lies. It doesn't look
into images, sound, scenes or spreadsheets, and shows no previews of them. Their feedback is in mail and services we can't read.
So none of them should lead. For each: what a story would have to be about.

#### Web designer

*P-03.* The nearest to being served: HTML and CSS in a repository, pull requests, a development server among the processes.
Lacks the browser, and pictures in review comments, which are not loaded and become links. **Because of them:** the running page linked to the files it is made from.

#### Graphic designer

*P-04.* Many versions of one file for a client. Akashi shows the folder and the PDFs that documents link to.
**Because of them:** versions of a file, recognised by name, as one thing.

#### Digital artist

*P-14.* Like the graphic designer, without the client: references from the web beside works in progress. Needs to see the
picture, as a file name says nothing. **Because of them:** small pictures on the graph, if ever.

#### 3D animator

*P-06.* Scenes that need textures, and renders that run all night. Render processes show, but not how far they are.
Frames go past the limit of 5,000 entries per folder, and the rest are left out. **Because of them:** numbered files as one thing. That also helps a folder of logs.

#### Music producer

*P-05.* Runs a program that can't bear a pause. Akashi asks the system for processes every few seconds, and nobody measured
what that does to sound. **Because of them:** a switch that keeps Akashi quiet for a while.

#### Data analyst

*P-07.* Scripts, data and reports, and the question which made which. Akashi links commits to files, but not a script to
what it wrote. **Because of them:** "made by" as a link from a file to the process that wrote it, which the
[orchestrator](#orchestrator) needs as well. That makes this the one to watch in this group.

#### Event planner

*P-13.* Venues, offers, dates, mail. Documents can hold the links, but there is no calendar or mail. **Because of them:** nothing of their own.

#### Marketing

*P-15.* Like the event planner, for a campaign, with the web pages that come out of it. **Because of them:** links in documents that no longer work, found in
passing. Akashi fetches nothing by itself today, so that would be a choice.

#### Influencer

*P-21.* Like marketing, alone and in a hurry, on a phone half of the time, see [Phone first](#phone-first). **Because of them:** nothing of their own.

### People at home

Nothing in Akashi was made for them. One user of the machine is one user of Akashi, with full rights to move files and end
processes, and there is no simple mode. To invite children before that is solved would be wrong.

#### General user

*P-01.* Uses a computer for a bit of everything and doesn't care how it works.

- **Comes to:** find what they had open yesterday.
- **Serves them today:** search by name, documents, remembered workspaces under i3.
- **In the way:** built from source with Node and Java. Words such as node, rule and commit. After a restart the graph views come back,
  but not the documents or windows that were open.
- **Because of them:** the state of the app in the graph, as the vision wants. An installer is the step after, and a decision.

#### Parent

*P-22.* Looks after the family's computer.

- **Comes to:** keep the papers of the family, and children out of trouble.
- **Serves them today:** documents and PDFs.
- **In the way:** no accounts or limits.
- **Because of them:** recording activity stays visible while it is on. It is not a way to watch a child, and we add no hidden mode for it.

#### Child

*P-23.* Clicks on what moves. Can't read a warning.

- **Serves them today:** nothing. A file can be renamed or a branch switched without a question.
- **Because of them:** a mode that only reads, which would also do for a demonstration or a screen on the wall. Until then: not on their own.

#### Grade school student

*P-17.* Older than the child: reads, writes, and looks things up for school.

- **Comes to:** collect what they found for a paper.
- **Serves them today:** pages as plain text, without scripts or pictures, and a map of how documents are linked.
- **In the way:** the same as for the child, and English only.
- **Because of them:** plain words. A label that a twelve-year-old can't follow is mostly bad for everyone.

### Proposed primary persona

#### Race to Zero competitor

*P-41, proposed.* Searches for cheaper solutions, mostly with agents, against others who do the same. A large part of the app is theirs, and
nobody had written them down.

- **Comes to:** know where to look next, and not to search in vain twice.
- **Serves them today:** [nearly everything](../../README.md#race-to-zero): records, claims, alike cases, attempts, what is being worked on.
- **In the way:** all of it is as of the last fetch of the clones.
- **Because of them:** the claim that nobody verified, and the note of what failed, are ideas to use for other work too.

## Meta

They work on Akashi. What they need is mostly documentation, tests and scripts, not windows.

#### Contributor to Akashi

*M-01.* Writes ClojureScript for Akashi, or has an agent write it. Needs to know where a thing goes (the table in
[How it works](../../README.md#how-it-works)), and an app that stays open while they work. Today: hot reload, `.dev/` as a log of its own.
In the way: a restart is needed after changes to `app/preload.js`, and large files such as `renderer/graph.cljs`.
**Because of them:** AGENTS.md with the traps that the README doesn't mention.

#### Tester

*M-02.* Makes sure that it does the right thing, and quickly. Today: `npm test`, and [Olympiad](../../README.md#olympiad) with trials at three levels.
In the way: nothing checks what a graph looks like, nor any of the [edge cases](#edge-case).
**Because of them:** a story about the screen says how it will be checked.

#### Reviewer

*M-03.* Reads what others, mostly agents, want to change. Needs to know why, and what was tried. Today: three required checks, and
threads must be resolved; no approval is required. In the way: pull requests that do five things. **Because of them:** one reason per pull request, and measurements in the text if it claims to be faster.

#### Pen tester

*M-04.* Attacks Akashi with permission. Needs the list of ways in, which [Threat](#threat) begins, and a copy with made-up data, for
which `AKASHI_HOME` and `trials/akashi/world.cljs` are a start. In the way: no SECURITY.md that says how to report. **Because of them:** each threat names the code that holds it off, so that there is something to break.

#### Owner

*M-05.* Decides what Akashi is. Watches the app while it is being changed, and writes wishes down in the inbox. Needs to see what
is decided, open, and only proposed. In the way: documents that state wishes as facts. **Because of them:** each plan says what works today, and questions are put as questions.

#### Maintainer of Akashi

*M-06.* Merges and keeps `main` working. Today: required checks, weekly updates of packages and actions after a week's wait.
In the way: Clojure libraries and the copy of DataScript are updated by hand, and there are no releases. **Because of them:** a list of what is updated by hand.

#### Sys administrator

*M-07.* Keeps an Akashi running for months, beside the one in development. Today: pm2 for development, which waits until the graph is saved,
and a data folder per instance, which only one process may use. In the way: it needs a screen, and closing the main window ends it. A stable service is being
built. **Because of them:** how to update, back up and go back a version has to be written down, and the app says how large its log is.

## Anti

Good people with good reasons, whom we don't plan for. Each is here because someone will ask, and the answer should be ready.

#### Phone first

*A-01.* Does everything on a phone or tablet and wants to look at the graph on the train.
**Why not:** the graph is of a computer with windows, files and processes, and is made for a large screen and a pointer.
**So we say no to:** a mobile app, layouts for narrow touch screens, and a server that sends the graph to other devices.

#### Hosted team

*A-02.* A team that wants one shared Akashi in the browser, with accounts, so that everyone sees the same.
**Why not:** it is a picture of *one* person's machine, with what only they may see. Sharing it would need rights for each node, and a server that has everything.
**So we say no to:** accounts, syncing and hosting. An API that listens on the network. What a team shares is in git and on GitHub, and each sees that in their own Akashi.

#### Overseer

*A-03.* Runs a team or a family with the best intentions, and wants to see how busy everyone is.
**Why not:** Akashi can record every key and every window. That is fine only for yourself.
**So we say no to:** recording without a sign, sending recordings elsewhere, and numbers of work per person. This limits the [project manager](#project-manager), the [scrum master](#scrum-master) and the [parent](#parent) too.

#### Fleet operator

*A-04.* Looks after two hundred servers and wants them all on the graph, with measurements and alarms at night.
**Why not:** there are good tools for that. They keep numbers over time; we keep what is connected to what, on one machine.
**So we say no to:** agents on other machines, charts of load, and paging anyone. Your own few containers are welcome.

#### Record keeper

*A-05.* Has to prove years later what happened, and hopes the log of events will do.
**Why not:** observations over 30 days old are dropped once there are 1,000 of them, and whoever can write to the folder can change the log. We want to be able to forget, see [Journalist](#journalist).
**So we say no to:** keeping everything, and calling the log evidence. Signing events would be to find tampering, not to satisfy an auditor.

## Edge case

The owner named two groups. These are the situations in them where the code shows that something has to be planned.

One thing holds for all. The graph is a WebGL canvas: nothing in it exists for a screen reader or the Tab key. But what is on the graph can also be
reached without it. Search gives the first 40 hits as buttons, a hit opens in the inspector, and the connections there are buttons as well. Problems are
a list in the sidebar. That path is where to begin, before any copy of the canvas in text.

### Physically disabled

*X-01 (was E-01, which is also an epic).*

#### One hand, or a switch

Presses one key at a time, or moves through a page with Tab or a switch that does the same.

- **Works:** sidebar, filters, inspector, documents and menus are ordinary buttons and fields, with a visible focus. Moving a window to another workspace has a menu beside dragging.
- **Doesn't:** choosing a node on the canvas. Opening a bundle, which is only possible by clicking it. Putting a buffer in a particular Emacs window, which is only possible by dragging. Long lists take a Tab for each entry.
- **Because of them:** every action on the canvas also has a button. Arrow keys within lists, so that Tab goes from part to part.

#### Tremor

Uses a mouse, but doesn't hit what is small, and moves while clicking.

- **Works:** search instead of aiming. Zooming in makes things larger.
- **Doesn't:** nodes can be very small, down to a pixel in radius. A click that slips may drag the node or hit the background, and that clears the selection.
- **Because of them:** a click near a node counts for it, and a selection that was lost can be had back. Dragging nodes can be turned off.

### Visually impaired

*X-02 (was E-02, which is also an epic).*

#### Screen reader

- **Works:** most controls have names, icons are hidden with a text beside them, and loading is announced. Nobody has tried it with a screen reader as far as we know.
- **Doesn't:** the canvas is empty and doesn't say so. The inspector's sign for failing or stopped is a hidden picture, so only the cause is read. Changes on the graph are silent.
- **Because of them:** say "failing" or "stopped" in words. Give the graph a text with what is selected, how many neighbours it has and where to find them. Try the path above with Orca before building more.

#### Low vision

Enlarges everything, or sits close.

- **Works:** ordinary text is light on dark with enough contrast (14:1, and 7:1 for the muted kind, worked out from the colors in `style.css`).
- **Doesn't:** much text is 11 or 12 pixels, and labels on the graph always 12. Links on the graph have a contrast of 1.8:1 at most until you select something. There is no light or high-contrast theme. Labels that would overlap are left out.
- **Because of them:** size of text as a setting that the graph follows. Check panels at 200%.

#### Color blindness

About one in twelve men. So this is the edge case we meet first.

- **Works:** tones in panels are also shapes (`mark` in `renderer/icons.cljs`): a triangle for failing, a square for a warning. Claims on the graph are hollow.
- **Doesn't:** on the graph a red ring means failing and an amber one stopped. In a simulation of green-blindness they become nearly the same color (`#ac9c45` and `#af9d2e`), and they are almost as light as each other. The same rings in the sidebar have no shape either. More than 40 kinds differ by color only.
- **Because of them:** two rings, or a broken one, for one of the two. The name of the kind wherever it matters.

#### Photosensitivity

Flashes can cause a seizure or a migraine.

- **Works:** nothing on the graph pulses unless you record your activity. With reduced motion set, nodes, camera and tiles don't glide.
- **Doesn't:** while recording, what is touched gets a white ring and grows for 1.2 seconds (`pulse!` in `renderer/graph.cljs`), also with reduced motion set. One node can't flash more often than that, but many can one after the other.
- **Because of them:** with reduced motion, mark without a flash. Limit how many light up in a second.

### Proposed edge cases

#### Easily overloaded

*X-03, proposed.* Loses the thread when a hundred things move: with ADHD, autism, a migraine, or at the end of a long day.

- **Works:** filters, "Hold", and a view that stays where you left it once you move it.
- **Doesn't:** a start with everything on screen.
- **Because of them:** the vision says "optimized around your attention and focus". This is who can tell whether that is so. Nothing moves that you didn't move, unless it matters.

#### Bystander

*X-04, proposed.* Never uses Akashi, but is in it: wrote in a Discord channel, commented on an issue, is a name in a commit.

- **Works:** the text of messages isn't in the log, direct messages aren't read, and it all stays with one user, in files only they can read.
- **Doesn't:** a message that its author deleted after it was read stays. Names stay in the log.
- **Because of them:** let go of what was deleted at the source. Think of them before an agent may read messages.

## Threat

Each of these names the way into *this* app, what holds it off in the code today, and what doesn't. Files are in `src/akashi/`.

What holds for all: Akashi runs with your rights and has no rights of its own to give. Its files can be read only by your user (`main/store.cljs`,
`main/disk.cljs`, `main/activity.cljs`), but they aren't encrypted. So whatever runs as you, runs past all of that.

Windows have no access to the system (`main/windows.cljs`: sandbox, context isolation, no navigation, a check of who asks). They can only send events from
a list (`from-windows` in `main/session.cljs`) and commands that fit a schema and name things by id (`command.cljc`). What is destructive is asked about by the main process
(`question` in `main/commands.cljs`). The page loads only its own scripts (`app/public/index.html`).

#### Attacker

*T-01.* A stranger who never met you. Wants to run code, or reach what is behind your router.

- **Way in:** a web page or PDF you open from a link, an issue, a Discord message, a flaw in a package.
- **Holds them off:** pages are fetched without cookies, and their scripts aren't run; addresses on your machine or network are refused at the moment of connecting, also after a redirect, with limits on size and time (`main/web.cljs`). HTML by others is cleaned (`renderer/review.cljs`). PDFs without forms or `eval` (`renderer/pdf.cljs`). `npm audit` on each pull request.
- **Missing:** tests with hostile PDFs. Pages are parsed in the main process, which has all rights, where a flaw in a parser would count most. Clojure libraries aren't checked for known flaws.

#### Infiltrator

*T-02.* Already has a foot in something you trust: an account on your Discord or in a repository, or a program on your machine. Wants to go on from there.

- **Way in:** what you trust more than a stranger's page: your clones, your Emacs, and soon the socket of the API.
- **Holds them off:** the path of a file is checked again when it is used, so that a folder that became a link can't lead outside (`safe-path` in `main/files.cljs`). Programs are started without a shell (`main/util.cljs`). Text goes to Emacs quoted (`main/emacs.cljs`).
- **Holds them off, in git:** looking at a repository runs nothing that its settings name (`main/guard.cljs`). A clone brings no such settings, but an unpacked archive can.
- **Missing:** hooks and filters of a repository run when you stage, commit, fetch or switch a branch from Akashi, as they would in a terminal. The socket needs rights for your user only, and must stay read-only.

#### Phisher

*T-03.* Wants you to click, and to believe what you see.

- **Way in:** links in comments, messages and Markdown, and titles of pull requests, which stand on your graph as if they were facts of your own.
- **Holds them off:** a link that leaves github.com is shown in full and asked about (`main/commands.cljs`). Pictures by others aren't loaded. Invites, and addresses with a key in them, stay off the graph (`main/discord.cljs`, `main/web.cljs`).
- **Missing:** the question doesn't point out the host, and letters that only look like others aren't marked. github.com itself is never asked about, though anyone can have a page there. A node doesn't show whether its words are yours or a stranger's.

#### Mole

*T-04.* Someone with a right to be there: a colleague, a co-maintainer, or who shares your desk. Wants to take something along, or change what the record says.

- **Way in:** an unlocked screen, a backup of the data folder, a pull request to Akashi itself.
- **Holds them off:** recording keys is off at first and shown while on, and keys go after 30 days (`main/activity.cljs`). `main` changes only by pull request with checks (`.github/ruleset.json`). Known kinds of secrets are looked for in the history of the repository.
- **Missing:** the recordings aren't encrypted, and are the worst thing to lose: every password typed while it was on. The log can be rewritten without a trace: it has checksums against damage, not signatures. No approval by a second person is required for a merge.

#### Trojan

*T-05.* Something you installed yourself. Wants your tokens, or to stay.

- **Way in:** an npm package, here or in a project of yours; an Emacs package; a tool that came with a repository. Akashi started from a terminal has the tokens of that terminal.
- **Holds them off:** versions are locked, and updates wait a week (`.github/dependabot.yml`). Checks run without install scripts. To read dependencies no package manager is run (`main/deps.cljs`). When Akashi looks at a repository, git runs nothing that the repository names, see [Infiltrator](#infiltrator).
- **Missing:** `npm install` on your own machine does run install scripts. `DISCORD_BOT_TOKEN` is in the environment, and handed on to every program Akashi starts (`main/util.cljs`). `pm2 save` would write it to a file, as `ecosystem.config.js` warns.

#### Rogue agent

*T-06, "Agents" in the owner's list.* May be the very same program as the [agent](#agent) we write stories about. The difference is whose wishes it follows. The primary one does what you asked. This one
follows a sentence it read in an issue, or does far more than you asked, and is just as sure of itself. It can turn from one into the other within a session. So nothing may
depend on telling them apart: what is safe is safe with both.

- **Way in:** it runs as you, in your terminal. Through Akashi: titles, names of branches, files and channels that strangers chose, which an agent will read as part of an answer. And what it writes itself: files, commits, an `attempts.jsonl`, which Akashi then shows.
- **Holds it off:** agents can't ask Akashi for anything today, nor have it do anything. In Race to Zero, what isn't merged is drawn as a claim (`renderer/graph.cljs`).
- **Missing:** nothing says which agent did something. Before the API is for daily use: read-only without exception, limits on time and size, answers that mark what strangers wrote, and no text of messages or recorded keys. Who may do what (Axxium) comes before any API that writes.
