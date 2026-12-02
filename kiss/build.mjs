import { execFileSync } from "node:child_process";
import { cp, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { existsSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseEnv } from "node:util";
import { createKissPatcher } from "./patches.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const repository = "https://github.com/fishjar/kiss-translator.git";
const source = resolve(process.env.KISS_SOURCE || join(here, "../app/build/kiss-source"));
const output = join(here, "../app/build/generated/kissAssets/kiss");
const baseline = "v2.2.7";
const latest = process.argv.includes("--latest");
const tag = latest
  ? (await (await fetch("https://api.github.com/repos/fishjar/kiss-translator/releases/latest")).json()).tag_name
  : baseline;
if (!/^v\d+\.\d+\.\d+$/.test(tag)) throw new Error("Invalid upstream release tag");

const run = (command, args, cwd = source) =>
  execFileSync(command, args, { cwd, stdio: "inherit" });
if (!process.env.KISS_SOURCE) {
  await mkdir(dirname(source), { recursive: true });
  if (!existsSync(source)) run("git", ["clone", "--no-checkout", "--filter=blob:none", repository, source], here);
  run("git", ["fetch", "--depth=1", "origin", `refs/tags/${tag}`]);
  run("git", ["switch", "--detach", "FETCH_HEAD"]);
  const install = "npx --yes --package=pnpm@9.14.4 -- pnpm install --frozen-lockfile";
  if (process.platform === "win32") run("cmd.exe", ["/d", "/c", install]);
  else run("sh", ["-c", install]);
}

const fromSource = createRequire(join(source, "package.json"));
const { build } = createRequire(fromSource.resolve("vite/package.json"))("esbuild");
const env = parseEnv(await readFile(join(source, ".env"), "utf8"));
if (!process.env.KISS_SOURCE && `v${env.REACT_APP_VERSION}` !== tag) {
  throw new Error(`Expected KISS Translator ${tag}`);
}
env.REACT_APP_CLIENT = "android";
const define = { "process.env": "{}", "process.env.NODE_ENV": '"production"', "process.env.PUBLIC_URL": '""' };
for (const [key, value] of Object.entries(env)) {
  if (key.startsWith("REACT_APP_")) {
    define[`process.env.${key}`] = JSON.stringify(value.replace(/\$([A-Z_]+)/g, (_, name) => env[name] || ""));
  }
}

const patches = createKissPatcher(source);
const appliedPatches = new Set();

await rm(output, { recursive: true, force: true });
await mkdir(output, { recursive: true });
const adapter = {
  name: "android-host",
  setup(builder) {
    builder.onResolve({ filter: /^kiss-source\// }, ({ path }) =>
      ({ path: join(source, "src", path.slice("kiss-source/".length)) }));
    builder.onResolve({ filter: /^webextension-polyfill$/ }, () =>
      ({ path: join(here, "browser.js") }));
    builder.onResolve({ filter: /\/runtimeManager(?:\.ts)?$/ }, ({ path, resolveDir }) => {
      if (resolve(resolveDir, path.replace(/\.ts$/, "")) === join(source, "src/localAi/runtime/runtimeManager")) {
        return { path: join(source, "src/localAi/runtime/runtimeManager.webpack.js") };
      }
    });
    for (const patch of patches) {
      builder.onLoad({ filter: patch.filter }, async ({ path }) => {
        const contents = await readFile(path, "utf8");
        const transformed = patch.apply(contents);
        appliedPatches.add(patch.name);
        return { contents: transformed, loader: patch.loader };
      });
    }
  },
};

await build({
  absWorkingDir: source,
  entryPoints: { shell: join(here, "shell.js") },
  outdir: output,
  bundle: true,
  splitting: true,
  jsx: "automatic",
  format: "esm",
  minify: true,
  target: "chrome108",
  loader: { ".js": "jsx" },
  define,
  plugins: [adapter],
});

const missingPatches = patches.filter((patch) => !appliedPatches.has(patch.name)).map((patch) => patch.name);
if (missingPatches.length) {
  throw new Error(`[android-host] Unapplied upstream patch(es): ${missingPatches.join(", ")}`);
}

for (const entry of ["api", "images", "favicon.ico"]) {
  await cp(join(source, "public", entry), join(output, entry), { recursive: true });
}
if (existsSync(join(source, "public/icons-license.txt"))) {
  await cp(join(source, "public/icons-license.txt"), join(output, "icons-license.txt"));
}
run(process.execPath, ["src/scripts/local-ai-cache.mjs"]);
await cp(join(source, ".local-ai-build/local-ai"), join(output, "local-ai"), { recursive: true });
await cp(join(source, ".local-ai-build/offscreen.js"), join(output, "offscreen.js"));
await writeFile(join(output, "offscreen.html"), '<!doctype html><script type="module" src="/offscreen.js"></script>');
await cp(join(source, "LICENSE"), join(output, "LICENSE"));
await cp(join(here, "player.css"), join(output, "player.css"));
const page = (body, style = "") => `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>KISS Translator</title>${style}<script type="module" src="/shell.js"></script></head><body>${body}</body></html>`;
await writeFile(join(output, "options.html"), page('<div id="root"></div>'));
await writeFile(join(output, "watch.html"), page(
  '<div id="movie_player" class="html5-video-player"><div class="video-wrapper"><video></video></div><div class="ytp-right-controls"></div><button class="ytp-subtitles-button" aria-pressed="false" hidden></button></div><div id="secondary-inner"></div>',
  '<link rel="stylesheet" href="/player.css">',
));
await writeFile(join(output, "version.txt"), `v${env.REACT_APP_VERSION}`);
console.log(`Built KISS Translator v${env.REACT_APP_VERSION} for Android (${appliedPatches.size}/${patches.length} AST patches verified)`);
