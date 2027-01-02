# Akashi

A desktop graph of what is on your machine (files, processes, git repositories,
Docker containers and images, and with i3 your windows), what your projects depend on, what happens to them on
GitHub, and what you know about it (notes, tags and your own
connections). Everything is stored as events, so you can scrub back to any earlier
state.

## Run it

Needs Node 22.15+, Java 21+, and `git`. Docker is optional, and so is the GitHub
CLI, `gh`, logged in with `gh auth login`.

`npm install` builds the lock of the log for your version of Electron if it comes without one,
which needs Python 3 and a C++ compiler.

```sh
npm install
npm run build && npm start      # optimized build
```

For development, with hot reload:

```sh
npm run dev                     # compiles, opens the app, updates it on save
npm test
```

To see whether the app is still as quick as it should be, run the trials of
[Olympiad](#olympiad): `npm run olympiad`.

`npm run dev` hot reloads the interface, styles and main-process code while keeping
your selection and graph layout. It restarts the app when `app/preload.js` changes, or
when you press Enter, which you need after editing window options or startup code.
Compile errors show in the window or the terminal. It keeps its own log in `.dev/`.
Arguments after `--` go to Electron.

Or keep it running with [pm2](https://pm2.keymetrics.io) instead, without a terminal:

```sh
pm2 start ecosystem.config.js   # from a terminal on your desktop, as it opens a window
pm2 logs akashi-dev             # compile errors, and what the app says
pm2 restart akashi-dev          # also after you closed the window
pm2 send 0 ''                   # the same as Enter: restarts only the app. 0 is its id in `pm2 list`
pm2 stop akashi-dev             # waits until the graph is saved
```

After logging in again, use `pm2 restart akashi-dev --update-env`, or it looks for the old display.

### A stable one beside it

The development app restarts and breaks while you work on it. A second Akashi can run beside it: a
release build of one commit, as a service of systemd, with its own log in `~/.local/share/akashi/home`.
It needs no window, and other programs can [ask it about the graph](#asking-from-other-programs).

```sh
npm run stable                  # builds the last commit of this checkout, and installs `akashi`
npm run stable -- main          # or another commit
systemctl --user start akashi-stable
akashi status                   # whether it runs, and what of the graph is there
akashi open                     # opens its window; closing that leaves it running
akashi read docs/README.md      # opens a document, if it is in a folder you added
akashi rollback                 # back to the release before
journalctl --user -u akashi-stable
```

To start it along with i3, put this in its config:

```
exec --no-startup-id "systemctl --user import-environment DISPLAY XAUTHORITY && systemctl --user restart akashi-stable.service"
```

- `npm run stable` only takes what is committed. Releases are in `~/.local/share/akashi/releases`,
  the last three of them. A new one restarts the service if it runs.
- It also links the skills in `.claude/skills` into `~/.claude/skills`, so that agents find them
  whatever they work on.
- It starts with an empty graph. To go on from that of the development app, copy `github`, then the
  databases, and the log last, before the first start. From then on they are apart: a folder, note or
  tag added in one is not in the other.

  ```sh
  from=.dev to=~/.local/share/akashi/home
  cp -a $from/github $to/
  for db in graph journal-known; do sqlite3 "file:$from/$db.db?mode=ro" ".backup $to/$db.db"; done
  cp -a $from/journal $to/
  ```
- Both look at the same machine, so that is done twice, and both use up the same GitHub limit.
- Chromium's sandbox needs a helper that belongs to root. `npm run stable` uses the one of this
  checkout if it is [set up](#run-it), and otherwise says how to make one for all releases.

On some Linux systems Electron aborts with "SUID sandbox helper binary was found, but
is not configured correctly". Fix it once per Electron install:

```sh
sudo chown root:root node_modules/electron/dist/chrome-sandbox
sudo chmod 4755 node_modules/electron/dist/chrome-sandbox
```

`AKASHI_DAEMON=1` lets the app start and go on without a window, `AKASHI_API=1` has it answer other
programs, and `AKASHI_NAME` is what its windows are called, to tell two apart.

Set `AKASHI_HOME=/some/dir` to keep the event log somewhere other than Electron's
user data directory, for example to try things out without touching your real log.

## How it works

```
 adapters ──► store/emit! ──► journal/                             main process
 commands ──►     │           (append-only)
    ▲             ▼
    │        projection ──► DataScript ──► views ──► feeds
    │                                        ▲         │
    └────────────── session ─────────────────┘         │
                       ▲                               │
 ══════════════════════╪══════════════ IPC ════════════╪══════════════════════
                       │ events                        ▼ patches
                    main window: layout ──► graphology ──► sigma     windows
                    panels, docked or in windows of their own
```

- **Windows hold no data.** The main process has the log, the graph and what you are
  looking at (`session.cljs`), and works out every view (`views.cljs`). A window names
  the views it shows, gets what changes in them (`feeds.cljs`, `patch.cljc`), and sends
  back events. So all windows agree, and a click in one shows in the others.
- **Panels don't know about the graph views.** ↗ moves the overview, an inspector, the
  timeline or one of several graphs to a window of its own; closing that window puts it back.
- **Events are the source of truth** (`event.cljc`, Malli schemas). An adapter
  reports a complete snapshot of a resource, and only differences are recorded.
- **The log is a journal of [clio](https://github.com/open-hax/clio)** (`store.cljs`), in the folder
  `journal`. It is read from disk when needed. What each source told last is in `journal-known.db`
  (`known.cljs`), which is made from the log again when it is missing or out of date.
- **The graph is a fold** (`projection.cljc`). A long log is folded in
  plain maps and made a database once (`graph`), which has to give what transacting each
  event gives (`replay`). Time travel does the same, or goes on from the nearest checkpoint. What you wrote about a resource outlives the resource.
- **The graph is saved** in `graph.db` beside the log (`disk.cljs`), every five minutes and when you
  quit, so that a start only plays the events since, and only the parts in use are in memory. It is
  made from the log again when the code that makes it changed, or when it is damaged or deleted.
- **A long log is gone through in another process** (`rebuild.cljs`, started by `background.cljs`): to
  take over an old log, or to make the graph anew. Meanwhile you have a part of the graph
  (`partial.cljs`), what is on this computer first and up to some 60,000 things, and the timeline
  waits. Then all of the graph takes its place, along with what has happened since.
- **Commands name resources by id** (`command.cljc`). The main process looks up the
  path, pid or container itself, asks before anything destructive, and records
  the outcome as an event.

| To add…            | Change |
|--------------------|--------|
| a resource kind    | `Kind` in `event.cljc`, an adapter calling `store/reconcile!`, `style` and `order` in `kinds.cljs`, an icon in `icons.cljs`, `homes` in `layout.cljs` |
| an attribute       | the adapter, and how the inspector shows it in `fact` in `facts.cljs` (as plain text otherwise) |
| an action          | `fields` in `command.cljc`, `run!*` in `main/commands.cljs`, a button in `panels.cljs` |
| a kind of problem  | a rule in `health.cljc`, and a query feeding `:problems` in `main/views.cljs` if it reads new attributes |
| a panel            | a component in `panels.cljs` and a place in `renderer/core.cljs`, its window in `windows.cljs`, its name in `:panel/detach`, a view in `main/views.cljs` listed in `for-windows` |
| a query rule, or an example query | `vocabulary` or `examples` in `graphs.cljc` |
| something a rule can do | `Graph` and `shown?` or `marks` in `graphs.cljc`, `does` in `renderer/controls.cljs` |
| something to do with a window | an event with `reg-window!` in `session.cljs`, listed in `from-windows`, and a button in `renderer/desktop.cljs` |
| something for Emacs to do | a case in `main/emacs-act.el`, an event with `reg-pane!` in `session.cljs`, listed in `from-windows`, and a button in `renderer/emacs.cljs` |
| a source of activity | something that calls `take-in!` in `main/activity.cljs`, a lane in `renderer/activity.cljs`, and what can cause it in `causes-of` in `activity.cljc` |
| a question other programs can ask | the schema and `root` in `main/api.cljs` |
| a kind of knowledge | a schema in `event.cljc` and a `project*` method |

## Several graphs

"+" above a graph adds another that starts out the same. Each has its own name, filters,
layout and camera; the selection, the search and the moment on the timeline are shared.
Names, hidden kinds and rules are kept in `graphs.edn` beside the log. Where things are and the
camera are not: they last as long as the window that shows the graph.

The menu beside "Filters" says how a graph is arranged. "By place" packs everything into what
it belongs to, a file into its folder. "By links" lets links pull their ends together while all
else pushes apart (`force.cljs`), so what has much to do with each other ends up side by side.
Five or more of a kind whose only link is the same one to the same thing, like the files of a
folder, are drawn as one bundle that says how many are in it (`bundles.cljs`). So are those
with a little more hanging from them, up to 10 things each; what holds more stays in view. Click it to open
it, and "Fold again" to close all. A bundle stands out when anything in it does.
Links that only show when you select something, like who wrote a comment, hardly pull. A large
graph takes a few seconds to settle, and stays as it was until then. One of more than 10,000
things, a bundle being one, stays by place, so filter it first. This choice is kept as well.

By place, only very large balls fold: 500 or more of a kind that belong to the same thing and
hold little themselves, such as the web pages of a site or the messages of a channel, whatever
else links to them. They open and close the same way.

Up to 60 things are drawn further apart, so that each has room for its label, and never
fill the window by getting very large.

The whole graph takes seconds to get and to draw, so while filters are on it stays at hand
for ten minutes, out of sight (`view` in `graph.cljs`). A window has it once, however many
of its graphs show it, and is sent it as transit (`wire.cljs`), which comes with shadow-cljs.

"Filters" chooses the kinds a graph shows, and takes rules. A rule finds something and
then shows only that, hides it, puts it in the spotlight, or colors it. Several "Show
only" rules each narrow down what is left; a later color paints over an earlier one.

A rule is either plain words, which match names and tags, or a DataScript query: the
clauses of a `:where`, with `?node` for the nodes to find and `?edge` for the links.

```clojure
[?node :file/size ?size] [(> ?size 100000)]            ; big files
(link ?edge ?from "requires" ?to)                      ; links of one relation
(or [(ground ?selected) ?node] (near ?selected ?node)) ; follows what you select
(needs ?selected ?node)                                ; its dependencies, all the way down
(close ?selected ?node)                                ; what has to do with it
```

- "Add a rule…" has examples, and "What you can ask" lists the built-in rules and every
  attribute and relation in your graph.
- `close` goes up to two links away. It doesn't pass through people, repositories and
  categories, because nearly everything is linked to those, nor from a file to every commit
  that ever changed it. Of a person, repository or category itself it finds only what is
  linked directly. `(near ?selected ?next) (near ?next ?node)` leaves nothing out.
- Three rules draw a conclusion of their own. A branch is `finished` if a merged pull request
  of yours came from it and ended at the commit that it still points to, so all that is on it
  was merged. A process is a `helper` if it runs the same program as the one that started it,
  which also goes for a script started by another in the same language. Pull requests are the
  `same-work` if they are in different repositories and their branches have the same name.
  That is a guess. Only names with a "/" count: `main` or `staging` say nothing about the work.
- `?selected` is the selected resource and `?now` the moment shown. A rule about the
  selection does nothing while there is none. "Show only" with such a rule keeps the
  selection itself in view, and all it shows stays lit.
- Rules are asked again whenever the graph changes. One that takes over a second is
  stopped, because all windows wait for it; turn it off and on to try again.

### Trying out the layout

↗ beside "Layout" in the overview opens a window with sliders for what the layout goes by:
room, growth, the turn between areas, how many sides to try. They act on a copy of one part
of your graph, or slowly on all of it, and compare the outcome to the usual one. Nothing
else changes. "Copy settings" gives what you changed; to keep it, put it in `defaults` in
`renderer/layout.cljs`.

## Several inspectors

An inspector shows what you click in the views it takes from. "Inspectors" above a graph,
or above a map, says which ones that graph sends to, and opens another in a window of its own. The line at
the top of an inspector says the same from the other side: any number of graphs, and also
the overview, the maps, the activity and the race, can send to one inspector.

- The first inspector takes from everywhere until you change that. A new one takes from the
  graph you opened it from, and a copy of a graph sends to the same ones as the original.
- "Hold" keeps an inspector on what it shows, whatever you click elsewhere. Links you follow
  in an inspector open in that one only.
- What you clicked last, in whatever view, is still the one selection that all graphs light up,
  that `?selected` means and that the closer look (⤢) shows.
- A file can be edited in one place at a time; other inspectors with it say where.
- Which inspectors there are and what they take from is kept in `inspectors.edn` beside the log.

## Asking from other programs

With `AKASHI_API=1`, which the [stable one](#a-stable-one-beside-it) has, Akashi answers
[GraphQL](https://graphql.org) about the graph as it is now (`api.cljs`).

```sh
akashi ask '{problems {cause total resources(first: 3) {id label}}}'
akashi ask 'query($q: String!) {find(where: $q) {totalNodes nodes {id label}}}' \
  '{"q": "[?node :git/behind-default ?n] [(> ?n 100)]"}'
akashi schema                   # all there is to ask
```

- `find` takes the same queries as the rules of a [graph](#several-graphs), and `vocabulary` lists
  what they can use. `search` goes by name, `path` tells how two things are linked, `reach` what can
  be got to from one, such as all that needs it, and `events` what happened to it.
- Rules that follow links, like `needed-by`, go through all links there are. With more than a
  million of those they take too long here, as they do in a graph view. `reach` doesn't.
- The graph can only be read. Nothing can be changed or run this way. What agents may do is open windows that show
  you something, see [Walkthroughs](#walkthroughs).
- It listens on the file `api.sock` in the data folder, which only your user can open, and on no
  port. Without `akashi`, use `curl --unix-socket`, with `POST /graphql` or `GET /schema`.
- What files, messages and recorded keys say is not on the graph, so it isn't in the answers.
  Your notes are, and names and attributes, many of them written by others: titles, branches, files.
- All windows wait while it works on an answer, so it stops after 3 seconds or 5000 things.
- While `status` says that the graph is not `complete`, as after a first start, things are missing.

## Workspaces

A workspace is a group of windows: Akashi's own panels and graphs, and any other program.
With the [i3](https://i3wm.org) window manager it is an i3 workspace, and Akashi can
remember it. ↗ beside "Workspaces" in the overview opens a map of them all.

The map never scrolls: whatever the size of its window, everything has a place on it.
It follows i3's tree. All workspaces, one workspace, a container in it and a single window
are each a view you can go to, and what has enough room is split up further.

- Each frame has a graph view with the same controls as any other. What Akashi knows of the
  windows in it is lit up, with all that is directly linked to that. Windows with too little
  room for a graph each share a wider one. At most 8 graphs show at once.
- In its corner is the layout in small: of the windows that share the graph, or of those
  around a window that has one of its own. Click a window or container there to go to it.
- The path at the top leads back up, as does Escape. The wheel goes up or down one step,
  except over a graph, where it zooms that. The other workspaces stay in a strip below.
- A graph starts out with only what is at most 2 links away; choose another distance, or
  everything, beside "Filters". "This window" brings what is lit up back into view. Filters
  set here are for that frame only and are not kept.
- A window with enough room also has a tree beside its graph: what runs in it, the
  repository and folders that works in, windows it opened, and what you wrote about it. ▾
  folds a branch. Zoomed in on the window you also see the command each process was started
  with, and can fold the whole tree.
- What has to do with your selection is outlined on the map.
- Processes of the same name are shown as one. Those of a window opened from another, like
  an editor started from a terminal, only show in the window they opened.
- Go back on the timeline and the map shows the workspaces as they were. Titles are not
  recorded, so windows then go by the name of their program.

- The disk icon remembers what is on a workspace and how it is split. "Put it back as
  remembered" undoes what changed, sizes included; clicking one that is not open brings it back.
- Zoom in on a window to go to it, move it, let it float, close it, or change how it
  shares its container. Or drag it to another workspace.
- Akashi's panels are opened when needed. Other programs are not started: a window that was
  closed is replaced by another one of the same program, if there is one that no other
  workspace remembers.
- i3's keys for numbered workspaces go by the number in front: `$mod+3` finds "3: Review".
- Windows and workspaces are on the graph too, linked to their processes, once they have
  been there for 10 seconds; processes after 30. The graph also has how a workspace is
  laid out, whether it is on screen, and which windows float.
- Without i3, a workspace only remembers which panels are open.

Akashi talks to i3 through `i3-msg`, and asks `xprop` which process a window belongs to.
What you remember is kept in `workspaces.edn` beside the log.

## Emacs

"Emacs" in the sidebar opens a map of what is open in it, which works like that of the
workspaces: all frames, one frame, a split in it and a single window are each a view to go
to, with a graph of what the buffers there are about.

- All buffers are listed beside the map, or below it in a narrow window: those used last
  first, those on screen brighter, and ● for unsaved changes. Type to find one. What
  doesn't fit is counted.
- Click a buffer to go to it, also if no window shows it. Drag it onto a window to show it there.
- Zoom in on a window to go to it, split it, close it, or save or close its buffer. Closing
  a buffer asks first, and is refused while its file has unsaved changes.
- "Open in Emacs" in the inspector opens a file there, in a new frame if there is none.
- Emacs can't ask anything while Akashi has it do something. If it wants to, for example
  because a file changed on disk, nothing is done and Akashi says so.
- Frames are on the graph, linked to their window on screen, or the terminal they are in,
  and to the buffers they show. So are buffers that are about something else on it: a file,
  a folder (Dired and Magit) or a process. Each once it has stayed as it is for 10 seconds.
  The others are only on the map, and show by their mode when you go back in time.
- A file that is open is on the graph if it is in a folder you added, also when git ignores
  it or the folder has too many files. For one that is somewhere else, Akashi offers to add
  its folder.

Akashi asks Emacs every 3 seconds through `emacsclient`, so the server has to run: a daemon,
or `M-x server-start`. It adds nothing to Emacs and needs no package or setting. For a server
with another name, set `EMACS_SOCKET_NAME`.

## Activity

"Activity" in the sidebar shows what you do as it happens, and what led to what: a key, the
i3 shortcut or Emacs command it ran, and the window or file that changed because of it. What
an event touches also lights up for a moment in the graphs.

**Recording is off until you start it, and takes in every key you press in every program,
passwords included.** It stays on for the next time you start Akashi, until you stop it. The
sidebar says so while it is on.

- What is seen goes to files of its own, `activity/` beside the log, readable only by your
  user: `keys-*.jsonl`, deleted after 30 days, and `actions-*.jsonl` for i3 and Emacs,
  deleted after 90. "Delete recorded keys…" removes the first right away.
- Keys come from X, through `xinput` and `xmodmap`, so not from Wayland.
- While recording, a hook in the running Emacs tells which commands run, with their keys,
  mode and file they come from. Letters you type are only counted. It removes itself when
  recording stops or Akashi is gone, and changes none of your files.
- Only what each source saw is written. What caused what is worked out when it is shown
  (`causes` in `activity.cljc`): the same keys told by two programs, what i3 was told to do,
  the file a command saved. A dashed line or "⇢?" is a guess, by time alone.
- What was seen three times or more goes on the graph: shortcuts, the commands they run or
  the workspaces they go to, and the packages and layers of Spacemacs those come from.

The "Spacemacs" tab says which layers you use: those of which a command ran, those that were
only loaded, which may do their work without any command, and those that weren't even loaded.
It also lists what could go, such as packages for versions of Emacs you no longer run. Akashi
removes none of it. It can only tell about the time it recorded.

## Problems

Resources in trouble get a ring on the graph: red for something failing now, amber for
something that ended or needs a look. The problems panel groups them by shared cause,
by missing folder and by Compose project, so one root cause shows up as one group.

| Resource   | Flagged when |
|------------|--------------|
| Container  | it keeps crashing, fails its health check, is dead, ran out of memory, or stopped with an error |
| Container  | a folder it mounts is gone; the folder appears on the graph, linked to everything that needs it |
| Repository | it has unresolved merge conflicts |
| Namespace  | it is part of a circle of namespaces that require each other |
| Project    | npm installed several versions of the same package for it |
| Workflow   | its newest finished run on the default branch failed |
| Alert      | it is open: red for leaked secrets and for high or critical severity |
| Alert      | it is a security report nobody has answered yet |
| Pull request | it is yours and open, and you can do something about it now: see below |
| Solution   | it is yours and open, but a merged one is at least as cheap (Race to Zero) |
| Process    | it ended but its parent never cleaned it up (a zombie) |

- When Docker starts a container whose folder is gone, it creates an empty one owned by
  root. Akashi still counts that folder as missing.
- "Stage all" asks first during a merge conflict, because staging marks it resolved.
- Exit codes 0, 130, 137 and 143 count as a deliberate stop, so a container that was
  force-killed is not flagged.
- Problems are worked out from the log and never stored, so they show in the past too.
- A pull request of yours is flagged when what it [waits for](#what-a-pull-request-waits-for) first is a new base
  because the one below it was merged or closed, conflicts, a required check that failed, or threads that must be
  resolved, and whenever a reviewer requested changes. Not while it is a draft or waits for the one below it, nor for
  a check that fails but isn't required: that shows in the inspector. If the rules can't be seen, checks that fail are
  only flagged when GitHub says that something blocks it.

## Dependencies

"Only dependencies" in a graph's filters hides everything else. Arrows point at what
is needed.

- **Projects** are folders with a `package.json`, `shadow-cljs.edn` or `deps.edn`.
- **Packages** come from npm and Maven, including the ones your packages need. Versions
  and links are read from `package-lock.json` and from what shadow-cljs saved in
  `.shadow-cljs/classpath.edn`. No package manager is run and nothing is downloaded.
- **Namespaces** are Clojure and ClojureScript files, linked to the namespaces and
  packages they require. Macros are a separate link, "uses macros from". Clojure's and ClojureScript's own are left out.

## Links in Markdown

A Markdown file points at what it links to: other files and folders, pictures, and
repositories, issues and pull requests on GitHub.

- Only what is on the graph is drawn. A link to a file that doesn't exist yet shows once it does.
- A path that starts with `/` is looked up from the top of the repository, as on GitHub.
- `[[Wiki links]]` are looked up by name among all files in the folder you added, whatever the
  case; `[[folder/name]]`, `[[name#heading]]` and `[[name|text]]` work too. If several files have
  the name, it is the closest one.
- Links in code are left out, as are files over 1 MB and those git ignores.

## Documents

"Documents" in the sidebar opens a window to read Markdown files in and move through them: one
in the middle, what links to it on its left, what it links to on its right. "Read" in the
inspector opens a file there too.

- It finds all Markdown files in the folders you added, also those the graph has no room for,
  and looks for changes only while the window is open. What git ignores is left out.
- Click a link or a neighbour to go there; Alt+Left and Alt+Right go back and forward. Ctrl+K
  finds a document by the words in its title or path.
- A link to a file that doesn't exist yet is dashed. Go there to create it.
- "Edit" opens the editor described below in place of the text.
- Links to issues, pull requests, files and READMEs on GitHub open here as well, read-only,
  with the links in them and your own files that link to them. They are fetched through `gh`
  when you go there, asked for again after two minutes, and never recorded. Paste an address
  into the search, or type `owner/name` or `owner/name#12`, to go to one.
- What links to the document and what it links to is drawn as a graph around it, with the links
  among those. Point at one to see what it is linked to, or click it to go there. The toolbar
  also has the graph of all documents, with the open one lit up, and plain lists.
- Websites and their pages are on the graph as soon as a Markdown file links to them, in every
  graph view, as are the files, issues and repositories on GitHub that one links to. Their
  addresses go in the log, but not those with a key in them. Nothing is fetched for it, and
  which pages you read isn't recorded.
- A link to a file on GitHub that you have a copy of, in a repository in a folder you added,
  opens your copy, which may differ. The toolbar goes from one to the other. Links to another
  branch or an old version open that.
- Web pages open here too, as only the part that is there to be read. One is fetched when you
  go to it, without cookies or scripts. What can't be shown so and anything on
  your own machine or network opens in your browser, after a question. Pictures from the web are
  not loaded and become links.
- PDFs up to 40 MB, from the web or in your folders, show as their pages, with text you can
  select and links that work. Forms and scripts in them do not. Those on GitHub still open in
  your browser.

What is to come, such as documents that are elsewhere, is in `docs/document-view.md`.

## Discord

With the token of a bot in the environment variable `DISCORD_BOT_TOKEN` when Akashi starts, it
reads what that bot can see on Discord. "Discord" in the sidebar opens a window with the servers
and channels, the messages of one or of all, and a graph of what they lead to.

- The whole history is read in the background, all channels back in time together, as quickly as
  Discord allows. It can be stopped at any moment: the next time Akashi goes on from there.
  After that it asks every minute what is new.
- The bot needs to be let into a channel, with "Read Message History", and "Message Content
  Intent" turned on in Discord's developer portal. Without that messages come in empty, so
  Akashi says so and doesn't begin.
- On the graph are the servers, channels and threads, and the messages that link to something or
  have a file, with who wrote them. They are linked to the issues, pull requests, commits,
  repositories and web pages they mention, also when written like `owner/name#12`. The
  inspector of a pull request so shows where it was talked about. They come in 250 at a time.
- All messages, also those without links, can be searched, with the names of files.
- The text of messages is only in `discord/messages.db` beside the log, which only you can read,
  and never in the log. The token isn't kept anywhere.
- Files are not downloaded. Click one to have it opened in your browser.
- Messages that were changed or deleted after they were read stay as they were. Direct messages
  aren't read, as Discord has no list of them for bots, nor private threads in which the bot isn't
  if it may not manage threads.

## Editing and reviewing

Select a file to edit it in the inspector, or press ⤢ there for a window of its own that
follows what you select. Vim keys are on; "vim" below the text turns them off.

- `:w` or Ctrl+S saves. If the file changed on disk since you opened it, it isn't
  saved; `:e!` drops your edits and loads the new text.
- Unsaved text is kept while you look at other things, but not after Akashi closes. It
  asks before that.
- Files over 256 KB, not in UTF-8 or with mixed line ends are read-only.

Pull requests show their diffs with review comments on the lines they are about, the
conversation and the checks. "Viewed" is only remembered while the window is open.
Links in what people wrote open in your browser, after a question if they leave
github.com. Pictures are not loaded and become links.

## Repositories

A clone is linked to the commit it *has checked out*, whether on a branch or not, and says how far
that is behind.

- "3 behind origin/main" counts the commits on the default branch of `origin` that aren't in what is
  checked out. A branch with another upstream also says how far it is ahead of and behind that.
- This is "as last fetched", since Akashi never fetches by itself. It doesn't say so when the clone has the
  newest commit that GitHub told of on the default branch. A clone without that one is *out of date*; by
  how much shows once you fetch. Only `origin` counts, not other remotes.
- In a shallow clone commits can't be counted, so it is unknown how far that is behind.
- A repository *pins* one commit of each submodule. Its inspector lists how far each of those is behind
  the default branch of the submodule. That may be on purpose, so it is not a problem. It is unknown for a
  submodule that isn't cloned, is shallow, or doesn't have the commit.
- A repository where nothing happened for two minutes is asked about every half to whole minute, and within
  seconds once git writes to it or a file changes that Akashi watches. So only a change to a file that isn't
  watched, or to a branch that isn't checked out and has a `/` in its name, can take that long to show.
- Commits you made without a branch are there as long as you have them checked out, the last 30.
- "Add a rule…" has examples for clones that are behind and submodules pinned to an old commit.
- Looking at a repository runs no program that its own settings name, such as a filter. Filters you set up for
  all repositories, like that of Git LFS, still run. Without a filter that only the repository has, a file can count as
  changed although it isn't. Files changed inside a submodule count there, not in the repository around it.
- What you tell Akashi to do, such as a commit, runs hooks and filters as in a terminal.

## Agent sessions

Sessions of Claude Code, OpenCode and Antigravity are on the graph, past and running, with the folder they work
in, the files they edited, read or ran a command on, the commits they made, their pull requests, and the helpers they started.
"Only agents" shows them by themselves.

- It reads the files that these programs keep anyway, every two seconds, and only what was added.
- What was said is never in the log: titles, paths, branches and times are. The inspector reads the last
  messages from those files when you look.
- "Ran a command on" is a guess: the command names a file that is there. If that file was last written while the
  command ran, it says "edited". So may a file that you saved in that moment, and for sessions of long ago an edit
  is missed when the file was changed again since.
- A session "made" the commits that came into a repository while it ran `git commit` there. One that was amended or
  rebased later is another commit, and isn't linked.
- A file in a worktree outside your folders counts as "a copy of" the one in the checkout it was made from.
- A session of OpenCode "worked in a clone of" a repository on GitHub, also when its folder is gone. OpenCode notes a sum
  of the address of the remote, or the first commit, and GitHub is asked through `gh` which of your repositories that is:
  once, and again after a day if there are some it can't tell. Of those
  without a clone here that your account has a part in, issues and pull requests are read too; others are only shown by name.
- Of one session 300 to 400 files are kept, those it edited first.
- "Follow it" in the inspector, or `akashi follow`, opens the session and the last three files it touched in windows
  on the i3 workspace `agents`, and changes them as it goes on. Close one and there is one less. It goes on after a restart.
- `akashi hooks on` has Claude Code, OpenCode and Antigravity tell Akashi at once when something happens, and the first
  two also when they wait for a permission. Akashi gets the name of the program, the id of the session and the name of
  the event, and nothing else. They are in `~/.claude/settings.json`, in the plugin `~/.config/opencode/plugins/akashi.js`
  and in `~/.gemini/config/hooks.json`. `akashi hooks off` removes them.

### Walkthroughs

An agent can show you several things beside each other and ask what you think of them: `akashi walk` opens a guide
with what the agent writes, and up to six windows with documents, code or anything on the graph, each at the part it is
about and with a note above it. You answer in the guide, by a button or in your own words, and the command prints that.
The skill `akashi-walk` tells agents how. Just ask for a walkthrough.

- With i3 it opens on a workspace of its own, `walkthrough`, and never among windows of yours. It takes you there when it
  begins. If you go elsewhere, later steps leave you there.
- You can write at any time. An agent that is at work gets it when it looks again. "End", or closing the guide, tells it to stop.
- Only what is in your folders, in worktrees of those, or on the graph can be shown. What the agent writes is shown as text:
  no HTML, no pictures, and links lead nowhere.
- What you both say is in memory for as long as the walkthrough is open, and never in the log. There is one at a time.

## GitHub

Repositories with a remote on github.com also show their issues, pull requests,
comments, reviews, review threads, workflows with their runs, self-hosted runners, and security alerts
(Dependabot, code scanning, secret scanning and advisories). "Only GitHub" hides the
rest. Pull requests are linked to their commits, the files they change and the issues they close,
review threads to their file, workflows to the file that defines them, and runs to
their commit.

- A conversation is drawn message by message: each comment or review points at the one
  it follows. Review comments sit around their thread, which says whether it is resolved
  or outdated, and are linked to the review they were part of. Resolved threads are dimmed.
- All issues and pull requests are there, closed ones too, with everything said in them. The
  first time that is read in parts, those changed longest ago first: 800 issues and 1,100 pull
  requests took about five minutes. After that only what changed is asked for.
- A pull request *has commit* links to each of its commits. One that is in no clone, because its
  branch was deleted or is in a fork, is told of by GitHub and sits with the pull request,
  *only in* that. When you fetch it, the one in your clone takes its place.
- A pull request that is to be merged into the branch of another one is *stacked on* that. GitHub tells
  the branch; that it belongs to the other one is worked out from its name. The default branch and branches
  that several pull requests were merged from don't count, as the work of many is collected there.
- People are everyone who wrote something, bots included. Select one to see the lines to
  what they wrote, in all repositories.
- Akashi asks through `gh`, with its login, and never changes anything on GitHub. If
  GitHub rejects a token in `GH_TOKEN` or `GITHUB_TOKEN`, it uses gh's own login.
- It asks every two minutes, or less often with more than four repositories. What it was told
  about issues and pull requests is kept in `github/` beside the log, readable only by your user and
  without what people wrote. Delete that folder to have everything read again.
- Alerts and runners are only visible to some accounts. What yours may not see is listed
  under "not shown" on the GitHub repository, so that no alerts is not taken for all clear.

### What a pull request waits for

GitHub says whether an open pull request can be merged, but not what is missing. Akashi works that out from the
branches, the reviews, the checks and the rules of the repository, which the inspector of the GitHub repository lists.
The first of these that holds is what it waits for, and the tooltip has the others:

1. another pull request, which it is stacked on
2. a new base, as the one below it was merged or closed
3. its author to finish it: it is a draft
4. conflicts to be resolved
5. a required check that failed or never ran. The inspector names it, and apart from those the checks that fail but
   aren't required
6. requested changes
7. threads to be resolved, where the rules ask for that. One that a person began and the author answered waits for a
   reviewer. One that a bot began waits for the author, who can resolve it
8. a reviewer
9. an update from its base
10. required checks to finish

If none does, it waits for nobody and can be merged, provided that GitHub says so: its word goes over what Akashi makes
of the rules. That is not to say that it should be, as a check that nobody requires may fail. If GitHub says that it is
blocked, it waits for "something GitHub doesn't name", such as code scanning.

- Everyone can see the rules for the default branch, but only administrators those for other branches. Where that leaves
  no reason, it waits for "rules you can't see".
- While GitHub is still working out whether it can be merged, what it said before stands. If it never said, that is
  not known.
- "Add a rule…" has examples for what the selected one holds up, what waits for you, and what can be merged.

## Race to Zero

With clones of [Race to Zero](https://racetozero.dev)'s `race-to-zero-engine` and
`open-algorithm-agents` in a folder you added, the graph also has its races, their cases and
every solution to those. They are recognised by their remotes, so there is nothing to set up.
"Only Race to Zero" hides the rest.

- A case shows its record and who holds it, the reference and baseline, and whether it is
  proven optimal. It says so when the record is yours, or was and has been beaten.
- A solution is linked to its case, the one it improves on or *took the record from*, its author,
  pull request, commit, the local branch it is on, and its files. So a file leads to the commits, pull
  request and solution that it is in, however long ago that was. A `.sbean` file beside
  the clones that has the plan of a solution, whatever its header says, is what that was *drafted in*.
  Those that lost the record are dimmed. It is *merged*, *open*, *not merged* (on
  a local branch, with no open pull request known) or *staged* (only a folder with a `metadata.json`).
- Races and solutions are sorted into categories, which are on the graph too. Their links only show
  when you select one. `(of-class ?node "Row orders")` finds all of one in a rule.
  - A race *is a* kind of problem, by its checker, like "Row orders" or "Boolean circuits", and *is
    about* a topic. The engine names 33 families, some of them twice; here they are 17 topics.
  - A solution was *found by* one or more methods, like "annealing" or "beam search", if its notes or
    its name say so. Three in ten do. Its inspector also says which agent wrote it, and by how
    many percent it lowered the record.
  - It is the *first* below the reference, a *new plan* that kept less than half of the record before,
    a *reworked* one that kept more, or a *reused plan* that an earlier solution has. How much is
    kept runs evenly from none to all, so where the line goes is a choice.
- Cases are linked to their research issue, and races and cases to the files beside the
  clones that have their name in theirs, like `ML016-1.sbean` or `solve_ml052.py`.
- Cases that are the *same problem as* another, or a *variant of* it with other limits or
  prices, are linked as the engine's own audit found them.
- Cases of any race are linked to the first with the *same shape*: what depends on what is the
  same, whatever things are called and in whatever order. That leaves out prices, sizes, limits, signs, the
  order in which a row reads and the order that rows are to end up in, so a plan may need adapting. A case that is a product of
  matrices says so, like "matrix product 2×2×4", as do those that are several at once. Tilings,
  sorting networks and approximations have no shape here.
- Bilinear cases that are the same but for which side is the output are linked as the *same tensor*:
  a plan for one is a plan for the other, with the sides swapped, if its limits allow.
- Solutions are compared by what they do, not how they are written: circuits by the values
  they work out, schedules by the steps that follow each other, covers by their pieces. One is
  linked to the first with the *same plan*, and to the one it most *resembles* for the same case and
  for another, from half in common. Its inspector says how much, and how much it kept of
  the one it improves on. That two are alike doesn't say that one came from the other. Plans of under five
  parts, and pull requests whose files aren't in a clone, are not compared.
- What isn't merged is a claim that nobody verified. On the graph those are hollow, pull
  request included, with amber links.
- "Race to Zero" in the sidebar opens a scoreboard: the claims beside the record they are up
  against, who has how many points and records, the latest records, and under "Standings"
  every case. "Kinds" shows for each kind or topic how many cases are open, how many of these nobody has
  beaten the reference of, how much new and reworked plans took off, and what records were found by and how many
  of those still stand. Click one to list its cases. Select a case or solution to see all its records and claims in a row. It goes back in time with
  the timeline. Points are 100 per merged solution, as on the site; what it gives for
  assists, reproductions and bugs isn't known here.
- "Where to look next" lists what is left to do, the most promising first. Cases that are the
  same problem, whether by the audit, by shape or as the same tensor, are one line, and so are those of
  one race that promise the same: who beats one mostly beats the others within two hours.
  - A case has a *good chance* if nobody beat its reference though at least half of its checker's
    cases were beaten, a *fair* one if nobody did where that is rarer or if it is large for its
    checker, and a *slight* one otherwise. It has *hardly* one if its record was found by a search
    that goes through everything, or has the same plan as a record elsewhere: in the same day and a
    half, looking every three hours, 1% of those fell within five hours. At seven moments in the first day and a half, 34%, 12%
    and 3% of those fell within five hours. How busy a case was, and whether one like it had
    just improved, said nothing about that. It is about what people tried, so not a law.
  - For a product of matrices the best that anyone found, in the races or not, says more:
    the case is behind that, or nobody knows better.
  - What someone works on right now, by the files named after the case (like `perm/V02-3.txt`)
    that changed in the last half hour, comes after all that nobody does. Several agents may be at
    work and none sees what the others do. That someone worked on a case since its record without
    result is only shown: such cases fell as often as others.
  - What was searched in vain comes later, and what someone has a better solution for comes last.
- A search that finds nothing leaves no solution, so keep a note of it: a line for each run in a file
  whose name ends in `attempts.jsonl`, beside the clones, like
  `{"case":"G03-2","version":1,"method":"row order annealing","start":"random order","seconds":60,"cost":162,"at":1767132000000}`.
  A case then says whether searching *found better*, *fell short* of the record, *only equalled* it, did so *rarely* (in half
  of the runs or fewer), or *levelled off*: at least two runs, and three in four, ended at it. Only runs of at
  least half the longest time count, and only those that got there alone: one with `"start":"best known"` and the
  `"record"` it began at can't end above that, so it counts only if it went below. Of several methods the one
  that got furthest is judged. How often runs agree tells
  whether there is more: for row orders the next, longer or better search went lower 17 of 40 times where few
  did, 7 of 24 times where a search fell short of the record, and once in 56 where they agreed. So the first two
  kinds move up, and the last moves down. Another method may still find more.
- "Worth trying elsewhere" lists cases that may have fallen behind one like them. When nothing but names
  and the order of rows differ, or only which side is the output, and the unit is the same, those are the cases
  that cost more than the other. Otherwise it is only a hint: the other improved
  after their record was set, and the two records don't have the same or a similar plan. A plan
  for a circuit isn't suggested for a bilinear race, which doesn't allow a×b to be b×a, nor an order of
  rows where they read in another order. Nothing was tried, and a plan is somebody's: the races give no
  points for one that is only copied to the same problem.
- Issues and merged pull requests that the GitHub part hasn't read yet are added, so that they
  can be read in the inspector.
- Select a race or case to read its contract, or a solution for its notes and Safe Bean.
- All this is as of when you last fetched the clones: Akashi doesn't fetch, asks nothing of
  the site and submits nothing. Costs are what the metadata claims; for an open pull request
  that isn't on a local branch, what its name ends in. Once it is merged, its cost is unknown until you fetch.
- It looks every 30 seconds, at up to 5,000 files beside the clones.
- "Add a rule…" has examples for the cases you hold, those you lost and what isn't merged yet.

## What is recorded

The log contains file paths, process names, commit subjects and authors, container
names, the programs that windows belong to, workspace names and layouts, the modes of what is open in Emacs and how its frames are split, package and namespace names, titles, labels, states, names of branches and checks, merge rules and user names from GitHub, names of servers, channels, members and files on Discord, names and costs from Race to Zero, and your notes, tags and commit messages, in plain
text and readable only by your user. Command lines, environments, window titles, the names of Emacs buffers,
other file contents and container logs are shown in the inspector or on the map of workspaces but never written.

`graph.db` and `journal-known.db` beside the log have the same in them, and are also readable only by your user.

Earlier versions kept the log in `events.edn`. The first start copies it to `journal`, which can take a few
minutes, in which you can use what is there already, and needs about three times its size on disk. The old file is never changed. What is recorded after that
is only in `journal`. Delete `events.edn` once you don't want to go back.

Key presses are never in this log. If you record your activity, they are in files of their
own: see [Activity](#activity).

The text of issues, pull requests, comments, reviews and alerts, and diffs, are fetched from GitHub
when you select one, and not written either. Leaked secrets themselves are never asked for.

## Olympiad

Tests say whether the app does the right thing, and the trials of Olympiad whether it does it quickly
enough. They measure, and fail if what they measured isn't within bounds.

```sh
npm run olympiad                                # all of them
npm run olympiad -- github                      # those with that in their name
npm run olympiad -- --level unit --tag layout   # or by level, tag, suite: see --help
npm run olympiad -- --last-failed -v            # those that were outside, with all that was measured
npm run olympiad -- github-trial/nothing --profile   # where its time goes
npm run olympiad -- --coverage                  # which functions no trial measures; -v names them
npm run olympiad:app                            # builds the app for the e2e trials, after each change
```

There are three levels. `unit` is about functions by themselves, `integration` about some of the app
with made-up repositories and answers of GitHub, and `e2e` about all of it, on a screen that nobody sees,
which needs `Xvfb`. All of it happens in new folders with made-up data. The app in an `e2e` trial
finds none of your programs but `git`, though it does list your processes, as it always does. Each
trial has a process of its own, and one runs at a time.

The trials are in `trials/`, in namespaces that end in `-trial`. A trial looks like code, and is data:

```clojure
(defaction ask-git "One round of looking at all clones." [] (git/poll!))

(deftrial nothing-new
  "Where nothing happened for a while nobody is asked."
  {:level :integration :tags #{:git :idle}}
  (given [dir   (world/folder)
          repos (world/clones dir {:repos 12 :commits 1500})]
    (world/ask-git))
  (perform
    (sample :again {:times 15 :warmup 3} (world/ask-git)))
  (cleanup (world/clean-up dir))
  (expect (<= (median :again :cpu-ms) 5)
          (= (sum :again :events) 0)))
```

What it does is done by actions, which are functions made with `defaction`. Around them go `sample`,
which measures, `let`, `repeat`, `parallel`, `until`, `record`, `pause` and `gc`. Measured are `:wall-ms`,
`:cpu-ms`, `:blocked-ms` (the longest that nothing else got a turn), `:gc-ms`, `:heap-mb` and what the code
counts with `tally!`. A bound can be about a number, or about another measurement, as in `(<= (median
:at-once :wall-ms) (median :one-by-one :wall-ms))`, which holds on any computer. Prefer those, and counts.
Times are made comparable first: each trial finds out how fast the computer is just then.

As trials are data, a choice of them can be a file, to change and to run elsewhere:

```sh
npm run olympiad -- --tag github --export plan.edn
npm run olympiad -- --plan plan.edn
```

Such a plan can only name actions that are in the code (`--actions` lists them). `--explain` says what it
would do. `--save-baseline` keeps what was measured, and `--compare` fails what takes a quarter longer than
then, or as much as `--tolerance` says. `--junit`, `--json` and `--edn` write the results to a file.

`olympiad/` has Olympiad itself, which knows nothing of Akashi.

## Checks on pull requests

`.github/workflows/checks.yml` runs three jobs that are required: **Test**, **Build** (a release build; in
both, a compiler warning is an error) and **Security** (known vulnerabilities in npm
packages, and secrets anywhere in the history). Dependabot proposes updates weekly.
A fourth, **Olympiad**, measures at the levels `unit` and `integration` and is not a requirement, as
those computers are shared.

`.github/ruleset.json` makes them a requirement: `main` only changes through a pull
request that is up to date, passes those three and has no open review threads. To apply it:

    gh api repos/OWNER/akashi/rulesets --input .github/ruleset.json

GitHub only enforces rulesets on public repositories and on paid plans.

## Limits

- The timeline goes back 30 days. On startup, older observations are dropped for good
  once there are 1,000 of them. Your notes, tags, connections and action history, and
  the last known state of every resource, are always kept.
- Files ignored by git are left out, unless the folder you add is itself ignored, or they are open in Emacs.
- 5,000 entries per folder. Files beyond those are there if one of the 30 newest commits of a repository
  changed them, and at most 30 files in all, or if they are part of a solution.
- Per repository the 20,000 newest commits on its branches, those of its remotes as last fetched, and its
  tags, linked to up to 200 files each. Others are there if a pull request or solution leads to them, or if
  they are checked out or pinned.
  A shallow clone only has the history it was cloned with.
- Commits are linked to files that still exist. After a rename, older commits stay with
  the old name. Merge commits are not linked to files.
- Per GitHub repository: the 10,000 issues and 10,000 pull requests updated last, 20
  workflow runs and 50 alerts of each type. GitHub tells of at most 250 commits per pull
  request. Resolved threads are kept up to date for all open pull requests and the 20 merged ones updated
  last, and so are up to 100 checks, conflicts and the base of the open ones. Selecting a pull request shows up to 100 threads, with 50 comments each, and 100
  files. Only github.com.
- 300 packages per project from each of npm and Maven, closest to the project first.
- Without a lock file, or with only a `deps.edn`, just the packages a project names
  itself are shown. Source files are linked for Clojure only.
- Only your own processes, and only once they are 30 seconds old.
- Processes are not available on Windows.
- Missing folders are only checked when Docker runs on this machine, and not for
  temporary folders such as `/tmp`.
- DataScript is a copy of Logseq's fork with a few changes, in `vendor/` (see its README), as only that
  can keep a graph on disk from ClojureScript. Updates have to be taken over by hand.
- When the graph has to be made anew, the whole log is gone through, for which a log of some
  800,000 events no longer has enough memory.

## License

GPL-3.0, see [LICENSE](LICENSE), with an [exception](LICENSE-EXCEPTION.md) that allows
combining it with the EPL-licensed libraries it uses.
