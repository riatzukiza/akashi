// The journal locks its files with a native module. That has builds for Node and some versions
// of Electron. For any other this makes one, which needs Python and a C++ compiler.
import { execFileSync } from "node:child_process";
import { createRequire } from "node:module";
import path from "node:path";

const require = createRequire(import.meta.url);
const folder = path.dirname(path.dirname(require.resolve("fs-ext-extra-prebuilt")));
const electron = require("electron"); // the path of its program
const version = require("electron/package.json").version;

const works = () => {
  try {
    execFileSync(electron, ["-e", "require(process.argv[1])", folder], {
      env: { ...process.env, ELECTRON_RUN_AS_NODE: "1" },
      stdio: "ignore",
    });
    return true;
  } catch {
    return false;
  }
};

if (!works()) {
  console.log(`Building the lock of the journal for Electron ${version}`);
  const gyp = process.env.npm_config_node_gyp; // npm brings its own, and says where it is
  if (!gyp) throw new Error("Run this with npm: npm run postinstall");
  execFileSync(process.execPath, [gyp, "rebuild", "--runtime=electron", `--target=${version}`,
    "--dist-url=https://electronjs.org/headers"], { cwd: folder, stdio: ["ignore", "ignore", "inherit"] });
  if (!works()) throw new Error("The lock of the journal doesn't work in Electron");
}
