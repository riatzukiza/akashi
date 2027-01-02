#!/usr/bin/env node
// The stable Akashi: a release build that runs as a service beside the development app, with a
// folder and a log of its own. See "A stable one beside it" in the README.
import { execFileSync, spawn } from "node:child_process";
import {
  chmodSync, existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, readlinkSync, realpathSync, renameSync, rmSync, statSync,
  symlinkSync, writeFileSync,
} from "node:fs";
import { request } from "node:http";
import { homedir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const checkout = path.dirname(path.dirname(fileURLToPath(import.meta.url)));
const base = path.join(process.env.XDG_DATA_HOME || path.join(homedir(), ".local/share"), "akashi");
const releases = path.join(base, "releases");
const current = path.join(base, "current");
const home = process.env.AKASHI_HOME || path.join(base, "home");
const service = "akashi-stable.service";
const kept = 3; // releases, the current one included

const help = `akashi ask '<GraphQL>' ['<variables as JSON>']   ask the running Akashi; - reads the query from stdin
akashi schema                                   what there is to ask
akashi status                                   whether it runs, and what of the graph is there
akashi open                                     open its window
akashi read <file>                              open a document in its window, if it is in a folder you added
akashi follow [session|off]                     open what an agent works on, on the i3 workspace "agents"; without a
                                                session, whichever works
akashi walk '<JSON>'                            show things beside each other with what you say about them, and print
                                                what the user answers; - reads the JSON from stdin
akashi walk wait|end <walk>                     wait for the next answer, or close its windows
akashi hooks on|off [claude|opencode|antigravity]
                                                have agents tell Akashi at once when something happens in a session
akashi install [commit]                         build that commit of this checkout, and run it from now on
akashi rollback                                 go back to the release before

AKASHI_HOME=<data folder> asks another one, such as .dev of a checkout that runs with AKASHI_API=1.`;

const fail = (text) => { console.error(text); process.exit(1); };
const run = (command, args, options) => execFileSync(command, args, { stdio: "inherit", ...options });
const read = (command, args, options) => execFileSync(command, args, { encoding: "utf8", ...options }).trim();

// --- asking --------------------------------------------------------------------

function send(method, url, body, timeout = 30000) {
  return new Promise((resolve, reject) => {
    const req = request({ socketPath: path.join(home, "api.sock"), method, path: url, timeout }, (res) => {
      let text = "";
      res.setEncoding("utf8");
      res.on("data", (chunk) => (text += chunk));
      res.on("end", () => resolve(text));
    });
    req.on("timeout", () => req.destroy(new Error("no answer within 30 seconds")));
    req.on("error", reject);
    req.end(body);
  }).catch((e) => fail(["ENOENT", "ECONNREFUSED"].includes(e.code)
    ? `No Akashi answers in ${home}. Start it with: systemctl --user start ${service}`
    : `Akashi didn't answer: ${e.message}`));
}

async function ask(query, variables) {
  let values;
  try { values = variables ? JSON.parse(variables) : undefined; } catch (e) { fail(`The variables are no JSON: ${e.message}`); }
  const answer = JSON.parse(await send("POST", "/graphql", JSON.stringify({ query, variables: values })));
  console.log(JSON.stringify(answer, null, 2));
  if (answer.errors) process.exitCode = 1;
}

// Somebody may take long to answer, so this waits for as long as it takes.
async function walk(what, id) {
  if (!what || (["wait", "end"].includes(what) && !id)) fail(help);
  let asked;
  if (what === "wait" || what === "end") asked = { walk: id, ...(what === "end" && { end: true }) };
  else try { asked = JSON.parse(what === "-" ? readFileSync(0, "utf8") : what); } catch (e) { fail(`That is no JSON: ${e.message}`); }
  for (const view of Array.isArray(asked?.views) ? asked.views : [])
    if (typeof view?.file === "string") view.file = path.resolve(view.file);
  const answer = JSON.parse(await send("POST", "/walk", JSON.stringify(asked), 0));
  if (answer.errors) fail(answer.errors.map((e) => e.message).join("\n"));
  console.log(JSON.stringify(answer, null, 2));
}

// --- its windows ----------------------------------------------------------------

// it finds the one that runs, which opens the window, and ends
function open(...args) {
  spawn(path.join(current, "node_modules/electron/dist/electron"), [current, ...args], {
    detached: true, stdio: "ignore",
    env: { ...process.env, AKASHI_HOME: home, AKASHI_DAEMON: "1",
           CHROME_DEVEL_SANDBOX: readFileSync(unitFile, "utf8").match(/CHROME_DEVEL_SANDBOX=(.+)/)[1] },
  }).unref();
}

async function openDocument(name) {
  if (!name) fail(help);
  if (!existsSync(name)) fail(`There is no ${name}`);
  const file = realpathSync(name);
  const { data } = JSON.parse(await send("POST", "/graphql", JSON.stringify({ query: "{status {folders}}" })));
  if (!data.status.folders.some((folder) => file === folder || file.startsWith(path.join(folder, path.sep))))
    fail(`${file} is in none of the folders you added to Akashi:\n${data.status.folders.join("\n")}`);
  open(`--read=${file}`);
}

// --- hooks of agents ----------------------------------------------------------------

// Runs beside a session. So it never fails, and ends soon, whatever happens. Antigravity waits for
// it and wants an answer: one that changes nothing.
async function hook(program = "claude") {
  let asked = {};
  try { asked = JSON.parse(readFileSync(0, "utf8")); } catch { /* this isn't from a hook */ }
  const event = asked.hook_event_name ?? asked.hookEventName;
  const session = asked.session_id ?? asked.conversationId;
  if (program === "antigravity") console.log(event === "Stop" ? '{"decision":"allow"}' : "{}");
  setTimeout(() => process.exit(0), 1000).unref();
  if (session && event) {
    await new Promise((done) => {
      const req = request({ socketPath: path.join(home, "api.sock"), method: "POST", path: "/hook" }, (res) => { res.resume(); res.on("end", done); });
      req.on("error", done); // no Akashi runs
      req.end(JSON.stringify({ program, session, event })); // what was said stays there
    });
  }
  process.exit(0);
}

const command = `${path.join(homedir(), ".local/bin/akashi")} hook`;

// In one step, with what was there kept beside it. What is a link stays one.
function replace(file, text) {
  const there = existsSync(file), real = there ? realpathSync(file) : file;
  if (there) writeFileSync(`${real}.before-akashi`, readFileSync(real), { mode: 0o600 });
  writeFileSync(`${real}.next`, text, { mode: there ? statSync(real).mode & 0o777 : 0o600 });
  renameSync(`${real}.next`, real);
}

const json = (file) => (existsSync(file) ? JSON.parse(readFileSync(file, "utf8")) : {});
const pretty = (value) => `${JSON.stringify(value, null, 2)}\n`;

const told = ["SessionStart", "UserPromptSubmit", "PreToolUse", "PostToolUse", "PermissionRequest", "Notification", "Stop", "SubagentStop", "SessionEnd"];

function claudeHooks(folder, on) {
  const file = path.join(folder, "settings.json"), settings = json(file), all = settings.hooks ?? {};
  for (const event of told) {
    // only ours: others may share a group with it
    const others = (all[event] ?? []).map((group) => ({ ...group, hooks: (group.hooks ?? []).filter((h) => h.command !== command) }))
      .filter((group) => group.hooks.length);
    if (on) others.push({ hooks: [{ type: "command", command, async: true, timeout: 5 }] });
    if (others.length) all[event] = others; else delete all[event];
  }
  if (Object.keys(all).length) settings.hooks = all; else delete settings.hooks;
  replace(file, pretty(settings));
  return file;
}

// Not PreToolUse: there an answer without a decision allows the tool, and you would no longer be asked.
function antigravityHooks(folder, on) {
  const file = path.join(folder, "hooks.json"), { akashi: _, ...all } = json(file);
  const ours = [{ type: "command", command: `${command} antigravity`, timeout: 5 }];
  if (on) all.akashi = { SessionStart: ours, PreInvocation: ours, PostToolUse: [{ matcher: "*", hooks: ours }], Stop: ours };
  if (on || existsSync(file)) replace(file, pretty(all));
  return file;
}

const mark = "// Made by `akashi hooks on`, and removed by `akashi hooks off`.";

// Runs in the server of OpenCode, so it must not wait for Akashi, nor throw.
const plugin = () => `${mark}
// Tells Akashi the id of a session and the name of an event, and nothing else.
import { request } from "node:http";

const socketPath = ${JSON.stringify(path.join(home, "api.sock"))};
const told = new Set(["session.created", "session.execution.started", "session.execution.succeeded", "session.execution.failed",
  "session.execution.interrupted", "session.tool.called", "session.tool.success", "session.tool.failed",
  "permission.asked", "permission.replied", "form.created", "form.replied", "form.cancelled"]);

function tell(session, event) {
  const req = request({ socketPath, method: "POST", path: "/hook", timeout: 1000 }, (res) => res.resume());
  req.on("error", () => {});
  req.on("timeout", () => req.destroy());
  req.end(JSON.stringify({ program: "opencode", session, event }));
}

export default {
  id: "akashi",
  async setup(ctx) {
    const stop = new AbortController();
    (async () => {
      for await (const { type, data } of ctx.event.subscribe({ signal: stop.signal })) {
        const session = data?.sessionID ?? data?.form?.sessionID;
        if (session && told.has(type)) try { tell(session, type); } catch { /* it is only news */ }
      }
    })().catch(() => {});
    return () => stop.abort();
  },
};
`;

function opencodeHooks(folder, on) {
  const file = path.join(folder, "plugins", "akashi.js");
  if (existsSync(file) && !readFileSync(file, "utf8").startsWith(mark)) throw new Error("somebody else made that file");
  if (on) {
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(`${file}.next`, plugin());
    renameSync(`${file}.next`, file);
  } else rmSync(file, { force: true });
  return file;
}

function hooks(way, only) {
  const agents = {
    claude: [process.env.CLAUDE_CONFIG_DIR || path.join(homedir(), ".claude"), claudeHooks],
    opencode: [path.join(process.env.XDG_CONFIG_HOME || path.join(homedir(), ".config"), "opencode"), opencodeHooks],
    antigravity: [path.join(homedir(), ".gemini", "config"), antigravityHooks],
  };
  if (!["on", "off"].includes(way) || (only && !agents[only])) fail(help);
  let failed = false;
  for (const [name, [folder, change]] of Object.entries(agents)) {
    if (only ? name !== only : !existsSync(folder)) continue;
    try { console.log(`${name}: hooks are ${way} in ${change(folder, way === "on")}`); }
    catch (e) { failed = true; console.error(`${name}: nothing was changed in ${folder}: ${e.message}`); }
  }
  if (failed) process.exit(1);
}

// --- installing ----------------------------------------------------------------

const setuid = (file) => {
  try { const s = statSync(file); return s.uid === 0 && (s.mode & 0o4000) !== 0; } catch { return false; }
};

// Chromium's sandbox needs a helper that belongs to root, which npm can't make. One will do for all
// releases, if they have none of their own.
function helper() {
  const shared = "/usr/local/lib/akashi/chrome-sandbox";
  const own = path.join(checkout, "node_modules/electron/dist/chrome-sandbox");
  const before = existsSync(unitFile) && readFileSync(unitFile, "utf8").match(/CHROME_DEVEL_SANDBOX=(.+)/)?.[1];
  const found = [shared, before, process.env.CHROME_DEVEL_SANDBOX, own].find((file) => file && setuid(file));
  if (!found) fail(`Chromium's sandbox needs a helper that belongs to root. Make one, once:
  sudo install -D -o root -g root -m 4755 ${own} ${shared}`);
  return found;
}

const unitFile = path.join(process.env.XDG_CONFIG_HOME || path.join(homedir(), ".config"), "systemd/user", service);
const unit = (sandbox) => `# Written by \`akashi install\`, see scripts/akashi.mjs of Akashi.
[Unit]
Description=Akashi, the stable one
After=graphical-session.target
PartOf=graphical-session.target
StartLimitIntervalSec=120
StartLimitBurst=5

[Service]
ExecStart="${current}/node_modules/electron/dist/electron" "${current}"
Environment="AKASHI_HOME=${home}"
Environment="AKASHI_NAME=Akashi stable"
Environment=AKASHI_DAEMON=1
Environment=AKASHI_API=1
Environment=CHROME_DEVEL_SANDBOX=${sandbox}
UMask=0077
# the development app and what you do go first
Nice=5
# only the main process gets the signal, and has time to save the graph
KillMode=mixed
TimeoutStopSec=90
Restart=on-failure
RestartSec=5
`;

function link(target, file) {
  mkdirSync(path.dirname(file), { recursive: true });
  const there = lstatSync(file, { throwIfNoEntry: false });
  if (there && !there.isSymbolicLink()) return console.warn(`${file} is something else, so it stays as it is.`);
  const next = `${file}.next`;
  rmSync(next, { force: true });
  symlinkSync(target, next);
  renameSync(next, file); // at once, so there always is one
}

const use = (release) => link(path.join("releases", release), current);
const inUse = () => (existsSync(current) ? path.basename(readlinkSync(current)) : null);
const made = () => readdirSync(releases).filter((name) => !name.startsWith("."))
  .sort((a, b) => statSync(path.join(releases, b)).mtimeMs - statSync(path.join(releases, a)).mtimeMs);
const active = () => { try { return read("systemctl", ["--user", "is-active", service]) === "active"; } catch { return false; } };

function restart() {
  if (active()) run("systemctl", ["--user", "restart", service]);
  else console.log(`Start it with: systemctl --user start ${service}`);
}

function install(ref = "HEAD") {
  if (!existsSync(path.join(checkout, ".git"))) fail("Run this from a git checkout: npm run stable");
  const commit = read("git", ["rev-parse", "--short=12", "--verify", `${ref}^{commit}`], { cwd: checkout });
  const sandbox = helper();
  const release = path.join(releases, commit);
  mkdirSync(releases, { recursive: true });
  mkdirSync(home, { recursive: true });
  chmodSync(home, 0o700);
  if (!existsSync(release)) {
    const next = path.join(releases, `.${commit}`); // only gets its name once it is complete
    rmSync(next, { recursive: true, force: true });
    mkdirSync(next);
    console.log(`Building ${commit} in ${releases}`);
    run("tar", ["-x", "-C", next], {
      input: execFileSync("git", ["archive", commit], { cwd: checkout, maxBuffer: 2 ** 30 }),
      stdio: ["pipe", "inherit", "inherit"],
    });
    run("npm", ["ci", "--no-audit", "--no-fund"], { cwd: next });
    run("npm", ["run", "build"], { cwd: next });
    const own = path.join(next, "node_modules/electron/dist/chrome-sandbox");
    if (!setuid(own)) rmSync(own, { force: true }); // Electron would insist on it
    renameSync(next, release);
  }
  use(commit);
  mkdirSync(path.dirname(unitFile), { recursive: true });
  writeFileSync(unitFile, unit(sandbox));
  run("systemctl", ["--user", "daemon-reload"]);
  link(path.join(current, "scripts/akashi.mjs"), path.join(homedir(), ".local/bin/akashi"));
  const skills = path.join(release, ".claude/skills");
  for (const name of existsSync(skills) ? readdirSync(skills) : [])
    link(path.join(current, ".claude/skills", name), path.join(homedir(), ".claude/skills", name));
  for (const old of made().filter((name) => name !== commit).slice(kept - 1))
    rmSync(path.join(releases, old), { recursive: true, force: true });
  console.log(`Akashi ${commit} is the stable one now.`);
  restart();
}

function rollback() {
  const before = made().filter((name) => name !== inUse())[0];
  if (!before) fail("There is no other release");
  use(before);
  console.log(`Akashi ${before} is the stable one now.`);
  restart();
}

// --- what to do ------------------------------------------------------------------

const [what, ...rest] = process.argv.slice(2);
switch (what) {
  case "ask": {
    if (!rest[0]) fail(help);
    await ask(rest[0] === "-" ? readFileSync(0, "utf8") : rest[0], rest[1]);
    break;
  }
  case "schema": console.log(await send("GET", "/schema")); break;
  case "status":
    console.log(`${service}: ${active() ? "running" : "not running"}, release ${inUse() ?? "none"}`);
    await ask("{status {home event at complete progress {what done total} live things links folders sources {name state detail}}}");
    break;
  case "open": open(); break;
  case "hook": await hook(rest[0]); break;
  case "walk": await walk(rest[0], rest[1]); break;
  case "hooks": hooks(rest[0], rest[1]); break;
  case "follow": await send("GET", "/schema"); open(`--follow=${rest[0] ?? "all"}`); break;
  case "read": await openDocument(rest[0]); break;
  case "install": install(rest[0]); break;
  case "rollback": rollback(); break;
  default: console.log(help); if (what && !["help", "--help", "-h"].includes(what)) process.exitCode = 1;
}
