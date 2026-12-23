// Takes the website's desktop screenshots (docs/img/{go-live,virtual-camera,advanced}.png) and
// makes docs/img/icon.png. The screenshots are the app's own interface (src/), opened in headless
// Chrome with sample data in place of the Rust side, so no drone, stream key or account is needed.
//
// Run: node scripts/build-site-desktop-shots.mjs   (needs npm install, Google Chrome and cwebp: brew install webp)
// Then put the sizes it prints into IMAGES in the site generator and run npm run check:site.
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawn, execFileSync } from "node:child_process";
import { createServer } from "vite";

const ROOT = path.resolve(path.dirname(new URL(import.meta.url).pathname), "..");
const OUT = path.join(ROOT, "docs/img");
const CHROME = process.env.CHROME || "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
const picture = `data:image/jpeg;base64,${fs.readFileSync(path.join(ROOT, "marketing/product-hunt/frames/wide.jpg")).toString("base64")}`;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const destination = (id, name, kind, server) => ({ id, name, kind, server, enabled: true, state: null, lastError: null, outboundBytes: 0 });
const snapshot = {
  workflow: "DroneConnected",
  interfaces: [{ name: "en0", ipv4: "192.168.1.100", isDefaultRoute: true, recommended: true }],
  selectedInterface: "en0",
  lanIpv4: "192.168.1.100",
  rtmpUrl: "rtmp://192.168.1.100:1935/drone",
  ipChangeWarning: false,
  mediaMtx: "Ready",
  publisherPresent: true,
  publisherSinceUnixMs: null,
  metadata: { resolution: "1280x720", fps: 30, videoCodec: "H264", audioCodec: "AAC", videoBitrateBps: null, audioBitrateBps: null, bitrateCalculatedBps: 5100000, receivedBytes: 42700000, uptimeSeconds: 67 },
  preview: { directWhepUrl: "http://127.0.0.1:8889/drone/whep", fallbackWhepUrl: "", mode: "Direct", status: "Ready", reasonKey: null, reason: null },
  obs: { installed: true, running: false, connected: false, obsVersion: null, websocketVersion: null, availableRequests: [], sceneReady: false, virtualCameraActive: null, streamActive: null, recordingActive: null, recordingPaused: null, lastRecordingPath: null, lastError: null },
  production: {
    engine: "NativeFfmpeg", prepared: false, active: false, pathStatus: "Unavailable", encoder: null, selectedMicrophone: null, forwardState: null, forwardError: null, outboundBytes: 0,
    destinations: [
      destination("1", "Instagram", "Instagram", "rtmps://edgetee-upload-ist1-2.xx.fbcdn.net:443/rtmp/"),
      destination("2", "YouTube", "YouTube", "rtmps://a.rtmps.youtube.com:443/live2"),
    ],
    recordingActive: false, recordingPath: null, visionOverlay: false,
  },
  virtualCamera: { deviceName: "Stream My Drone Camera", bundled: true, appInstalled: true, status: "Ready", feedActive: false, width: 1080, height: 1920, fps: 30, detailKey: "camera.detail.enabled", detail: null },
  vision: {
    settings: { enabled: false, showBoxes: true, showCounter: true, confidenceThreshold: 0.35, inferenceRate: "Auto", modelId: "", profile: "Animals", classes: [] },
    status: "Off", detail: null, models: [], classes: [], download: null, backend: null, inferenceMs: null, inferenceFps: null, droppedFrames: 0,
    counts: { currentTotal: 0, currentByClass: [], uniqueTotal: 0, uniqueByClass: [] },
  },
  license: { status: "Pro", offered: false, displayKey: null, purchaseAvailable: false, portalAvailable: false, lastError: null },
  audioInputs: [{ name: "MacBook Pro Microphone", manufacturer: null, transport: null }],
  videoInputs: [],
  processes: [],
  lastError: null,
  updatedAtUnixMs: 0,
};

// Runs in the page before the app: answers its calls, and plays the still picture as the drone's video.
const mock = (state, image) => {
  localStorage.setItem("dji-live-bridge.language", "en");
  localStorage.setItem("dji-live-bridge.stream-settings", JSON.stringify({ microphone: "MacBook Pro Microphone" }));
  let id = 0;
  const answers = { get_snapshot: state, get_ffmpeg_capabilities: { ffmpegPath: "ffmpeg" }, "plugin:event|listen": 1 };
  window.__TAURI_INTERNALS__ = {
    metadata: { currentWindow: { label: "main" }, currentWebview: { label: "main", windowLabel: "main" } },
    transformCallback: () => ++id,
    invoke: async (command) => answers[command] ?? null,
  };
  window.__TAURI_EVENT_PLUGIN_INTERNALS__ = { unregisterListener: () => {} };
  const realFetch = window.fetch.bind(window);
  window.fetch = (url, options) => (String(url).includes("/whep") ? Promise.resolve(new Response("answer")) : realFetch(url, options));
  window.RTCPeerConnection = class extends EventTarget {
    iceGatheringState = "complete";
    localDescription = null;
    addTransceiver() {}
    async createOffer() { return { type: "offer", sdp: "offer" }; }
    async setLocalDescription(value) { this.localDescription = value; }
    async setRemoteDescription() {
      const still = new Image();
      still.src = image;
      await still.decode();
      const canvas = Object.assign(document.createElement("canvas"), { width: 1280, height: 720 });
      const scale = Math.max(1280 / still.width, 720 / still.height);
      const draw = () => canvas.getContext("2d").drawImage(still, (1280 - still.width * scale) / 2, (720 - still.height * scale) / 2, still.width * scale, still.height * scale);
      draw();
      setInterval(draw, 100);
      this.ontrack({ track: canvas.captureStream(10).getVideoTracks()[0] });
    }
    close() {}
  };
};

