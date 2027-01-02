// Compiles the trials, says nothing of that unless it fails, and runs them with these arguments.
import { spawnSync } from "node:child_process";

const made = spawnSync("npx", ["shadow-cljs", "compile", "olympiad", "--config-merge", "{:compiler-options {:warnings-as-errors true}}"], { encoding: "utf8" });
if (made.status !== 0) {
  console.error(made.stdout + made.stderr);
  process.exit(2);
}
const ran = spawnSync(process.execPath, ["--disable-warning=ExperimentalWarning", "out/olympiad.js", ...process.argv.slice(2)], { stdio: "inherit" });
process.exit(ran.status ?? 1);
