import test from "node:test";
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { createKissPatcher } from "./patches.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const sourceDir = resolve(process.env.KISS_SOURCE || join(here, "../app/build/kiss-source"));

test("AST patches apply cleanly, survive comment/formatting stripping, and fail fast on invalid input", {
  skip: !existsSync(join(sourceDir, "package.json"))
    ? `KISS Translator source not found at ${sourceDir} (set KISS_SOURCE or run build.mjs first)`
    : false,
}, async () => {
  const patches = createKissPatcher(sourceDir);
  assert.equal(patches.length, 9);

  for (const patch of patches) {
    const raw = await readFile(join(sourceDir, "src", patch.name), "utf8");
    const out = patch.apply(raw);
    assert.ok(out.length > 0, `${patch.name} produced empty output`);

    const stripped = raw.replace(/\{\/\*[\s\S]*?\*\/\}/g, "").replace(/^\s*\/\/.*$/gm, "");
    const strippedOut = patch.apply(stripped);
    assert.ok(strippedOut.length > 0, `${patch.name} failed after stripping comments`);

    assert.throws(
      () => patch.apply("export const unrelated = 1;"),
      /\[android-host\]/,
      `${patch.name} must fail fast when expected AST targets are missing`,
    );
  }

  const subtitleOut = patches
    .find((p) => p.name === "views/Options/Subtitle.js")
    .apply(await readFile(join(sourceDir, "src/views/Options/Subtitle.js"), "utf8"));
  for (const forbidden of [
    "youtube_asr_service",
    "is_skip_ad",
    "is_blur_translation",
    "subtitle_hover_lookup",
    "auto_fav_word",
    "rememberPosition",
    "settings_appearance_group",
  ]) {
    assert.ok(!subtitleOut.includes(`"${forbidden}"`), `Subtitle.js still contains ${forbidden}`);
  }
  assert.ok(subtitleOut.includes("video_summary_service"), "Subtitle.js must retain video_summary_service");

  const menusRaw = (await readFile(join(sourceDir, "src/subtitle/Menus.js"), "utf8"))
    .replace('name="blurTranslation"', 'disabled={false} name="blurTranslation"')
    .replace(/\{\/\*[\s\S]*?\*\/\}/g, "");
  const menusOut = patches.find((p) => p.name === "subtitle/Menus.js").apply(menusRaw);
  assert.ok(!menusOut.includes('name="blurTranslation"'));
  assert.ok(!menusOut.includes('name="skipAd"'));

  const bsmOut = patches
    .find((p) => p.name === "subtitle/BilingualSubtitleManager.js")
    .apply(await readFile(join(sourceDir, "src/subtitle/BilingualSubtitleManager.js"), "utf8"));
  for (const hook of ["syncCues", "upsertCue", "updateDisplaySetting", "clearCaptions", "nextBoundaryMs"]) {
    assert.ok(bsmOut.includes(hook), `BilingualSubtitleManager.js missing ${hook}`);
  }
});

test("browser.js lazily loads background, preserves context, buffers ports, and deduplicates optionsDirty", async () => {
  const store = new Map();
  const posted = [];
  globalThis.localStorage = {
    getItem: (k) => (store.has(k) ? store.get(k) : null),
    setItem: (k, v) => store.set(k, String(v)),
    removeItem: (k) => store.delete(k),
  };
  globalThis.location = {
    origin: "https://kiss-translator.android.invalid",
    href: "https://kiss-translator.android.invalid/options.html",
  };
  globalThis.window = { addEventListener: () => {} };
  globalThis.KissAndroid = { postMessage: (msg) => posted.push(JSON.parse(msg)) };
  globalThis.__KISS_CONTEXT__ = "options";

  const { default: browser, setBackgroundLoader } = await import(`./browser.js?test=${Date.now()}`);
  let bgLoads = 0;
  setBackgroundLoader(async () => {
    bgLoads++;
    globalThis.__KISS_CONTEXT__ = "background";
    browser.runtime.onMessage.addListener((msg) => ({ echo: msg }));
    browser.runtime.onConnect.addListener((port) => {
      port.onMessage.addListener((m) => port.postMessage({ pong: m }));
    });
  });

  await browser.storage.local.set({ sampleKey: 1 });
  await browser.storage.local.set({ sampleKey: 1 });
  assert.equal(posted.filter((m) => m.type === "optionsDirty").length, 1);
  assert.equal(bgLoads, 0);

  const port = browser.runtime.connect({ name: "unit-test" });
  const reply = new Promise((resolveReply) => port.onMessage.addListener(resolveReply));
  port.postMessage("ping");
  assert.deepEqual(await reply, { pong: "ping" });
  assert.equal(bgLoads, 1);
  assert.equal(globalThis.__KISS_CONTEXT__, "options");

  assert.deepEqual(await browser.runtime.sendMessage({ hello: "world" }), { echo: { hello: "world" } });
  assert.equal(bgLoads, 1);
});
