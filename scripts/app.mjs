// Builds the app into out/app for the trials of Olympiad that run all of it. It is as `npm run build`
// makes it, but for the source maps, and leaves alone what is in app/, which may be running.
import { spawn } from "node:child_process";
import { copyFileSync, cpSync, mkdirSync, rmSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import "./pdf.mjs";

const root = path.dirname(path.dirname(fileURLToPath(import.meta.url)));
const to = path.join(root, "out/app");
rmSync(to, { recursive: true, force: true });
mkdirSync(to, { recursive: true });
copyFileSync(path.join(root, "package.json"), path.join(to, "package.json"));
cpSync(path.join(root, "app"), path.join(to, "app"), {
  recursive: true,
  filter: (file) => !/^(main\.js|rebuild\.js|cljs-runtime|public\/js)/.test(path.relative(path.join(root, "app"), file)),
});

const build = (names, where) =>
  new Promise((resolve, reject) =>
    spawn("npx", ["shadow-cljs", "release", ...names, "--config-merge", `{${where} :compiler-options {:source-map true}}`], { cwd: root, stdio: "inherit" })
      .on("exit", (code) => (code === 0 ? resolve() : reject(new Error(`${names} can't be built`)))));

await Promise.all([
  build(["main"], ':output-to "out/app/app/main.js"'),
  build(["rebuild"], ':output-to "out/app/app/rebuild.js"'),
  build(["renderer"], ':output-dir "out/app/app/public/js"'),
]);
