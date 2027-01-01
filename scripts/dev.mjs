// One command for development: compiles on save, runs the app, and keeps it current.
//   views, styles, logic (both processes)  hot reloaded, nothing restarts
//   app/preload.js                         restarts the window
// Extra arguments go to Electron, for example: npm run dev -- --no-sandbox
import { spawn } from "node:child_process";
import { watch } from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import "./pdf.mjs";

const root = path.dirname(path.dirname(fileURLToPath(import.meta.url)));
const require = createRequire(import.meta.url);
const say = (text) => console.log(`\n[dev] ${text}`);

let app = null;
const apps = new Set(); // those that haven't ended yet
let stopping = false;

function launch() {
  const child = spawn(require("electron"), [root, ...process.argv.slice(2)], {
    stdio: ["ignore", "inherit", "inherit"],
    // Ctrl-C reaches the whole process group, and a second signal ends the app before it has saved
    detached: true,
    // a log of its own, so experiments never touch your real one
    env: { ...process.env, AKASHI_HOME: process.env.AKASHI_HOME ?? path.join(root, ".dev") },
  });
  app = child;
  apps.add(child);
  child.on("exit", (code, signal) => {
    apps.delete(child);
    leave();
    if (app !== child) return;
    app = null;
    if (stopping) return;
    say(signal || code
      ? `The app stopped (${signal ?? code}). If the sandbox is the reason, see the README. Press Enter to start it again.`
      : "Window closed. Press Enter to open it again, Ctrl-C to quit.");
  });
}

function restart(why) {
  if (stopping) return;
  say(why);
  if (!app) return launch();
  const old = app;
  // wait for the exit: only one instance may hold the log
  old.once("exit", launch);
  app = null;
  old.kill();
}

// stdin is a pipe we never close, or shadow-cljs would stop watching. detached gives it
// a process group, so that its JVM can be stopped along with it.
const compiler = spawn(path.join(root, "node_modules/.bin/shadow-cljs"), ["watch", "main", "rebuild", "renderer"], {
  cwd: root,
  stdio: "pipe",
  detached: true,
});
const built = new Set();
let started = false;
function onLine(line) {
  console.log(line);
  const build = line.match(/\[:(\w+)\] Build completed/)?.[1];
  if (build) built.add(build);
  if (!started && built.size === 3) {
    started = true;
    say("Starting the app. Save a file to see it change; press Enter to restart.");
    launch();
  }
}
// build messages can arrive on either stream
for (const input of [compiler.stdout, compiler.stderr]) createInterface({ input }).on("line", onLine);
let ended = null; // what to exit with, once the compiler is gone
compiler.on("exit", (code) => {
  if (!stopping) {
    say("The compiler stopped.");
    app?.kill();
  }
  ended = stopping ? 0 : (code ?? 1);
  stopping = true;
  leave();
});

// Only once the app is gone too: it saves the graph first, and the next one can't start before.
function leave() {
  if (ended !== null && apps.size === 0) process.exit(ended);
}

let pending;
watch(path.join(root, "app"), (_, file) => {
  if (file !== "preload.js" || !started) return;
  clearTimeout(pending);
  pending = setTimeout(() => restart("preload.js changed, restarting the app."), 150);
});

process.stdin.on("data", () => started && restart("Restarting the app."));

for (const signal of ["SIGINT", "SIGTERM", "SIGHUP"]) {
  process.on(signal, () => {
    if (stopping) return;
    stopping = true;
    say("Stopping, once the app has saved the graph.");
    app?.kill();
    process.kill(-compiler.pid);
  });
}
