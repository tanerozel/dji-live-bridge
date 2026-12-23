// Horizontal (1920x1080) YouTube tutorial: "drone live stream in 3 steps, phone only".
//   node marketing/promo-video/yatay/build.mjs tr
// Short Product Hunt cut (~40 s, reuses the 3-adim voice-over, 6 paragraphs):
//   node marketing/promo-video/yatay/build.mjs en ph
// In that cut the opening, "you're live" and end scenes show phones with the live stream and comments being typed
// (live-layer.mjs + marketing/product-hunt/video-layer.html).
// Needs: yatay/lang/<code>.json (texts, 9 VO paragraphs), out/yatay/<code>/vo.json + vo.mp3
// (ElevenLabs with-timestamps), out/3-adim/common/{music.mp3,icon.png,logos}, raw recordings in
// ~/Desktop/Stream Mydrone Video and the two DJI clips in ~/Downloads.
// Text layers are headless-Chrome PNGs (Homebrew ffmpeg has no drawtext).
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync, spawn } from 'node:child_process';

const HERE = path.dirname(new URL(import.meta.url).pathname);
const ROOT = path.resolve(HERE, '../../..');
const code = process.argv[2] || 'tr';
const L = JSON.parse(fs.readFileSync(path.join(HERE, 'lang', `${code}.json`), 'utf8'));
const PH = process.argv[3] === 'ph';
if (PH) Object.assign(L, L.ph);
const OUT = path.join(ROOT, 'marketing/promo-video/out/yatay');
const W = path.join(OUT, PH ? `${code}-ph` : code);
const VO_DIR = PH ? path.join(ROOT, 'marketing/promo-video/out/3-adim', code) : W;
const TMP = path.join(W, 'tmp');
fs.mkdirSync(TMP, { recursive: true });
const COMMON = path.join(ROOT, 'marketing/promo-video/out/3-adim/common');
const CHROME = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const FPS = 30;
const RTL = ['ar'].includes(code); // Arabic: text runs right to left inside the same layout
const VW = 1920, VH = 1080;

// ---------- sources ----------
const RAW = path.join(process.env.HOME, 'Desktop/Stream Mydrone Video');
const rcDir = path.join(RAW, fs.readdirSync(RAW).find((d) => d.startsWith('Kumanda')));
const SRC = {
  app: path.join(RAW, 'Mobil App', 'Screen_Recording_20261208_150805_Stream My Drone.mp4'),
  wifi: path.join(rcDir, 'screen-20261208-135956.mp4'),
  rtmp: path.join(rcDir, 'screen-20261208-140050.mp4'),
  fly: path.join(rcDir, 'screen-20261208-140809.mp4'),
  // 4K vertical DJI clips (no people); a 16:9 band is cut out of them
  forest: path.join(process.env.HOME, 'Downloads', 'DJI_20251108155503_0728_D.MP4'),
  road: path.join(process.env.HOME, 'Downloads', 'DJI_20251108151809_0715_D.MP4'),
};

// ---------- voice-over timing: one paragraph per section ----------
const NSEC = PH ? 6 : 9;
const vo = JSON.parse(fs.readFileSync(path.join(VO_DIR, 'vo.json'), 'utf8'));
const al = vo.alignment;
const chars = al.characters.join('');
const VO_OFFSET = 0.4;
const paras = [];
{
  let i = 0;
  for (const p of chars.split('\n\n')) {
    let a = i;
    while (a < i + p.length && !chars[a].trim()) a++;
    let b = i + p.length - 1;
    while (b > a && !chars[b].trim()) b--;
    paras.push({ s: al.character_start_times_seconds[a] + VO_OFFSET, e: al.character_end_times_seconds[b] + VO_OFFSET });
    i += p.length + 2;
  }
}
if (paras.length !== NSEC) throw new Error(`expected ${NSEC} VO paragraphs, got ${paras.length}`);
const bounds = [0];
for (let k = 1; k < NSEC; k++) bounds.push(paras[k].s - 0.15);
bounds.push(paras[NSEC - 1].e + 2.2);
const END = bounds[NSEC];
console.log('sections', bounds.map((x) => x.toFixed(2)).join(' '));

