# Akashi

A desktop graph of what is on your machine (files, processes, git repositories,
Docker containers and images) and what you know about it (notes, tags and your own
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
| a kind of problem  | a rule in `health.cljc` |
| a kind of knowledge | a schema in `event.cljc` and a `project*` method |

## What is recorded

The log contains file paths, process names, commit subjects and authors, container
names, and your notes, tags and commit messages, in plain text and readable only by
your user. Command lines, environments, file contents and container logs are shown
in the inspector but never written.

## Limits

- The timeline goes back 30 days. On startup, older observations are dropped for good
  once there are 1,000 of them. Your notes, tags, connections and action history, and
  the last known state of every resource, are always kept.
- Files ignored by git are left out, unless the folder you add is itself ignored.
- 5,000 entries per folder, 30 recent commits per repository.
- Only your own processes, and only once they are 30 seconds old.
- Processes are not available on Windows.
- `datascript` is pinned to 1.5.4: newer versions break posh (see `posh_test.cljs`).
