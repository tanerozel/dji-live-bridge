// Renders the animated phone layer (live stream with comments being typed) of the Product Hunt cut:
//   node live-layer.mjs <scene> <frames> <out.mov>   -> 1920x1080, 30 fps, transparent
// Draws ../../product-hunt/video-layer.html frame by frame in headless Chrome over the DevTools protocol.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';

const [scene, frames, out] = process.argv.slice(2);
const HERE = path.dirname(new URL(import.meta.url).pathname);
const PAGE = path.resolve(HERE, '../../product-hunt/video-layer.html');
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'live-layer-'));
const chrome = spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', ['--headless=new', '--hide-scrollbars', '--allow-file-access-from-files',
  `--user-data-dir=${profile}`, '--remote-debugging-port=0', '--window-size=1920,1080', '--force-device-scale-factor=1', `file://${PAGE}?scene=${scene}`], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
try {
  const portFile = path.join(profile, 'DevToolsActivePort');
  for (let i = 0; i < 100 && !fs.existsSync(portFile); i++) await sleep(100);
  const port = fs.readFileSync(portFile, 'utf8').split('\n')[0];
  let page;
  for (let i = 0; i < 50 && !page; i++) {
    page = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((t) => t.type === 'page' && t.url.includes('video-layer'));
    if (!page) await sleep(100);
  }
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0;
  const wait = new Map();
  ws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id) { wait.get(d.id)(d); wait.delete(d.id); } };
  const send = (method, params = {}) => new Promise((r, j) => { wait.set(++id, (d) => (d.error || d.result.exceptionDetails ? j(new Error(JSON.stringify(d.error ?? d.result.exceptionDetails))) : r(d.result))); ws.send(JSON.stringify({ id, method, params })); });
  const run = (expression) => send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }).then((r) => r.result.value);
  await send('Emulation.setDeviceMetricsOverride', { width: 1920, height: 1080, deviceScaleFactor: 1, mobile: false });
  await send('Emulation.setDefaultBackgroundColorOverride', { color: { r: 0, g: 0, b: 0, a: 0 } });
  for (let i = 0; i < 100 && !(await run('typeof window.draw')).startsWith('f'); i++) await sleep(100);
  await run('document.fonts.ready.then(()=>1)');
  fs.writeFileSync(`${out}.json`, JSON.stringify(await run('window.HOLES')));
  const ff = spawn('ffmpeg', ['-v', 'error', '-y', '-f', 'image2pipe', '-c:v', 'png', '-framerate', '30', '-i', '-', '-c:v', 'qtrle', out], { stdio: ['pipe', 'inherit', 'inherit'] });
  const closed = new Promise((r) => { ff.on('close', r); });
  for (let f = 0; f < +frames; f++) {
    await run(`draw(${f / 30}); Promise.all([...document.images].map(i=>i.decode().catch(()=>0))).then(()=>1)`);
    const { data } = await send('Page.captureScreenshot', { format: 'png', optimizeForSpeed: true });
    if (!ff.stdin.write(Buffer.from(data, 'base64'))) await new Promise((r) => { ff.stdin.once('drain', r); });
  }
  ff.stdin.end();
  if (await closed) throw new Error('ffmpeg failed');
  ws.close();
} finally {
  chrome.kill();
  await new Promise((r) => { chrome.once('exit', r); setTimeout(r, 3000); });
  fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5 });
}