// ---------- shots ----------
// card: a recording shown as a rounded card on the right, panel on the left
// band: a 16:9 band of a vertical drone clip, full screen; phone: the drone clip inside a phone with the live UI
const FOREST_BAND = [0, 1150, 2160, 1215];
const ROAD_BAND = [0, 1250, 2160, 1215];
const FULL_SHOTS = [
  { sec: 0, mode: 'band', src: 'forest', ss: 1.0, dur: 13.0, crop: FOREST_BAND, layer: 'hook' },

  { sec: 1, mode: 'band', src: 'road', ss: 0.5, dur: 14.0, crop: ROAD_BAND, blur: true, layer: 'needs' },

  { sec: 2, src: 'app', ss: 1.5, dur: 3.3, crop: [0, 100, 1080, 1330], tag: 'phone', panel: [0, 0], ann: [{ ring: [180, 432, 115], t: [1.5, 2.3] }] },
  { sec: 2, src: 'app', ss: 6.0, dur: 2.4, crop: [0, 0, 1080, 1330], tag: 'phone', panel: [0, 1], ann: [{ ring: [200, 910, 95], t: [6.3, 8.4] }] },
  { sec: 2, src: 'app', ss: 12.0, dur: 1.3, crop: [0, 100, 1080, 1330], tag: 'phone', panel: [0, 1], ann: [{ box: [60, 300, 300, 390], t: [12.45, 13.3] }] },
  { sec: 2, src: 'app', ss: 13.3, dur: 3.5, crop: [0, 620, 1080, 960], tag: 'phone', panel: [0, 1], ann: [{ box: [65, 970, 1015, 1130], t: [13.5, 16.8] }] },
  { sec: 2, src: 'wifi', ss: 34.0, dur: 7.0, crop: [0, 0, 1280, 720], tag: 'rc', panel: [0, 2], ann: [{ box: [8, 200, 955, 328], t: [38.4, 41.0] }] },

  { sec: 3, src: 'wifi', ss: 43.6, dur: 2.8, crop: [0, 0, 1280, 720], tag: 'rc', panel: [1, 0], ann: [{ ring: [1216, 38, 60], t: [44.6, 46.4] }] },
  { sec: 3, src: 'wifi', ss: 46.45, dur: 1.1, crop: [160, 140, 960, 540], tag: 'rc', panel: [1, 0], ann: [{ box: [168, 182, 1112, 244], t: [46.5, 47.55] }] },
  { sec: 3, src: 'rtmp', ss: 0.0, dur: 1.2, crop: [80, 0, 960, 540], tag: 'rc', panel: [1, 1], ann: [{ ring: [272, 185, 85], t: [0, 1.2] }] },
  { sec: 3, src: 'app', ss: 13.3, dur: 3.0, crop: [0, 620, 1080, 960], tag: 'phone', panel: [1, 2], ann: [{ box: [65, 970, 1015, 1130], t: [13.4, 16.3] }] },
  { sec: 3, src: 'fly', ss: 0.0, dur: 1.6, still: true, crop: [160, 0, 1120, 630], tag: 'rc', panel: [1, 2], ann: [{ box: [705, 96, 1260, 162], t: [0, 1.6] }] },
  { sec: 3, src: 'fly', ss: 0.0, dur: 1.6, still: true, crop: [160, 0, 1120, 630], tag: 'rc', panel: [1, 2], ann: [{ box: [705, 182, 1260, 247], t: [0, 1.6] }] },
  { sec: 3, src: 'fly', ss: 0.0, dur: 2.6, crop: [160, 0, 1120, 630], tag: 'rc', panel: [1, 3], ann: [{ box: [560, 500, 880, 566], t: [1.4, 2.6] }] },
  { sec: 3, src: 'fly', ss: 2.6, dur: 3.6, crop: [0, 0, 1280, 720], tag: 'rc', panel: [1, 3] },

  { sec: 4, src: 'app', ss: 140.3, dur: 2.6, crop: [0, 0, 1080, 1330], tag: 'phone', chip: true, panel: [2, 0], ann: [{ box: [580, 115, 1050, 300], t: [140.6, 142.9] }] },
  { sec: 4, src: 'app', ss: 146.0, dur: 2.9, crop: [0, 1010, 1080, 1330], tag: 'phone', panel: [2, 1],
    ann: [{ ring: [180, 2000, 95], t: [146.0, 147.35] }, { box: [35, 2116, 675, 2270], t: [147.35, 148.9] }] },
  { sec: 4, src: 'app', ss: 150.4, dur: 3.0, crop: [0, 0, 1080, 1330], tag: 'phone', panel: [2, 1], ann: [{ box: [110, 1060, 970, 1260], t: [150.6, 153.4] }] },
  { sec: 4, src: 'app', ss: 155.0, dur: 2.6, crop: [0, 500, 1080, 1330], tag: 'phone', panel: [2, 2] },
  { sec: 4, src: 'app', ss: 162.0, dur: 2.4, crop: [0, 0, 1080, 1330], tag: 'phone', panel: [2, 2], ann: [{ box: [580, 115, 1050, 300], t: [162.0, 164.4] }] },
  { sec: 4, src: 'app', ss: 181.0, dur: 3.0, crop: [0, 0, 1080, 1330], tag: 'phone', panel: [2, 2], ann: [{ box: [610, 115, 1050, 300], t: [181.0, 184.0] }] },

  { sec: 5, mode: 'phone', src: 'forest', ss: 13.0, dur: 8.5, layer: 'payoff' },

  { sec: 6, src: 'app', ss: 140.5, dur: 5.5, still: true, crop: [0, 1010, 1080, 1330], tag: 'phone', panel: ['bonus', 0], ann: [{ ring: [780, 2194, 85], t: [141.0, 146.0] }] },
  { sec: 6, src: 'app', ss: 186.0, dur: 4.0, crop: [0, 0, 1080, 1330], tag: 'phone', panel: ['bonus', 1], ann: [{ box: [40, 404, 240, 496], t: [186.3, 190.0] }] },

  { sec: 7, mode: 'band', src: 'road', ss: 0.5, dur: 5.5, crop: ROAD_BAND, blur: true, layer: 'tips0' },
  { sec: 7, mode: 'band', src: 'road', ss: 6.0, dur: 5.5, crop: ROAD_BAND, blur: true, layer: 'tips1' },
  { sec: 7, mode: 'band', src: 'road', ss: 11.5, dur: 5.5, crop: ROAD_BAND, blur: true, layer: 'tips2' },

  { sec: 8, mode: 'band', src: 'forest', ss: 22.0, dur: 13.0, crop: FOREST_BAND, layer: 'cta' },
];
// Product Hunt cut: which full-length sections it keeps, and the shots (by source and start) dropped to fit
const PH_SECTIONS = { 0: 0, 2: 1, 3: 2, 4: 3, 5: 4, 8: 5 };
const PH_DROP = ['app@12', 'wifi@43.6', 'wifi@46.45', 'fly@0/182', 'app@155'];
const PH_TRIM = { 'app@1.5': [1.5, 2.4], 'app@13.3': [13.3, 2.5], 'wifi@34': [37, 4], 'fly@2.6': [2.6, 2.6], 'app@140.3': [140.3, 2.3], 'app@150.4': [150.4, 2.2] };
const shotKey = (x) => `${x.src}@${x.ss}${x.still && x.ann?.[0].box ? `/${x.ann[0].box[1]}` : ''}`;
const SHOTS = PH
  ? FULL_SHOTS.filter((x) => x.sec in PH_SECTIONS && !PH_DROP.includes(shotKey(x))).map((x) => {
    const sec = PH_SECTIONS[x.sec];
    const [ss, dur] = x.mode ? [x.ss, bounds[sec + 1] - bounds[sec]] : PH_TRIM[shotKey(x)] ?? [x.ss, x.dur];
    return { ...x, sec, ss, dur, ...(x.mode && { mode: 'live' }) };
  })
  : FULL_SHOTS;

