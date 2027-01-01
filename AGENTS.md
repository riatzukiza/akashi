# Working on Akashi

For agents, and for people who want the short version. [README.md](README.md) says what Akashi does and how it
works; read "How it works" before you change code. [docs/README.md](docs/README.md) leads to everything else.

Akashi is an Electron app in ClojureScript that shows a machine, its projects and what happens to them as a
graph. Events in an append-only log are the source of truth, and everything else is made from them.

## Don't get in the way of the running app

The owner works with the development app open, and watches changes appear in it.

- **Work in a worktree**, not in the checkout that the app runs from: `git worktree add ~/worktrees/akashi/<name> -b <branch>`,
  then `npm ci`. Saving a file in that checkout changes the running app at once, and a worktree in a folder that
  Akashi watches ends up on the graph.
- Don't run `npm run build` or `shadow-cljs release` in that checkout: it overwrites what the app uses.
- Changing `:dependencies` in `shadow-cljs.edn` makes the running compiler refuse all others until it is restarted.
- Don't stop, restart or reinstall the development app or `akashi-stable` unless you were asked to.
- Try things out with a folder of your own: `AKASHI_HOME=/some/dir`. Never write to `.dev/` or to
  `~/.local/share/akashi/home`, which hold the owner's real logs.

## Commands

```sh
npx shadow-cljs compile test && node out/test.js            # all tests, in one process as GitHub does
node out/test.js --test=akashi.graphs-test                  # one namespace
npx shadow-cljs release main rebuild renderer --config-merge '{:compiler-options {:warnings-as-errors true}}'
npm audit --audit-level=high
npm run olympiad -- github                                  # trials: is it still quick? See the README
akashi ask '{problems {cause total}}'                       # the graph of the stable app, if it runs
```

Before you say that a change is done, run the first, third and fourth; they don't depend on each other once the
tests are compiled. Run the trials of what could have become slower. A namespace that passes by itself can
still break another: effects of re-frame are global, so tests register their stand-ins when they start.

## Where things are

| Folder | What |
|---|---|
| `src/akashi/*.cljc` | pure: events, the projection to a graph, query rules, problems. Most logic belongs here |
| `src/akashi/main/` | the main process: log, graph, session, views, one adapter for each source, `api.cljs` |
| `src/akashi/renderer/` | the windows. They hold no data: they watch views and send events |
| `test/`, `trials/`, `olympiad/` | tests, trials, and what runs the trials |
| `vendor/` | a changed DataScript. Say in `vendor/README.md` what you change |
| `docs/` | vision, personas, roadmap, tickets |
| `.claude/skills/` | skills for agents that use Akashi, not for those who work on it |

The table "To add…" in the README says which files a new kind, attribute, action or panel touches.

## What has to stay true

- **Nothing invalid reaches the log**, and a log from before still opens. `projection/graph` gives what
  `projection/replay` gives; `projection_test` holds them together.
- **An adapter reports all it knows of a resource**, and only differences are recorded. If it can't tell, it says
  nothing: reporting less looks like something was deleted.
- **Windows can't make things up.** What they may send is in `from-windows`, and what they may watch in `for-windows`.
- **Commands name resources by id**, and the main process looks up the rest. What destroys something asks first.
- **The main process must not stall**: all windows wait for it. Don't go through the whole graph after
  each change; go by the index, as `main/index.cljs` and `reg-seldom!` do.
- **What others wrote is not trusted**: titles, messages, pages, file names, and the settings inside a repository.
  Run programs with `util/exec` and a list of arguments, never through a shell. To read a repository use `git/git`, or
  what `main/guard.cljs` gives: plain git runs programs that the settings of a repository name.
- **Private things stay private.** Text of messages and files and recorded keys are not in the log. The repository is
  public: no tokens, private data or paths of the owner in commits, tests, tickets or pictures.

## Style

- Plain, concrete English in code, docs, messages and commits. Short sentences, no hype.
- A docstring or comment says why, or what would surprise. Names say the rest.
- Small pure functions, and the same words for the same things as the code around it.
- No new dependency without a reason in the commit. Versions of actions are pinned to a commit.
- User text in the app says what happened and what to do about it.

## Branches, commits and tickets

- Branch first. Nobody pushes to `main`; pull requests need the checks Test, Build and Security.
- Commit, push and open pull requests only when asked to. A person reviews before a merge.
- A commit says in its first line what is different for who uses or reads it: "Ask git only about repositories where
  something may have happened".
- Work comes from [tickets](docs/tickets/README.md). Agents may draft them; the owner opens them.
- Notes arrive in the [inbox](docs/inbox/README.md). Don't change the words of a note.
- Say what you did not do or could not check.
