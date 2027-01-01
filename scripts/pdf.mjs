// Copies what draws PDFs to where pages can load it: it is made of modules and a worker
// that the compiler can't take in.
import { cpSync, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import { fileURLToPath } from "node:url";

const from = path.dirname(createRequire(import.meta.url).resolve("pdfjs-dist/package.json"));
const to = path.join(path.dirname(path.dirname(fileURLToPath(import.meta.url))), "app/public/pdf");
const { version } = JSON.parse(readFileSync(path.join(from, "package.json"), "utf8"));
const mark = path.join(to, "version");

if (!existsSync(mark) || readFileSync(mark, "utf8") !== version) {
  mkdirSync(to, { recursive: true });
  for (const file of ["LICENSE", "build/pdf.min.mjs", "build/pdf.worker.min.mjs"])
    cpSync(path.join(from, file), path.join(to, path.basename(file)));
  cpSync(path.join(from, "wasm"), path.join(to, "wasm"), { recursive: true });
  writeFileSync(mark, version);
}