// output timing: each section is shared by its shots in proportion to their source length
for (let s = 0; s < NSEC; s++) {
  const list = SHOTS.filter((x) => x.sec === s);
  const total = list.reduce((a, x) => a + x.dur, 0);
  let t = bounds[s];
  for (const x of list) {
    x.out0 = t;
    t += ((bounds[s + 1] - bounds[s]) * x.dur) / total;
    x.out1 = t;
  }
}
for (const x of SHOTS) {
  x.f0 = Math.round(x.out0 * FPS);
  x.f1 = Math.round(x.out1 * FPS);
  x.frames = x.f1 - x.f0;
  x.speed = x.dur / (x.frames / FPS);
  if (!x.still && (x.speed < 0.5 || x.speed > 2.0)) throw new Error(`shot ${x.src}@${x.ss} speed ${x.speed.toFixed(2)}`);
}

// card geometry: the media box on the right
const BOX = { x: 800, y: 110, w: 1040, h: 900 };
for (const x of SHOTS) {
  if (x.mode) continue;
  const [, , cw, ch] = x.crop;
  const s = Math.min(BOX.w / cw, BOX.h / ch);
  x.W = Math.round((cw * s) / 2) * 2;
  x.H = Math.round((ch * s) / 2) * 2;
  x.X = Math.round(BOX.x + (BOX.w - x.W) / 2);
  x.Y = Math.round(BOX.y + (BOX.h - x.H) / 2);
  x.scale = x.W / cw;
}

// ---------- PNG layers ----------
const ORANGE = '#FF6A13';
const ICON_PHONE = (h = 40) => `<svg width="${h * 0.65}" height="${h}" viewBox="0 0 26 40"><rect x="2" y="2" width="22" height="36" rx="5" fill="none" stroke="${ORANGE}" stroke-width="3.5"/><rect x="9" y="32" width="8" height="2.5" rx="1.2" fill="${ORANGE}"/></svg>`;
const ICON_RC = (h = 34) => `<svg width="${h * 1.35}" height="${h}" viewBox="0 0 46 34"><rect x="2" y="9" width="42" height="22" rx="7" fill="none" stroke="#4DA3FF" stroke-width="3.5"/><circle cx="13" cy="20" r="4" fill="#4DA3FF"/><circle cx="33" cy="20" r="4" fill="#4DA3FF"/><line x1="6" y1="9" x2="6" y2="2" stroke="#4DA3FF" stroke-width="3"/><line x1="40" y1="9" x2="40" y2="2" stroke="#4DA3FF" stroke-width="3"/></svg>`;
const accent = (t) => t.replace(/\n/g, '<br>').replace(/\*(.+?)\*/g, `<span style="color:${ORANGE}">$1</span>`);
const esc = (t) => t.replace(/&/g, '&amp;').replace(/</g, '&lt;');
const ICON = `file://${path.join(COMMON, 'icon.png')}`;
const css = `
*{margin:0;padding:0;box-sizing:border-box}
html,body{background:transparent;overflow:hidden}
body{font-family:-apple-system,"SF Pro Display","Helvetica Neue","Noto Sans",sans-serif;color:#fff;position:relative;direction:${RTL ? 'rtl' : 'ltr'}}
.abs{position:absolute}
.shadow{text-shadow:0 4px 18px rgba(0,0,0,.65),0 2px 4px rgba(0,0,0,.6)}
.ring{position:absolute;border:8px solid ${ORANGE};border-radius:50%;box-shadow:0 0 0 6px rgba(255,106,19,.30),0 0 30px rgba(255,106,19,.85)}
.box{position:absolute;border:6px solid ${ORANGE};border-radius:18px;box-shadow:0 0 0 5px rgba(255,106,19,.28),0 0 26px rgba(255,106,19,.8)}
.tag{position:absolute;display:flex;align-items:center;gap:12px;background:rgba(10,12,18,.8);border:2px solid rgba(255,255,255,.22);border-radius:36px;padding:5px 22px 5px 16px;font-size:30px;font-weight:700}
.panel{position:absolute;left:100px;width:640px;top:0;bottom:0;display:flex;flex-direction:column;justify-content:center}
.badge{align-self:flex-start;background:${ORANGE};border-radius:36px;padding:6px 24px;font-size:34px;font-weight:800;letter-spacing:.5px}
.title{margin:22px 0 34px;font-size:62px;line-height:1.08;font-weight:800}
.pt{display:flex;align-items:center;gap:20px;margin:10px 0;padding:14px 20px;border-radius:18px;font-size:34px;font-weight:700;line-height:1.15;color:rgba(255,255,255,.5)}
.pt .n{flex:none;width:46px;height:46px;border-radius:50%;border:3px solid rgba(255,255,255,.35);display:flex;align-items:center;justify-content:center;font-size:26px}
.pt.on{color:#fff;background:rgba(255,106,19,.16);box-shadow:inset ${RTL ? -6 : 6}px 0 0 ${ORANGE}}
.pt.on .n{background:${ORANGE};border-color:${ORANGE}}
.pt.done{color:rgba(255,255,255,.8)}
.pt.done .n{border-color:#22C55E;color:#22C55E}
`;
let pngCount = 0;
const profile = path.join(TMP, 'chrome-profile');
function png(name, body, w = VW, h = VH) {
  const html = path.join(TMP, `${name}.html`);
  const out = path.join(TMP, `${name}.png`);
  fs.writeFileSync(html, `<!DOCTYPE html><html lang="${code}"><head><meta charset="utf-8"><style>${css}html,body{width:${w}px;height:${h}px}</style></head><body>${body}</body></html>`);
  execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1', `--user-data-dir=${profile}`,
    `--window-size=${w},${h}`, '--default-background-color=00000000', `--screenshot=${out}`, `file://${html}`], { stdio: 'ignore' });
  pngCount++;
  return out;
}