const server = await createServer({ root: ROOT, configFile: path.join(ROOT, "vite.config.ts"), logLevel: "error", server: { port: 1499 } });
await server.listen();
const profile = fs.mkdtempSync(path.join(os.tmpdir(), "site-shots-"));
const chrome = spawn(CHROME, ["--headless=new", "--hide-scrollbars", `--user-data-dir=${profile}`, "--remote-debugging-port=0", "about:blank"], { stdio: "ignore" });
try {
  const portFile = path.join(profile, "DevToolsActivePort");
  for (let i = 0; i < 100 && !fs.existsSync(portFile); i++) await sleep(100);
  const port = fs.readFileSync(portFile, "utf8").split("\n")[0];
  const page = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((target) => target.type === "page");
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });
  let id = 0;
  const waiting = new Map();
  ws.onmessage = (message) => { const data = JSON.parse(message.data); if (data.id) { waiting.get(data.id)(data); waiting.delete(data.id); } };
  const send = (method, params = {}) =>
    new Promise((resolve, reject) => {
      waiting.set(++id, (data) => (data.error || data.result.exceptionDetails ? reject(new Error(JSON.stringify(data.error ?? data.result.exceptionDetails))) : resolve(data.result)));
      ws.send(JSON.stringify({ id, method, params }));
    });
  const run = (expression) => send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }).then((result) => result.result.value);
  const size = (width, height, scale) => send("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: scale, mobile: false });
  const save = async (name, width, height, scale) => {
    await size(width, height, scale);
    await sleep(400);
    const { data } = await send("Page.captureScreenshot", { format: "png" });
    const file = Buffer.from(data, "base64");
    fs.writeFileSync(path.join(OUT, name), file);
    console.log(`${name}: ${file.readUInt32BE(16)} x ${file.readUInt32BE(20)}`);
  };

  await send("Page.enable");
  await send("Emulation.setEmulatedMedia", { features: [{ name: "prefers-color-scheme", value: "light" }] });
  await send("Page.addScriptToEvaluateOnNewDocument", { source: `if (location.protocol === "http:") (${mock})(${JSON.stringify(snapshot)}, ${JSON.stringify(picture)})` });
  const WIDTH = 1280;
  await size(WIDTH, 900, 1.25);
  await send("Page.navigate", { url: "http://127.0.0.1:1499/" });
  let ready = false;
  for (let i = 0; i < 150 && !ready; i++) {
    await sleep(100);
    ready = await run("!!document.querySelector('.tabs') && document.querySelector('video')?.videoWidth > 0");
  }
  if (!ready) throw new Error(`the app did not start: ${await run("document.body.innerText.slice(0, 300)")}`);
  // The HDMI capture card is untested on a real card, so the website does not show it yet.
  await run(`document.head.append(Object.assign(document.createElement("style"), { textContent: ".capture-card { display: none }" }))`);
  // Each screenshot ends with the last of these cards, not with the empty rest of the window.
  const shots = [["go-live.png", ".step-card"], ["virtual-camera.png", ".card"], ["advanced.png", ".card"]];
  for (const [index, [name, cards]] of shots.entries()) {
    await run(`document.querySelectorAll(".tabs button")[${index}].click()`);
    await sleep(400);
    const height = await run(`Math.ceil(Math.max(...[...document.querySelectorAll("${cards}")].map((card) => card.getBoundingClientRect().bottom + scrollY)) + 13)`);
    await save(name, WIDTH, height, 1.25);
    // The pages show this smaller copy.
    execFileSync("cwebp", ["-quiet", "-q", "86", "-m", "6", path.join(OUT, name), "-o", path.join(OUT, name.replace(".png", ".webp"))]);
    await size(WIDTH, 900, 1.25);
  }

  // The icon, with transparent corners.
  await send("Page.navigate", { url: "about:blank" });
  await sleep(300);
  await send("Emulation.setDefaultBackgroundColorOverride", { color: { r: 0, g: 0, b: 0, a: 0 } });
  // The drawing has a 6% margin; a browser tab is too small to waste it.
  const icon = fs
    .readFileSync(path.join(ROOT, "branding/streammydrone-app-icon.svg"), "utf8")
    .replace('viewBox="0 0 1024 1024"', 'viewBox="56 56 912 912"')
    .replace('width="1024" height="1024"', 'width="512" height="512" style="display:block"');
  await run(`document.body.style.margin = 0; document.body.innerHTML = ${JSON.stringify(icon)}; 1`);
  await save("icon.png", 512, 512, 1);
  ws.close();
} finally {
  chrome.kill();
  await new Promise((resolve) => { chrome.once("exit", resolve); setTimeout(resolve, 3000); });
  fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5 });
  await server.close();
}
