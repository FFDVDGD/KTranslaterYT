import browser, { setBackgroundLoader } from "./browser.js";

const android = globalThis.KissAndroid;
const send = (type, data) => android?.postMessage(JSON.stringify({ type, ...data }));
const nativeFetch = window.fetch.bind(window);
const requests = new Map();
let nextRequest = 0;

if (android) {
  // The extension normally fetches from its privileged background context.
  // Retain streaming and cancellation when that context is hosted in WebView.
  android.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    const handle = requests.get(message.id);
    if (message.type === "player") globalThis.kissPlayer?.receive(message);
    else handle?.(message);
  };
  window.fetch = (input, init) => {
    const url = new URL(input instanceof Request ? input.url : input, location.href);
    if (url.protocol !== "https:" || url.origin === location.origin) return nativeFetch(input, init);
    return fetchRemote(new Request(input, init));
  };
}

async function fetchRemote(request) {
  if (request.signal.aborted) throw request.signal.reason;
  const body = request.body ? bytesToBase64(new Uint8Array(await request.arrayBuffer())) : null;
  if (request.signal.aborted) throw request.signal.reason;
  return new Promise((resolve, reject) => {
    const id = ++nextRequest;
    let stream;
    const finish = () => {
      requests.delete(id);
      request.signal.removeEventListener("abort", abort);
    };
    const abort = () => {
      send("cancelFetch", { id });
      finish();
      if (stream) stream.error(request.signal.reason);
      else reject(request.signal.reason);
    };
    request.signal.addEventListener("abort", abort, { once: true });
    requests.set(id, (message) => {
      switch (message.type) {
        case "headers": {
          const { status, statusText, headers } = message;
          const noBody = request.method === "HEAD" || [204, 205, 304].includes(status);
          const data = noBody ? null : new ReadableStream({
            start(controller) { stream = controller; },
            cancel() { send("cancelFetch", { id }); finish(); },
          });
          resolve(new Response(data, { status, statusText, headers }));
          break;
        }
        case "chunk":
          stream?.enqueue(Uint8Array.from(atob(message.data), (c) => c.charCodeAt(0)));
          break;
        case "done":
          finish();
          stream?.close();
          break;
        case "error": {
          finish();
          const error = new TypeError(message.message);
          if (stream) stream.error(error);
          else reject(error);
          break;
        }
      }
    });
    send("fetch", { id, url: request.url, method: request.method, headers: [...request.headers], body });
  });
}

function bytesToBase64(bytes) {
  let data = "";
  for (let offset = 0; offset < bytes.length; offset += 8192) {
    data += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
  }
  return btoa(data);
}

globalThis.chrome = browser;
// Defer loading background handlers until an RPC or port actually needs them so
// opening Options or hiding subtitles avoids duplicate background startup cost.
setBackgroundLoader(() => import("kiss-source/background.js"));