// original brand marks (Simple Icons, CC0 paths) in brand colours, on dark pills
const LOGO = Object.fromEntries(['facebook', 'instagram', 'youtube', 'tiktok', 'apple', 'googleplay'].map((n) =>
  [n, fs.readFileSync(path.join(COMMON, 'logos', `${n}.svg`), 'utf8').match(/ d="([^"]+)"/)[1]]));
function logo(n, s) {
  const tile = (bg, inner) => `<span style="display:inline-flex;align-items:center;justify-content:center;width:${s}px;height:${s}px;border-radius:${Math.round(s * 0.26)}px;background:${bg}">${inner}</span>`;
  if (n === 'facebook') return `<svg width="${s}" height="${s}" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10.5" fill="#fff"/><path d="${LOGO.facebook}" fill="#0866FF"/></svg>`;
  if (n === 'youtube') return `<svg width="${Math.round(s * 1.2)}" height="${s}" viewBox="0 2.5 24 19"><rect x="8" y="8" width="9" height="8" fill="#fff"/><path d="${LOGO.youtube}" fill="#FF0000"/></svg>`;
  if (n === 'instagram') return tile('radial-gradient(circle at 30% 107%,#fdf497 0%,#fdf497 5%,#fd5949 45%,#d6249f 60%,#285AEB 90%)',
    `<svg width="${Math.round(s * 0.66)}" height="${Math.round(s * 0.66)}" viewBox="0 0 24 24"><path d="${LOGO.instagram}" fill="#fff"/></svg>`);
  return tile('#000', `<svg width="${Math.round(s * 0.7)}" height="${Math.round(s * 0.7)}" viewBox="0 0 24 24"><path d="${LOGO.tiktok}" fill="#25F4EE" transform="translate(-0.9,-0.6)"/><path d="${LOGO.tiktok}" fill="#FE2C55" transform="translate(0.9,0.6)"/><path d="${LOGO.tiktok}" fill="#fff"/></svg>`);
}
const playLogo = (s) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24"><defs><clipPath id="gp"><path d="${LOGO.googleplay}"/></clipPath></defs><g clip-path="url(#gp)">
  <polygon points="0,0 0,24 13.8,12" fill="#00A8FF"/><polygon points="0,0 24,0 17.6,8.2 13.8,12" fill="#00D278"/>
  <polygon points="13.8,12 17.6,8.2 24,12 17.6,15.8" fill="#FFC107"/><polygon points="0,24 13.8,12 17.6,15.8 24,24" fill="#FF3D3D"/></g></svg>`;
const badge = (store) => `<div style="display:inline-flex;align-items:center;gap:16px;background:#000;border:2px solid #A6A6A6;border-radius:18px;padding:12px 28px 12px 20px;text-align:left">
  ${store === 0 ? `<svg width="48" height="48" viewBox="0 0 24 24"><path d="${LOGO.apple}" fill="#fff"/></svg>` : playLogo(48)}
  <div style="line-height:1.05"><div style="font-size:21px;font-weight:600">${esc((store === 1 && L.ctaDownloadPlay) || L.ctaDownload)}</div><div style="font-size:38px;font-weight:700;letter-spacing:-.5px">${esc(L.ctaStores[store])}</div></div></div>`;
const PLAT = [['facebook', 'Facebook'], ['instagram', 'Instagram'], ['youtube', 'YouTube'], ['tiktok', 'TikTok']];
const pills = (size, justify = 'center') => `<div style="display:flex;justify-content:${justify};gap:${Math.round(size * 0.35)}px;flex-wrap:wrap">${PLAT.map(([k, n]) =>
  `<span style="display:inline-flex;align-items:center;gap:${Math.round(size * 0.3)}px;background:rgba(12,14,20,.78);border:2px solid rgba(255,255,255,.2);border-radius:${size}px;padding:${Math.round(size * 0.22)}px ${Math.round(size * 0.55)}px ${Math.round(size * 0.22)}px ${Math.round(size * 0.28)}px;font-size:${size}px;font-weight:800;color:#fff;box-shadow:0 6px 20px rgba(0,0,0,.4)">${logo(k, Math.round(size * 1.25))}${n}</span>`).join('')}</div>`;
const LEFT_SHADE = `<div class="abs" style="left:0;top:0;width:1100px;height:${VH}px;background:linear-gradient(90deg,rgba(0,0,0,.72),rgba(0,0,0,.5) 60%,rgba(0,0,0,0))"></div>`;

function panelHtml(badgeText, title, points, hl) {
  const rows = points.map((p, k) => `<div class="pt ${k === hl ? 'on' : k < hl ? 'done' : ''}"><span class="n">${k < hl ? '✓' : k + 1}</span><span>${esc(p)}</span></div>`).join('');
  return `${LEFT_SHADE}<div class="panel shadow"><div class="badge">${esc(badgeText)}</div><div class="title">${esc(title)}</div>${rows}</div>`;
}
const stepBadge = (i) => `${L.stepWord.toLocaleUpperCase(code)} ${i + 1}/3`;
const panelKey = (p) => p.join('-');
const panels = {};
function panelFor(p) {
  const k = panelKey(p);
  if (!panels[k]) {
    const [which, hl] = p;
    panels[k] = which === 'bonus' ? panelHtml('BONUS', L.bonusTitle, L.bonusPoints, hl)
      : panelHtml(stepBadge(which), L.steps[which], L.stepPoints[which], hl);
  }
  return panels[k];
}

const PHONE = { x: 1180, y: 96, w: 498, h: 886 };
const igFull = png('iglive', `
<div class="abs" style="left:0;top:0;width:1080px;height:300px;background:linear-gradient(rgba(0,0,0,.4),rgba(0,0,0,0))"></div>
<div class="abs" style="left:36px;right:36px;top:60px;display:flex;align-items:center;gap:18px">
  <div class="shadow" style="font-size:40px;font-weight:700">Stream My Drone</div>
  <div style="background:linear-gradient(90deg,#FF0069,#D300C5);border-radius:12px;padding:6px 18px;font-size:32px;font-weight:800;letter-spacing:.5px">${esc(L.igLive)}</div>
  <div style="flex:1"></div>
  <svg width="44" height="44" viewBox="0 0 44 44"><path d="M8 8l28 28M36 8L8 36" stroke="#fff" stroke-width="4.5" stroke-linecap="round"/></svg>
</div>
<div class="abs" style="left:0;top:1520px;width:1080px;height:400px;background:linear-gradient(rgba(0,0,0,0),rgba(0,0,0,.45))"></div>
<div class="abs" style="left:36px;top:1610px;display:flex;align-items:center;gap:18px">
  <div style="width:64px;height:64px;border-radius:50%;background:linear-gradient(135deg,#9a9a9a,#555);display:flex;align-items:center;justify-content:center;font-size:32px;font-weight:700">T</div>
  <div class="shadow" style="font-size:34px"><b>taner__ozel</b> ${esc(L.igJoined)}</div>
</div>
<div class="abs" style="left:36px;right:36px;top:1700px;display:flex;align-items:center;gap:26px">
  <div style="flex:1;border:2px solid rgba(255,255,255,.8);border-radius:44px;padding:16px 30px;font-size:34px;color:rgba(255,255,255,.92)">${esc(L.igComment)}</div>
  <svg width="50" height="46" viewBox="0 0 50 46"><path d="M25 42S4 29 4 15a10.5 10.5 0 0 1 21-3 10.5 10.5 0 0 1 21 3c0 14-21 27-21 27z" fill="none" stroke="#fff" stroke-width="3.5"/></svg>
</div>`, 1080, 1920);

const needIcon = [ICON_RC(64), ICON_PHONE(80), `<img src="${ICON}" style="width:96px;height:96px;border-radius:22px">`];
const layers = {
  hook: png('hook', `
<div class="abs" style="left:0;top:0;width:1300px;height:${VH}px;background:linear-gradient(90deg,rgba(0,0,0,.7),rgba(0,0,0,.45) 60%,rgba(0,0,0,0))"></div>
<div class="abs shadow" style="left:110px;top:0;bottom:0;width:1100px;display:flex;flex-direction:column;justify-content:center">
  <div style="display:flex;align-items:center;gap:24px;margin-bottom:30px">
    <img src="${ICON}" style="width:110px;height:110px;border-radius:26px;box-shadow:0 10px 34px rgba(0,0,0,.6)">
    <span style="font-size:56px;font-weight:900">Stream My Drone</span>
  </div>
  <div style="font-size:${PH ? 112 : 124}px;line-height:1.0;font-weight:900;letter-spacing:-2px">${accent(esc(L.hookTitle))}</div>
  <div style="margin:26px 0 36px;font-size:50px;font-weight:700">${esc(L.hookSub)}</div>
  ${pills(32, 'flex-start')}
</div>`),
  needs: png('needs', `
<div class="abs" style="inset:0;background:rgba(0,0,0,.35)"></div>
<div class="abs shadow" style="left:0;right:0;top:170px;text-align:center;font-size:78px;font-weight:900">${esc(L.needTitle)}</div>
<div class="abs" style="left:0;right:0;top:360px;display:flex;justify-content:center;gap:48px">
  ${L.needs.map(([a, b], k) => `<div style="width:470px;height:400px;border-radius:36px;background:rgba(14,16,22,.82);border:2px solid rgba(255,255,255,.18);box-shadow:0 20px 60px rgba(0,0,0,.45);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:26px;text-align:center;padding:0 24px">
    <div style="height:110px;display:flex;align-items:center">${needIcon[k]}</div>
    <div style="font-size:46px;font-weight:800;line-height:1.1">${esc(a)}</div>
    <div style="font-size:34px;font-weight:600;color:rgba(255,255,255,.7)">${esc(b)}</div></div>`).join('')}
</div>
<div class="abs" style="left:0;right:0;top:830px">${pills(30)}</div>`),
  payoff: png('payoff', `${LEFT_SHADE}
<div class="panel shadow" style="width:${PH ? 660 : 900}px"><div style="font-size:104px;line-height:1.02;font-weight:900;letter-spacing:-1.5px;margin-bottom:44px">${accent(esc(L.payoff))}</div>${pills(30, 'flex-start')}</div>
${PH ? '' : `<div class="abs" style="left:${PHONE.x - 14}px;top:${PHONE.y - 14}px;width:${PHONE.w + 28}px;height:${PHONE.h + 28}px;border-radius:64px;border:14px solid #15171c;box-shadow:0 0 0 2px rgba(255,255,255,.25),0 30px 80px rgba(0,0,0,.6)"></div>`}`),
  cta: png('cta', `
<div class="abs" style="inset:0;background:rgba(0,0,0,.52)"></div>
<div class="abs shadow" style="left:0;right:${PH ? 600 : 0}px;top:0;bottom:0;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center">
  <div style="display:flex;align-items:center;gap:34px">
    <img src="${ICON}" style="width:200px;height:200px;border-radius:46px;box-shadow:0 18px 60px rgba(0,0,0,.6)">
    <div style="text-align:left"><div style="font-size:88px;font-weight:900;letter-spacing:-1px">Stream My Drone</div>
    <div style="font-size:44px;font-weight:700;margin-top:6px">${esc(L.ctaTagline)}</div></div>
  </div>
  <div style="margin-top:46px">${pills(30)}</div>
  <div style="margin-top:50px;display:flex;gap:26px">${badge(0)}${badge(1)}</div>
  <div style="margin-top:40px;font-size:38px;font-weight:700"><span style="color:${ORANGE}">▼</span> ${L.ctaLinks ? `${esc(L.ctaLinks)} · ` : ''}streammydrone.com</div>
</div>`),
};
L.tips.forEach((_, k) => {
  layers[`tips${k}`] = png(`tips${k}`, `<div class="abs" style="inset:0;background:rgba(0,0,0,.3)"></div>${LEFT_SHADE}
<div class="panel shadow" style="width:900px"><div class="badge">${esc(L.tipsTitle.toLocaleUpperCase(code))}</div><div style="height:34px"></div>
${L.tips.map((p, j) => `<div class="pt ${j === k ? 'on' : j < k ? 'done' : ''}" style="font-size:44px"><span class="n" style="width:56px;height:56px;font-size:30px">${j + 1}</span><span>${esc(p)}</span></div>`).join('')}</div>`);
});

// per-shot layers: panel + device tag + ready chip (whole shot), highlights (timed)
for (const [i, x] of SHOTS.entries()) {
  if (x.mode) { x.layerPng = layers[x.layer]; x.annPngs = []; continue; }
  const tag = x.tag === 'phone' ? ICON_PHONE(34) + esc(L.tagPhone) : ICON_RC(28) + esc(L.tagRc);
  let body = panelFor(x.panel) + `<div class="tag" style="left:${x.X + 16}px;top:${x.Y - 56}px">${tag}</div>`;
  if (x.chip) {
    body += `<div class="abs" style="left:${x.X}px;width:${x.W}px;top:${x.Y + x.H - 120}px;text-align:center"><span style="display:inline-block;background:#16A34A;border-radius:36px;padding:12px 30px;font-size:36px;font-weight:800;box-shadow:0 8px 30px rgba(0,0,0,.5)">${esc(L.chipReady)}</span></div>`;
  }
  x.layerPng = png(`shot${i}-layer`, body);
  x.annPngs = (x.ann || []).map((a, k) => {
    const map = (sx, sy) => [x.X + (sx - x.crop[0]) * x.scale, x.Y + (sy - x.crop[1]) * x.scale];
    let el;
    if (a.ring) {
      const [cx, cy] = map(a.ring[0], a.ring[1]);
      const r = Math.max(46, a.ring[2] * x.scale);
      el = `<div class="ring" style="left:${cx - r}px;top:${cy - r}px;width:${2 * r}px;height:${2 * r}px"></div>`;
    } else {
      const [x0, y0] = map(a.box[0], a.box[1]);
      const [x1, y1] = map(a.box[2], a.box[3]);
      el = `<div class="box" style="left:${x0 - 5}px;top:${y0 - 5}px;width:${x1 - x0 + 10}px;height:${y1 - y0 + 10}px"></div>`;
    }
    const t0 = Math.max(0, (a.t[0] - x.ss) / x.speed);
    const t1 = Math.min(x.frames / FPS, (a.t[1] - x.ss) / x.speed);
    return { file: png(`shot${i}-ann${k}`, el), t0, t1 };
  });
}
console.log(`rendered ${pngCount} PNG layers`);

// ---------- segments ----------
function mask(w, h, r = 34) {
  const f = path.join(TMP, `mask-${w}x${h}-${r}.png`);
  if (!fs.existsSync(f)) {
    const e = `if(gt(abs(X-${w / 2}+0.5),${w / 2 - r})*gt(abs(Y-${h / 2}+0.5),${h / 2 - r}),if(lte(hypot(abs(X-${w / 2}+0.5)-${w / 2 - r},abs(Y-${h / 2}+0.5)-${h / 2 - r}),${r}),255,0),255)`;
    execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', `color=black:s=${w}x${h}`, '-vf', `format=gray,geq=lum='${e}'`, '-frames:v', '1', f]);
  }
  return f;
}
const DARK_BG = `scale=${VW}:${VH}:force_original_aspect_ratio=increase,crop=${VW}:${VH},scale=480:270,gblur=sigma=10,scale=${VW}:${VH},colorchannelmixer=rr=.36:gg=.36:bb=.36`;

const ENC = ['-c:v', 'libx264', '-preset', 'medium', '-crf', '17', '-pix_fmt', 'yuv420p', '-r', String(FPS), '-an'];
// ph cut: the animated phone layers, all scenes at once
if (PH) {
  await Promise.all(SHOTS.filter((x) => x.mode === 'live').map((x) => new Promise((ok, fail) => {
    x.live = path.join(TMP, `live-${x.layer}.mov`);
    spawn('node', [path.join(HERE, 'live-layer.mjs'), x.layer, String(x.frames), x.live], { stdio: 'inherit' })
      .on('close', (c) => (c ? fail(new Error(`live layer ${x.layer}`)) : ok()));
  })));
  console.log('rendered live phone layers');
}
const segFiles = [];
for (const [i, x] of SHOTS.entries()) {
  const seg = path.join(TMP, `seg${String(i).padStart(2, '0')}.mp4`);
  segFiles.push(seg);
  let args;
  let base;
  if (x.still) {
    const still = path.join(TMP, `still${i}.png`);
    execFileSync('ffmpeg', ['-v', 'error', '-y', '-ss', String(x.ss), '-i', SRC[x.src], '-frames:v', '1', still]);
    args = ['-v', 'error', '-y', '-loop', '1', '-framerate', String(FPS), '-i', still];
    base = `[0:v]fps=${FPS}`;
  } else {
    const srcDur = (x.frames / FPS) * x.speed + 0.5;
    args = ['-v', 'error', '-y', '-ss', String(x.ss), '-t', srcDur.toFixed(3), '-i', SRC[x.src]];
    base = `[0:v]setpts=(PTS-STARTPTS)/${x.speed.toFixed(5)},fps=${FPS}`;
  }
  let fc;
  if (x.mode === 'band') {
    const [cx, cy, cw, ch] = x.crop;
    args.push('-loop', '1', '-i', x.layerPng);
    fc = `${base},crop=${cw}:${ch}:${cx}:${cy},scale=${VW}:${VH}:flags=lanczos${x.blur ? ',scale=480:270,gblur=sigma=6,scale=1920:1080,colorchannelmixer=rr=.6:gg=.6:bb=.6' : ''}[f];[f][1:v]overlay=0:0:shortest=1,setsar=1[v]`;
  } else if (x.mode === 'live') {
    // the same drone clip behind everything and inside every phone screen, then the text, then the phones
    const holes = JSON.parse(fs.readFileSync(`${x.live}.json`, 'utf8'));
    const [cx, cy, cw, ch] = x.crop ?? FOREST_BAND;
    args.push('-loop', '1', '-i', x.layerPng, '-i', x.live);
    for (const h of holes) args.push('-loop', '1', '-i', mask(h.w, h.h, Math.round(h.w * 0.115)));
    fc = `${base},split=${holes.length + 1}[bg]${holes.map((_, k) => `[s${k}]`).join('')};` +
      `[bg]crop=${cw}:${ch}:${cx}:${cy},${x.layer === 'payoff' ? DARK_BG : `scale=${VW}:${VH}:flags=lanczos`}[b0];[b0][1:v]overlay=0:0:shortest=1[p0];`;
    holes.forEach((h, k) => {
      fc += `[s${k}]scale=${h.w}:${h.h}:force_original_aspect_ratio=increase:flags=lanczos,format=yuva444p,crop=${h.w}:${h.h}[h${k}];` +
        `[${k + 3}:v]format=gray[m${k}];[h${k}][m${k}]alphamerge[g${k}];[p${k}][g${k}]overlay=${h.x}:${h.y}:shortest=1[p${k + 1}];`;
    });
    fc += `[p${holes.length}][2:v]overlay=0:0:eof_action=repeat,setsar=1[v]`;
  } else if (x.mode === 'phone') {
    args.push('-loop', '1', '-i', mask(PHONE.w, PHONE.h, 50), '-loop', '1', '-i', igFull, '-loop', '1', '-i', x.layerPng);
    fc = `${base},split[a][b];[a]crop=${FOREST_BAND[2]}:${FOREST_BAND[3]}:${FOREST_BAND[0]}:${FOREST_BAND[1]},${DARK_BG}[bg];` +
      `[b]scale=1080:1920:flags=lanczos[ph0];[ph0][2:v]overlay=0:0:shortest=1,scale=${PHONE.w}:${PHONE.h}:flags=lanczos,format=yuva420p[ph1];[1:v]format=gray[m];[ph1][m]alphamerge[ph];` +
      `[bg][ph]overlay=${PHONE.x}:${PHONE.y}:shortest=1[v0];[v0][3:v]overlay=0:0:shortest=1,setsar=1[v]`;
  } else {
    const [cx, cy, cw, ch] = x.crop;
    args.push('-loop', '1', '-i', mask(x.W, x.H), '-loop', '1', '-i', x.layerPng);
    for (const a of x.annPngs) args.push('-loop', '1', '-i', a.file);
    fc = `${base},split[a][b];[a]${DARK_BG}[bg];` +
      `[b]crop=${cw}:${ch}:${cx}:${cy},scale=${x.W}:${x.H}:flags=lanczos,format=yuva420p[fg0];[1:v]format=gray[m];[fg0][m]alphamerge[fg];` +
      `[bg][fg]overlay=${x.X}:${x.Y}:shortest=1[v0];[v0][2:v]overlay=0:0:shortest=1[v1]`;
    let prev = 'v1';
    x.annPngs.forEach((a, k) => {
      const n = 3 + k;
      fc += `;[${n}:v]format=rgba,fade=in:st=${a.t0.toFixed(3)}:d=0.15:alpha=1[n${n}];[${prev}][n${n}]overlay=0:0:shortest=1:enable='between(t,${a.t0.toFixed(3)},${a.t1.toFixed(3)})'[w${n}]`;
      prev = `w${n}`;
    });
    fc += `;[${prev}]setsar=1[v]`;
  }
  execFileSync('ffmpeg', [...args, '-filter_complex', fc, '-map', '[v]', '-frames:v', String(x.frames), ...ENC, seg]);
  process.stdout.write(`seg ${i} ${x.src}@${x.ss} ${(x.frames / FPS).toFixed(2)}s x${x.speed.toFixed(2)}\n`);
}
const list = path.join(TMP, 'segs.txt');
fs.writeFileSync(list, segFiles.map((f) => `file '${f}'`).join('\n'));
const videoOnly = path.join(TMP, 'video.mp4');
execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'concat', '-safe', '0', '-i', list, '-c', 'copy', videoOnly]);

// ---------- audio: voice + quiet music bed (own pass, then muxed) ----------
const voEnd = paras[NSEC - 1].e;
const mix = path.join(TMP, 'mix.wav');
const vd = Math.round(VO_OFFSET * 1000);
execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', path.join(VO_DIR, 'vo.mp3'), '-i', path.join(COMMON, 'music.mp3'), '-filter_complex',
  `[0:a]aresample=48000,aformat=channel_layouts=stereo,adelay=${vd}|${vd},apad[vo];` +
  `[1:a]aresample=48000,aformat=channel_layouts=stereo,aloop=loop=-1:size=${48000 * 20},` +
  `volume='if(lt(t,${(voEnd + 0.1).toFixed(2)}),0.10,0.10+0.22*min(1,(t-${(voEnd + 0.1).toFixed(2)})/0.6))':eval=frame,` +
  `afade=in:d=0.4,afade=out:st=${(END - 1.8).toFixed(2)}:d=1.8[mus];` +
  `[vo][mus]amix=inputs=2:duration=longest:normalize=0,atrim=0:${END.toFixed(3)},loudnorm=I=-14:TP=-1.5:LRA=11[a]`,
  '-map', '[a]', '-ar', '48000', '-c:a', 'pcm_s16le', mix]);

const final = path.join(OUT, `stream-my-drone-yatay-${code}${PH ? '-ph' : ''}.mp4`);
execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', videoOnly, '-i', mix, '-map', '0:v', '-map', '1:a', '-c:v', 'copy',
  '-c:a', 'aac', '-b:a', '192k', '-shortest', '-movflags', '+faststart', final]);

// chapter start times for the YouTube description
const mmss = (t) => `${Math.floor(t / 60)}:${String(Math.floor(t % 60)).padStart(2, '0')}`;
const chapterSecs = PH ? [0, 1, 2, 3, 4, 5] : [0, 1, 2, 3, 4, 6, 7, 8];
fs.writeFileSync(path.join(W, 'chapters.json'), JSON.stringify(chapterSecs.map((s) => ({ sec: s, t: mmss(s === 0 ? 0 : bounds[s]) }))));
console.log('chapters', chapterSecs.map((s) => mmss(s === 0 ? 0 : bounds[s])).join(' '));
console.log('done', final, END.toFixed(2) + 's');
