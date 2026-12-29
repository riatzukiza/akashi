# Akashi

A desktop graph of what is on your machine (files, processes, git repositories,
Docker containers and images), what your projects depend on, and what you know about it (notes, tags and your own
connections). Everything is stored as events, so you can scrub back to any earlier
state.

## Run it

Needs Node 22.12+, Java 21+, and `git`. Docker is optional.

```sh
npm install
npm run build && npm start      # optimized build
```

For development, with hot reload:

```sh
npm run dev                     # compiles, opens the app, updates it on save
npm test
```

`npm run dev` hot reloads the interface, styles and main-process code while keeping
your selection and graph layout. It restarts the app when `app/preload.js` changes, or
when you press Enter, which you need after editing window options or startup code.
Compile errors show in the window or the terminal. It keeps its own log in `.dev/`.
Arguments after `--` go to Electron.

On some Linux systems Electron aborts with "SUID sandbox helper binary was found, but
is not configured correctly". Fix it once per Electron install:

```sh
sudo chown root:root node_modules/electron/dist/chrome-sandbox
sudo chmod 4755 node_modules/electron/dist/chrome-sandbox
```

Set `AKASHI_HOME=/some/dir` to keep the event log somewhere other than Electron's
user data directory, for example to try things out without touching your real log.

## How it works

```
 adapters ──► store/emit! ──► events.edn          main process
 commands ──►     │           (append-only)
                  ▼ IPC, EDN
             projection ──► DataScript ──► re-posh ──► graphology ──► sigma
                                                      renderer
```

- **Events are the source of truth** (`event.cljc`, Malli schemas). An adapter
  reports a complete snapshot of a resource, and only differences are recorded.
- **The graph is a fold** (`projection.cljc`). Time travel replays a prefix of the
  log. What you wrote about a resource outlives the resource.
- **Commands name resources by id** (`command.cljc`). The main process looks up the
  path, pid or container itself, asks before anything destructive, and records
  the outcome as an event.

| To add…            | Change |
|--------------------|--------|
| a resource kind    | `Kind` in `event.cljc`, an adapter calling `store/reconcile!`, `kind-style` in `graph.cljs`, `kind-order` in `views.cljs` |
| an action          | `fields` in `command.cljc`, `run!*` in `main/commands.cljs`, a button in `views.cljs` |
| a kind of problem  | a rule in `health.cljc`, and a query feeding `:problems` in `subs.cljs` if it reads new attributes |
| a kind of knowledge | a schema in `event.cljc` and a `project*` method |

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
| Process    | it ended but its parent never cleaned it up (a zombie) |

- When Docker starts a container whose folder is gone, it creates an empty one owned by
  root. Akashi still counts that folder as missing.
- "Stage all" asks first during a merge conflict, because staging marks it resolved.
- Exit codes 0, 130, 137 and 143 count as a deliberate stop, so a container that was
  force-killed is not flagged.
- Problems are worked out from the log and never stored, so they show in the past too.

## Dependencies

"Only dependencies" above the list of kinds hides everything else. Arrows point at what
is needed.

- **Projects** are folders with a `package.json`, `shadow-cljs.edn` or `deps.edn`.
- **Packages** come from npm and Maven, including the ones your packages need. Versions
  and links are read from `package-lock.json` and from what shadow-cljs saved in
  `.shadow-cljs/classpath.edn`. No package manager is run and nothing is downloaded.
- **Namespaces** are Clojure and ClojureScript files, linked to the namespaces and
  packages they require. Macros are a separate link, "uses macros from". Clojure's and ClojureScript's own are left out.

## What is recorded

The log contains file paths, process names, commit subjects and authors, container
names, package and namespace names, and your notes, tags and commit messages, in plain
text and readable only by your user. Command lines, environments, other file contents
and container logs are shown in the inspector but never written.

## Limits

- The timeline goes back 30 days. On startup, older observations are dropped for good
  once there are 1,000 of them. Your notes, tags, connections and action history, and
  the last known state of every resource, are always kept.
- Files ignored by git are left out, unless the folder you add is itself ignored.
- 5,000 entries per folder, 30 recent commits per repository, linked to up to 200 files each.
- Commits are linked to files that still exist. After a rename, older commits stay with
  the old name. Merge commits are not linked to files.
- 300 packages per project from each of npm and Maven, closest to the project first.
- Without a lock file, or with only a `deps.edn`, just the packages a project names
  itself are shown. Source files are linked for Clojure only.
- Only your own processes, and only once they are 30 seconds old.
- Processes are not available on Windows.
- Missing folders are only checked when Docker runs on this machine, and not for
  temporary folders such as `/tmp`.
- `datascript` is pinned to 1.5.4: newer versions break posh (see `posh_test.cljs`).