if (document.querySelector("#root")) {
  globalThis.__KISS_CONTEXT__ = "options";
  await import("kiss-source/options.js");
} else {
  const [
    { getSettingWithDefault, runDataMigration },
    { runSubtitle },
    { availableApiForScene },
    { DEFAULT_SUBTITLE_SETTING },
    { loadTerminologySnapshot },
    { terminologyWarningHandler },
  ] = await Promise.all([
    import("kiss-source/libs/storage.js"),
    import("kiss-source/subtitle/subtitle.js"),
    import("kiss-source/config/serviceSelection.js"),
    import("kiss-source/config/setting.js"),
    import("kiss-source/libs/terminologyStorage.js"),
    import("kiss-source/libs/terminologyWarning.js"),
  ]);

  const video = document.querySelector("video");
  const cc = document.querySelector(".ytp-subtitles-button");
  const player = document.querySelector("#movie_player");
  const protocol = "kiss-youtube-captions-v1";
  let state = { positionMs: 0, durationMs: 0, speed: 1, paused: true, buffering: false, ad: false, ended: false };
  let clockAnchorMs = 0;
  let clockAnchorAt = performance.now();
  let nextCueBoundaryMs = null;
  let tickTimer = null;
  let activeProvider = null;
  let lastCaptionSignature = "";
  let sentCueCache = new Map();
  let pendingCueBatch = new Map();
  let pendingCueTimer = null;
  let lastDisplaySettingKey = "";
  let captionUrl, captionTrack, captionResponse;
  let metadataRequest, metadataAbort;

  const isClockAdvancing = () =>
    !state.paused && !state.buffering && !state.ended && !!state.videoId;

  function currentPositionMs() {
    let pos = clockAnchorMs;
    if (isClockAdvancing()) {
      pos += (performance.now() - clockAnchorAt) * (state.speed || 1);
    }
    if (state.durationMs > 0) pos = Math.min(pos, state.durationMs);
    return Math.max(0, pos);
  }

  function clearTick() {
    if (tickTimer !== null) {
      clearTimeout(tickTimer);
      tickTimer = null;
    }
  }

  function scheduleTick() {
    clearTick();
    if (!isClockAdvancing()) return;
    const nowMs = currentPositionMs();
    const speed = Math.max(0.25, state.speed || 1);
    let delayMs;
    if (nextCueBoundaryMs != null && nextCueBoundaryMs > nowMs) {
      delayMs = Math.min(5000, Math.max(16, Math.ceil((nextCueBoundaryMs - nowMs) / speed) + 12));
    } else if (nextCueBoundaryMs != null && nextCueBoundaryMs <= nowMs) {
      delayMs = 16;
    } else {
      delayMs = 1000;
    }
    tickTimer = setTimeout(() => {
      tickTimer = null;
      if (!isClockAdvancing()) return;
      video.dispatchEvent(new Event("timeupdate"));
      scheduleTick();
    }, delayMs);
  }

  async function syncOptions() {
    await runDataMigration();
    const setting = await getSettingWithDefault();
    const subtitleSetting = setting.subtitleSetting || DEFAULT_SUBTITLE_SETTING;
    if (!subtitleSetting.enabled) {
      activeProvider?.destroy();
      activeProvider = null;
      window.kissPlayer.clearCaptions();
      refreshInteractiveAreas();
      return;
    }
    if (!activeProvider) {
      await runSubtitle({ href: "https://www.youtube.com", setting });
      if (state.videoId) {
        window.dispatchEvent(new Event("yt-navigate-finish"));
      }
      refreshInteractiveAreas();
      return;
    }
    const transApis = setting.transApis || [];
    const apiSetting = availableApiForScene(subtitleSetting, transApis, "translate");
    if (!apiSetting) {
      activeProvider.destroy();
      activeProvider = null;
      window.kissPlayer.clearCaptions();
      refreshInteractiveAreas();
      return;
    }
    const segmentationApi = transApis.find((api) => api.apiSlug === subtitleSetting.segSlug);
    const sources = [subtitleSetting, apiSetting, segmentationApi].filter(Boolean);
    const terminologyTables = sources.some((src) => src.termsList?.length)
      ? await loadTerminologySnapshot(sources)
      : [];
    activeProvider.applyOptions({
      terminologyTables,
      onTerminologyWarning: terminologyWarningHandler(setting.uiLang),
      ...subtitleSetting,
      apiSlug: apiSetting.apiSlug,
      apiSetting,
      transApis,
      prompts: setting.prompts,
      uiLang: setting.uiLang,
      translateVariants: setting.translateVariants ?? true,
      parseLatex: setting.parseLatex ?? false,
    });
    refreshInteractiveAreas();
  }

  // Only AI context and an explicitly configured summary need the public watch page.
  // Never load its HTML into the WebView or forward the user's YouTube cookies.
  function metadata(videoId) {
    if (videoId !== state.videoId || !/^[\w-]{11}$/.test(videoId || "")) return Promise.resolve({});
    if (metadataRequest) return metadataRequest;
    const abort = metadataAbort = new AbortController();
    const timer = setTimeout(() => abort.abort(), 5000);
    metadataRequest = (async () => {
      const response = await fetch(`https://www.youtube.com/watch?v=${videoId}`, { signal: abort.signal, credentials: "omit" });
      if (!response.ok) return {};
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let html = "", offset = -1;
      try {
        while (html.length < 4 * 1024 * 1024) {
          const { done, value } = await reader.read();
          if (done) break;
          const previous = html.length;
          html += decoder.decode(value, { stream: true });
          if (offset < 0) offset = html.indexOf("ytInitialPlayerResponse = ", Math.max(0, previous - 32));
          if (offset < 0) continue;
          const end = html.indexOf("</script>", Math.max(offset, previous - 9));
          if (end < 0) continue;
          const json = html.slice(offset + "ytInitialPlayerResponse = ".length, end).trim().replace(/;$/, "");
          const details = JSON.parse(json).videoDetails;
          if (!abort.signal.aborted && details?.videoId === videoId) {
            return { title: details.title || "", description: details.shortDescription || "" };
          }
          break;
        }
      } finally { await reader.cancel(); }
      return {};
    })().catch(() => ({})).finally(() => clearTimeout(timer));
    return metadataRequest;
  }

  Object.defineProperties(video, {
    currentTime: {
      get: () => currentPositionMs() / 1000,
      set: (time) => send("seek", { timeMs: Math.round(time * 1000) }),
    },
    paused: { get: () => state.paused ?? true },
    duration: { get: () => (state.durationMs || 0) / 1000 },
    readyState: { get: () => state.videoId ? 4 : 0 },
    playbackRate: { get: () => state.speed || 1 },
    ended: { get: () => !!state.ended },
  });
  video.play = async () => send("play");
  video.pause = () => send("pause");
  cc.onclick = () => send("captions");

  const post = (message) => window.postMessage({ protocol, ...message }, location.origin);
  window.addEventListener("message", ({ source, origin, data }) => {
    if (source !== window || origin !== location.origin || data?.protocol !== protocol || data.type !== "request") return;
    if (!["snapshot", "metadata", "refresh", "fetch"].includes(data.action)) return;
    const current = data.videoId === state.videoId;
    const hasCaptions = current && !!captionTrack;
    const result = data.action === "fetch"
      ? { status: hasCaptions ? 200 : 404, body: hasCaptions ? captionResponse : "" }
      : {
          videoId: data.videoId, ready: hasCaptions,
          isAd: !!state.ad, paused: video.paused,
          captionTracks: hasCaptions ? [captionTrack] : [],
          captures: hasCaptions && !data.lightweight ? [{ url: captionUrl, response: captionResponse }] : [],
          title: state.title, fullDescription: state.description,
        };
    if (!hasCaptions && (data.action === "refresh" || data.action === "snapshot") && current && state.cc === false) {
      // Loading native caption cues is the Android counterpart of the web CC bootstrap.
      send("ensureCaptions");
    }
    post({ type: "response", videoId: data.videoId, requestId: data.requestId, result });
  });

  let hitBoxes = "", controlsAvailable;
  let scheduled = false;
  function refreshInteractiveAreas() {
    if (scheduled) return;
    scheduled = true;
    requestAnimationFrame(() => {
      scheduled = false;
      const selectors = ".kiss-subtitle-button, #kiss-subtitle-menus [role=dialog], #kiss-youtube-subtitle-list-container";
      const regions = [...document.querySelectorAll(selectors)].flatMap((node) => {
        if (getComputedStyle(node).visibility === "hidden") return [];
        const { left, top, right, bottom, width, height } = node.getBoundingClientRect();
        return width && height ? [[left, top, right, bottom]] : [];
      });
      const next = JSON.stringify(regions);
      if (next !== hitBoxes) {
        hitBoxes = next;
        send("regions", { regions, scale: devicePixelRatio });
      }
      const available = !!player.querySelector(".kiss-subtitle-button");
      if (available !== controlsAvailable) {
        controlsAvailable = available;
        send("controls", { available });
      }
    });
  }
  new MutationObserver(refreshInteractiveAreas).observe(document.body, { childList: true, subtree: true, attributes: true });
  window.addEventListener("resize", refreshInteractiveAreas);

  function resetCueBatch() {
    if (pendingCueTimer !== null) {
      clearTimeout(pendingCueTimer);
      pendingCueTimer = null;
    }
    pendingCueBatch.clear();
    sentCueCache.clear();
    lastCaptionSignature = "";
  }

  function flushCueBatch(setting) {
    pendingCueTimer = null;
    if (!pendingCueBatch.size || !state.videoId) return;
    const items = [...pendingCueBatch.values()];
    pendingCueBatch.clear();
    send("cues", {
      videoId: state.videoId,
      track: state.track || "",
      ...(setting ? { isBilingual: !!setting.isBilingual, displayOrder: setting.displayOrder || "original-first" } : {}),
      items,
    });
  }

  function enqueueTranslatedCue(subtitle, setting) {
    const translated = subtitle?.translation?.trim();
    if (!translated || translated === "[Translation failed]" || !subtitle.text) return;
    const key = `${subtitle.start}:${subtitle.end}`;
    const value = `${subtitle.text}\u0000${translated}`;
    if (sentCueCache.get(key) === value) return;
    sentCueCache.set(key, value);
    pendingCueBatch.set(key, {
      start: subtitle.start,
      end: subtitle.end,
      source: subtitle.text,
      translation: translated,
    });
    if (pendingCueTimer === null) {
      pendingCueTimer = setTimeout(() => flushCueBatch(setting), 24);
    }
  }

  window.kissPlayer = {
    metadata,
    bindProvider(provider) {
      activeProvider = provider;
    },
    syncCues(subtitles, setting) {
      if (!Array.isArray(subtitles) || !subtitles.length) return;
      this.updateDisplaySetting(setting);
      for (const subtitle of subtitles) enqueueTranslatedCue(subtitle, setting);
    },
    upsertCue(subtitle, setting) {
      if (!subtitle) return;
      this.updateDisplaySetting(setting);
      enqueueTranslatedCue(subtitle, setting);
    },
    updateDisplaySetting(setting) {
      if (!setting) return;
      const isBilingual = !!setting.isBilingual;
      const displayOrder = setting.displayOrder || "original-first";
      const key = `${isBilingual}:${displayOrder}`;
      if (key === lastDisplaySettingKey) return;
      lastDisplaySettingKey = key;
      send("displaySetting", { isBilingual, displayOrder });
    },
    clearCaptions() {
      resetCueBatch();
      nextCueBoundaryMs = null;
      send("clearCaptions", { videoId: state.videoId || "", track: state.track || "" });
    },
    showCaption(subtitle, setting, nextBoundaryMs = null) {
      nextCueBoundaryMs = typeof nextBoundaryMs === "number" && Number.isFinite(nextBoundaryMs)
        ? nextBoundaryMs
        : null;
      scheduleTick();

      if (setting) this.updateDisplaySetting(setting);
      if (subtitle) enqueueTranslatedCue(subtitle, setting);

      const { videoId, track } = state;
      const translated = subtitle?.translation?.trim();
      let cue = null;
      if (translated && translated !== "[Translation failed]" && setting) {
        const { start, end, text } = subtitle;
        cue = { start, end, source: text, translation: translated };
      }
      const signature = JSON.stringify([videoId || "", track || "", cue]);
      if (signature === lastCaptionSignature) return;
      lastCaptionSignature = signature;
      send("caption", { videoId, track: track || "", cue });
    },
    receive(update) {
      if (update.syncOptions) {
        void syncOptions();
        return;
      }
      const navigated = update.videoId !== undefined && update.videoId !== state.videoId;
      const trackChanged = update.track !== undefined && update.track !== state.track;
      const prevPos = currentPositionMs();
      const wasPaused = video.paused;
      const wasEnded = video.ended;
      const wasAdvancing = isClockAdvancing();
      const prevSpeed = state.speed || 1;

      if (navigated || trackChanged) {
        captionUrl = captionTrack = captionResponse = null;
        nextCueBoundaryMs = null;
        resetCueBatch();
        clearTick();
        window.dispatchEvent(new Event("yt-navigate-start"));
      }
      state = { ...state, ...update };
      if (update.positionMs !== undefined) {
        clockAnchorMs = Math.max(0, update.positionMs);
        clockAnchorAt = performance.now();
      } else if (
        wasAdvancing !== isClockAdvancing() ||
        prevSpeed !== (state.speed || 1)
      ) {
        clockAnchorMs = prevPos;
        clockAnchorAt = performance.now();
      }
      if (navigated) {
        metadataAbort?.abort();
        metadataRequest = undefined;
        document.title = update.title || "";
        const url = !state.videoId ? "/watch" : state.shorts ? `/shorts/${state.videoId}` : `/watch?v=${encodeURIComponent(state.videoId)}`;
        player.id = state.shorts ? "shorts-player" : "movie_player";
        history.replaceState(null, "", url);
      } else if (update.title !== undefined) {
        document.title = update.title || "";
      }
      if (update.playerHeight) document.body.style.setProperty("--player-height", `${update.playerHeight}px`);
      if (update.controlsRight !== undefined) player.style.setProperty("--controls-right", `${update.controlsRight}px`);
      if (update.controlsTop !== undefined) player.style.setProperty("--controls-top", `${update.controlsTop}px`);
      if (update.controlsBottom !== undefined) player.style.setProperty("--controls-bottom", `${update.controlsBottom}px`);
      if (update.nativeControls !== undefined) player.toggleAttribute("data-native-controls", update.nativeControls);
      if (update.cc !== undefined && cc.getAttribute("aria-pressed") !== String(update.cc)) {
        if (update.cc === false && !navigated) cc.dispatchEvent(new Event("pointerdown"));
        cc.setAttribute("aria-pressed", String(update.cc));
      }
      if (update.cues?.length && state.videoId) {
        const lang = state.language || "und";
        const kind = state.asr ? "asr" : "";
        const query = new URLSearchParams({ v: state.videoId, lang, ...(kind && { kind }) });
        captionUrl = `https://www.youtube.com/api/timedtext?${query}`;
        captionTrack = { baseUrl: captionUrl, languageCode: lang, kind, vssId: state.track, name: { simpleText: state.trackName || lang } };
        captionResponse = JSON.stringify({ events: update.cues });
        post({ type: "capture", url: captionUrl, videoId: state.videoId, response: captionResponse });
      }
      if (navigated || trackChanged) window.dispatchEvent(new Event("yt-navigate-finish"));
      if (update.seeked) {
        video.dispatchEvent(new Event("seeked"));
        video.dispatchEvent(new Event("timeupdate"));
      } else if (update.positionMs !== undefined) {
        video.dispatchEvent(new Event("timeupdate"));
      }
      if (wasPaused !== video.paused) video.dispatchEvent(new Event(video.paused ? "pause" : "play"));
      if (!wasEnded && video.ended) video.dispatchEvent(new Event("ended"));
      if (update.toggleMenu) player.querySelector(".kiss-subtitle-button")?.click();
      if (isClockAdvancing()) scheduleTick(); else clearTick();
      if (
        navigated ||
        trackChanged ||
        update.toggleMenu ||
        update.playerHeight !== undefined ||
        update.controlsTop !== undefined ||
        update.controlsBottom !== undefined ||
        update.controlsRight !== undefined ||
        update.nativeControls !== undefined
      ) {
        refreshInteractiveAreas();
      }
    },
  };
  globalThis.__KISS_CONTEXT__ = "content";
  await runDataMigration();
  const setting = await getSettingWithDefault();
  await runSubtitle({ href: "https://www.youtube.com", setting });
  send("ready");
}
