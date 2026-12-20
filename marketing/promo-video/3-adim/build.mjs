// "3 adımda canlı yayın" vertical short (1080x1920), one language per run.
//   node marketing/promo-video/3-adim/build.mjs tr
// Needs: lang/<code>.json (texts), out/3-adim/<code>/vo.json (ElevenLabs with-timestamps reply),
// out/3-adim/common/music.mp3 + icon.png, raw recordings in ~/Desktop/Stream Mydrone Video.
// Text layers are headless-Chrome PNGs (Homebrew ffmpeg has no drawtext).
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';

const HERE = path.dirname(new URL(import.meta.url).pathname);
const ROOT = path.resolve(HERE, '../../..');
const code = process.argv[2] || 'tr';
const L = JSON.parse(fs.readFileSync(path.join(HERE, 'lang', `${code}.json`), 'utf8'));
const OUT = path.join(ROOT, 'marketing/promo-video/out/3-adim');
const W = path.join(OUT, code);
const TMP = path.join(W, 'tmp');
fs.mkdirSync(TMP, { recursive: true });
const COMMON = path.join(OUT, 'common');
const CHROME = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const FPS = 30;
const RTL = ['ar'].includes(code);

// ---------- sources ----------
const RAW = path.join(process.env.HOME, 'Desktop/Stream Mydrone Video');
const rcDir = path.join(RAW, fs.readdirSync(RAW).find((d) => d.startsWith('Kumanda')));
const SRC = {
  app: path.join(RAW, 'Mobil App', 'Screen_Recording_20261208_150805_Stream My Drone.mp4'),
  wifi: path.join(rcDir, 'screen-20261208-135956.mp4'),
  rtmp: path.join(rcDir, 'screen-20261208-140050.mp4'),
  fly: path.join(rcDir, 'screen-20261208-140809.mp4'),
  // 4K vertical DJI clips (no people) for the hook and the end card
  forest: path.join(process.env.HOME, 'Downloads', 'DJI_20251108155503_0728_D.MP4'),
  road: path.join(process.env.HOME, 'Downloads', 'DJI_20251108151809_0715_D.MP4'),
};
const SIZE = { app: [1080, 2340], wifi: [1280, 720], rtmp: [1280, 720], fly: [1280, 720] };

// ---------- voice-over timing: one paragraph per section ----------
const vo = JSON.parse(fs.readFileSync(path.join(W, 'vo.json'), 'utf8'));
const al = vo.alignment;
const chars = al.characters.join('');
const VO_OFFSET = 0.3;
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
if (paras.length !== 6) throw new Error(`expected 6 VO paragraphs, got ${paras.length}`);
const bounds = [0, paras[1].s - 0.12, paras[2].s - 0.12, paras[3].s - 0.12, paras[4].s - 0.12, paras[5].s - 0.2, paras[5].e + 1.6];
const END = bounds[6];
console.log('sections', bounds.map((x) => x.toFixed(2)).join(' '));

// ---------- shots (source coordinates; t0/t1 in source seconds) ----------
const SHOTS = [
  // the same 4K autumn flight everywhere, shown as the Instagram live it becomes
  { sec: 0, src: 'forest', ss: 1.0, dur: 5.0, mode: 'full', crop: [0, 0, 2160, 3840], ig: true },

  { sec: 1, src: 'app', ss: 1.5, dur: 3.3, crop: [0, 100, 1080, 1330], tag: 'phone', ann: [{ ring: [180, 432, 115], t: [1.5, 2.3] }] },
  { sec: 1, src: 'app', ss: 6.0, dur: 2.4, crop: [0, 0, 1080, 1330], tag: 'phone', ann: [{ ring: [200, 910, 95], t: [6.3, 8.4] }] },
  { sec: 1, src: 'app', ss: 12.0, dur: 1.3, crop: [0, 100, 1080, 1330], tag: 'phone', ann: [{ box: [60, 300, 300, 390], t: [12.45, 13.3] }] },
  { sec: 1, src: 'wifi', ss: 38.4, dur: 2.6, crop: [0, 0, 960, 540], tag: 'rc', ann: [{ box: [8, 200, 955, 328], t: [38.4, 41.0] }] },

  { sec: 2, src: 'app', ss: 13.2, dur: 2.4, crop: [0, 620, 1080, 960], tag: 'phone', ann: [{ box: [65, 970, 1015, 1130], t: [13.35, 15.6] }] },
  { sec: 2, src: 'wifi', ss: 46.45, dur: 1.1, crop: [160, 140, 960, 540], tag: 'rc', ann: [{ box: [168, 182, 1112, 244], t: [46.5, 47.55] }] },
  { sec: 2, src: 'rtmp', ss: 0.0, dur: 1.1, crop: [80, 0, 960, 540], tag: 'rc', ann: [{ ring: [272, 185, 85], t: [0, 1.1] }] },
  { sec: 2, src: 'fly', ss: 0.0, dur: 2.6, crop: [560, 60, 720, 560], tag: 'rc',
    ann: [{ box: [698, 96, 1262, 162], t: [0, 1.5] }, { box: [560, 500, 880, 566], t: [1.5, 2.6] }] },

  { sec: 3, src: 'app', ss: 140.3, dur: 2.6, crop: [0, 0, 1080, 1330], tag: 'phone', chip: true, ann: [{ box: [580, 115, 1050, 300], t: [141.5, 142.9] }] },
  { sec: 3, src: 'app', ss: 146.0, dur: 2.9, crop: [0, 1010, 1080, 1330], tag: 'phone',
    ann: [{ ring: [180, 2000, 95], t: [146.0, 147.35] }, { box: [35, 2135, 685, 2250], t: [147.35, 148.5] }] },
  { sec: 3, src: 'app', ss: 181.0, dur: 3.0, crop: [0, 0, 1080, 1330], tag: 'phone', ann: [{ box: [610, 115, 1050, 300], t: [181.0, 184.0] }] },

  { sec: 4, src: 'forest', ss: 8.0, dur: 7.5, mode: 'full', crop: [0, 0, 2160, 3840], ig: true },
  { sec: 5, src: 'forest', ss: 20.0, dur: 5.6, mode: 'full', crop: [0, 0, 2160, 3840] },
];

// output timing: each section is shared by its shots in proportion to their source length
{
  for (let s = 0; s < 6; s++) {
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
    if (x.speed < 0.55 || x.speed > 1.8) throw new Error(`shot ${x.src}@${x.ss} speed ${x.speed.toFixed(2)}`);
  }
}

// card geometry inside the media box
const BOX = { x: 40, y: 470, w: 1000, h: 1090 };
for (const x of SHOTS) {
  if (x.mode === 'full' || x.mode === 'still') continue;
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
const ICON_PHONE = `<svg width="26" height="40" viewBox="0 0 26 40"><rect x="2" y="2" width="22" height="36" rx="5" fill="none" stroke="${ORANGE}" stroke-width="3.5"/><rect x="9" y="32" width="8" height="2.5" rx="1.2" fill="${ORANGE}"/></svg>`;
const ICON_RC = `<svg width="46" height="34" viewBox="0 0 46 34"><rect x="2" y="9" width="42" height="22" rx="7" fill="none" stroke="#4DA3FF" stroke-width="3.5"/><circle cx="13" cy="20" r="4" fill="#4DA3FF"/><circle cx="33" cy="20" r="4" fill="#4DA3FF"/><line x1="6" y1="9" x2="6" y2="2" stroke="#4DA3FF" stroke-width="3"/><line x1="40" y1="9" x2="40" y2="2" stroke="#4DA3FF" stroke-width="3"/></svg>`;
const accent = (t) => t.replace(/\n/g, '<br>').replace(/\*(.+?)\*/g, `<span style="color:${ORANGE}">$1</span>`);
const esc = (t) => t.replace(/&/g, '&amp;').replace(/</g, '&lt;');
const css = `
*{margin:0;padding:0;box-sizing:border-box}
html,body{width:1080px;height:1920px;background:transparent;overflow:hidden}
body{font-family:-apple-system,"SF Pro Display","Helvetica Neue","Noto Sans",sans-serif;color:#fff;direction:${RTL ? 'rtl' : 'ltr'};position:relative}
.abs{position:absolute}
.shadow{text-shadow:0 4px 18px rgba(0,0,0,.65),0 2px 4px rgba(0,0,0,.6)}
.ring{position:absolute;border:10px solid ${ORANGE};border-radius:50%;box-shadow:0 0 0 7px rgba(255,106,19,.30),0 0 34px rgba(255,106,19,.85)}
.box{position:absolute;border:8px solid ${ORANGE};border-radius:22px;box-shadow:0 0 0 6px rgba(255,106,19,.28),0 0 30px rgba(255,106,19,.8)}
.tag{position:absolute;display:flex;align-items:center;gap:12px;background:rgba(10,12,18,.78);border:2px solid rgba(255,255,255,.22);border-radius:40px;padding:6px 24px 6px 18px;font-size:34px;font-weight:700}
`;
let pngCount = 0;
const profile = path.join(TMP, 'chrome-profile');
function png(name, body) {
  const html = path.join(TMP, `${name}.html`);
  const out = path.join(TMP, `${name}.png`);
  fs.writeFileSync(html, `<!DOCTYPE html><html lang="${code}"><head><meta charset="utf-8"><style>${css}</style></head><body>${body}</body></html>`);
  execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1', `--user-data-dir=${profile}`,
    '--window-size=1080,1920', '--default-background-color=00000000', `--screenshot=${out}`, `file://${html}`], { stdio: 'ignore' });
  pngCount++;
  return out;
}

const header = (i) => png(`header${i}`, `
<div class="abs" style="left:0;top:0;width:1080px;height:600px;background:linear-gradient(rgba(0,0,0,.82),rgba(0,0,0,.55) 55%,rgba(0,0,0,0))"></div>
<div class="abs" style="left:60px;right:60px;top:150px">
  <div style="display:inline-block;background:${ORANGE};border-radius:40px;padding:6px 26px;font-size:44px;font-weight:800">${i + 1}/3</div>
  <div class="shadow" style="margin-top:16px;font-size:70px;line-height:1.08;font-weight:800">${esc(L.steps[i])}</div>
</div>`);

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
// store badges in the official black style
const playLogo = (s) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24"><defs><clipPath id="gp"><path d="${LOGO.googleplay}"/></clipPath></defs><g clip-path="url(#gp)">
  <polygon points="0,0 0,24 13.8,12" fill="#00A8FF"/><polygon points="0,0 24,0 17.6,8.2 13.8,12" fill="#00D278"/>
  <polygon points="13.8,12 17.6,8.2 24,12 17.6,15.8" fill="#FFC107"/><polygon points="0,24 13.8,12 17.6,15.8 24,24" fill="#FF3D3D"/></g></svg>`;
const badge = (store) => `<div style="display:inline-flex;align-items:center;gap:18px;background:#000;border:2px solid #A6A6A6;border-radius:20px;padding:14px 30px 14px 22px;text-align:left;direction:ltr">
  ${store === 0 ? `<svg width="54" height="54" viewBox="0 0 24 24"><path d="${LOGO.apple}" fill="#fff"/></svg>` : playLogo(54)}
  <div style="line-height:1.05"><div style="font-size:24px;font-weight:600;color:#fff">${esc((store === 1 && L.ctaDownloadPlay) || L.ctaDownload)}</div><div style="font-size:44px;font-weight:700;color:#fff;letter-spacing:-.5px">${esc(L.ctaStores[store])}</div></div></div>`;
const PLAT = [['facebook', 'Facebook'], ['instagram', 'Instagram'], ['youtube', 'YouTube'], ['tiktok', 'TikTok']];
const pills = (size) => `<div style="display:flex;justify-content:center;gap:${Math.round(size * 0.35)}px;flex-wrap:wrap;direction:ltr">${PLAT.map(([k, n]) =>
  `<span style="display:inline-flex;align-items:center;gap:${Math.round(size * 0.3)}px;background:rgba(12,14,20,.78);border:2px solid rgba(255,255,255,.2);border-radius:${size}px;padding:${Math.round(size * 0.22)}px ${Math.round(size * 0.55)}px ${Math.round(size * 0.22)}px ${Math.round(size * 0.28)}px;font-size:${size}px;font-weight:800;color:#fff;box-shadow:0 6px 20px rgba(0,0,0,.4)">${logo(k, Math.round(size * 1.25))}${n}</span>`).join('')}</div>`;
const igPng = png('iglive', `
<div class="abs" style="left:0;top:0;width:1080px;height:300px;background:linear-gradient(rgba(0,0,0,.4),rgba(0,0,0,0))"></div>
<div class="abs" style="left:36px;right:36px;top:60px;display:flex;align-items:center;gap:18px;direction:ltr">
  <div class="shadow" style="font-size:40px;font-weight:700">Stream My Drone</div>
  <svg width="26" height="18" viewBox="0 0 26 18"><path d="M3 4l10 10L23 4" fill="none" stroke="#fff" stroke-width="3.5" stroke-linecap="round"/></svg>
  <div style="background:linear-gradient(90deg,#FF0069,#D300C5);border-radius:12px;padding:6px 18px;font-size:32px;font-weight:800;letter-spacing:.5px">${esc(L.igLive)}</div>
  <div style="flex:1"></div>
  <svg width="12" height="44" viewBox="0 0 12 44"><circle cx="6" cy="8" r="4.5" fill="#fff"/><circle cx="6" cy="22" r="4.5" fill="#fff"/><circle cx="6" cy="36" r="4.5" fill="#fff"/></svg>
  <svg width="44" height="44" viewBox="0 0 44 44" style="margin-left:18px"><path d="M8 8l28 28M36 8L8 36" stroke="#fff" stroke-width="4.5" stroke-linecap="round"/></svg>
</div>
<div class="abs" style="left:0;top:1520px;width:1080px;height:400px;background:linear-gradient(rgba(0,0,0,0),rgba(0,0,0,.45))"></div>
<div class="abs" style="left:36px;top:1610px;display:flex;align-items:center;gap:18px;direction:ltr">
  <div style="width:64px;height:64px;border-radius:50%;background:linear-gradient(135deg,#9a9a9a,#555);display:flex;align-items:center;justify-content:center;font-size:32px;font-weight:700">T</div>
  <div class="shadow" style="font-size:34px"><b>taner__ozel</b> ${esc(L.igJoined)}</div>
</div>
<div class="abs" style="left:36px;right:36px;top:1700px;display:flex;align-items:center;gap:26px;direction:ltr">
  <div style="flex:1;border:2px solid rgba(255,255,255,.8);border-radius:44px;padding:16px 30px;font-size:34px;color:rgba(255,255,255,.92)">${esc(L.igComment)}</div>
  <svg width="48" height="48" viewBox="0 0 48 48"><path d="M44 4L4 20l16 6 6 16z" fill="none" stroke="#fff" stroke-width="3.5" stroke-linejoin="round"/></svg>
  <svg width="50" height="46" viewBox="0 0 50 46"><path d="M25 42S4 29 4 15a10.5 10.5 0 0 1 21-3 10.5 10.5 0 0 1 21 3c0 14-21 27-21 27z" fill="none" stroke="#fff" stroke-width="3.5"/></svg>
</div>`);

const layers = {
  hook: png('hook', `
<div class="abs" style="left:0;top:640px;width:1080px;height:980px;background:linear-gradient(rgba(0,0,0,0),rgba(0,0,0,.6) 25%,rgba(0,0,0,.6) 80%,rgba(0,0,0,0))"></div>
<div class="abs shadow" style="left:30px;right:30px;top:790px;text-align:center">
  <div style="display:inline-flex;align-items:center;gap:24px;margin-bottom:34px;direction:ltr">
    <img src="file://${path.join(COMMON, 'icon.png')}" style="width:128px;height:128px;border-radius:30px;box-shadow:0 10px 34px rgba(0,0,0,.6)">
    <span style="font-size:64px;font-weight:900;letter-spacing:-.5px">Stream My Drone</span>
  </div>
  <div style="font-size:98px;line-height:1.04;font-weight:900;letter-spacing:-1px">${accent(esc(L.hookTitle))}</div>
  <div style="margin:22px 0 30px;font-size:54px;font-weight:700">${esc(L.hookSub)}</div>
  ${pills(33)}
</div>`),
  h0: header(0),
  h1: header(1),
  h2: header(2),
  payoff: png('payoff', `
<div class="abs" style="left:0;top:780px;width:1080px;height:840px;background:linear-gradient(rgba(0,0,0,0),rgba(0,0,0,.6) 30%,rgba(0,0,0,.6) 78%,rgba(0,0,0,0))"></div>
<div class="abs shadow" style="left:30px;right:30px;top:900px;text-align:center"><div style="font-size:104px;line-height:1.04;font-weight:900;letter-spacing:-1px;margin-bottom:40px">${accent(esc(L.payoff))}</div>${pills(36)}</div>`),
  cta: png('cta', `
<div class="abs" style="inset:0;background:rgba(0,0,0,.5)"></div>
<div class="abs" style="left:0;right:0;top:420px;text-align:center">
  <img src="file://${path.join(COMMON, 'icon.png')}" style="width:300px;height:300px;border-radius:68px;box-shadow:0 18px 60px rgba(0,0,0,.6)">
  <div class="shadow" style="margin-top:44px;font-size:96px;font-weight:900;letter-spacing:-1px">Stream My Drone</div>
  <div class="shadow" style="margin:18px 60px 30px;font-size:52px;font-weight:700;line-height:1.15">${esc(L.ctaTagline)}</div>
  ${pills(34)}
  <div style="margin-top:56px;display:flex;justify-content:center;gap:26px">
    ${badge(0)}${badge(1)}
  </div>
  <div class="shadow" style="margin-top:46px;font-size:40px;font-weight:600;opacity:.9">streammydrone.com</div>
</div>`),
};

// per-shot layers: device tag (whole shot), highlights (timed), ready chip
for (const [i, x] of SHOTS.entries()) {
  if (x.mode === 'full' || x.mode === 'still') continue;
  const tag = (x.tag === 'phone' ? ICON_PHONE + esc(L.tagPhone) : ICON_RC + esc(L.tagRc));
  const side = RTL ? `right:${1080 - (x.X + x.W) + 18}px` : `left:${x.X + 18}px`;
  let body = `<div class="tag" style="${side};top:${x.Y - 62}px">${tag}</div>`;
  if (x.chip) {
    body += `<div class="abs" style="left:0;right:0;top:${x.Y + x.H - 150}px;text-align:center"><span style="display:inline-block;background:#16A34A;border-radius:40px;padding:14px 34px;font-size:44px;font-weight:800;box-shadow:0 8px 30px rgba(0,0,0,.5)">${esc(L.chipReady)}</span></div>`;
  }
  x.staticPng = png(`shot${i}-static`, body);
  x.annPngs = (x.ann || []).map((a, k) => {
    const map = (sx, sy) => [x.X + (sx - x.crop[0]) * x.scale, x.Y + (sy - x.crop[1]) * x.scale];
    let el;
    if (a.ring) {
      const [cx, cy] = map(a.ring[0], a.ring[1]);
      const r = Math.max(60, a.ring[2] * x.scale);
      el = `<div class="ring" style="left:${cx - r}px;top:${cy - r}px;width:${2 * r}px;height:${2 * r}px"></div>`;
    } else {
      const [x0, y0] = map(a.box[0], a.box[1]);
      const [x1, y1] = map(a.box[2], a.box[3]);
      el = `<div class="box" style="left:${x0 - 6}px;top:${y0 - 6}px;width:${x1 - x0 + 12}px;height:${y1 - y0 + 12}px"></div>`;
    }
    const t0 = Math.max(0, (a.t[0] - x.ss) / x.speed);
    const t1 = Math.min(x.frames / FPS, (a.t[1] - x.ss) / x.speed);
    return { file: png(`shot${i}-ann${k}`, el), t0, t1 };
  });
}
const platformsPng = png('platforms', `
<div class="abs shadow" style="left:40px;right:40px;top:1588px;text-align:center">
  ${pills(32)}
  <div style="margin-top:12px;font-size:34px;font-weight:600;opacity:.92">${esc(L.platformsSub)}</div>
</div>`);
console.log(`rendered ${pngCount} PNG layers`);

// ---------- segments ----------
function mask(w, h, r = 40) {
  const f = path.join(TMP, `mask-${w}x${h}.png`);
  if (!fs.existsSync(f)) {
    const e = `if(gt(abs(X-${w / 2}+0.5),${w / 2 - r})*gt(abs(Y-${h / 2}+0.5),${h / 2 - r}),if(lte(hypot(abs(X-${w / 2}+0.5)-${w / 2 - r},abs(Y-${h / 2}+0.5)-${h / 2 - r}),${r}),255,0),255)`;
    execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', `color=black:s=${w}x${h}`, '-vf', `format=gray,geq=lum='${e}'`, '-frames:v', '1', f]);
  }
  return f;
}

const ENC = ['-c:v', 'libx264', '-preset', 'medium', '-crf', '16', '-pix_fmt', 'yuv420p', '-r', String(FPS), '-an'];
const segFiles = [];
for (const [i, x] of SHOTS.entries()) {
  const seg = path.join(TMP, `seg${String(i).padStart(2, '0')}.mp4`);
  segFiles.push(seg);
  const srcDur = (x.frames / FPS) * x.speed + 0.5;
  let args = ['-v', 'error', '-y', '-ss', String(x.ss), '-t', srcDur.toFixed(3), '-i', SRC[x.src]];
  if (x.mode === 'still') {
    const still = path.join(TMP, `still${i}.png`);
    execFileSync('ffmpeg', ['-v', 'error', '-y', '-ss', String(x.ss), '-i', SRC[x.src], '-frames:v', '1', still]);
    args = ['-v', 'error', '-y', '-loop', '1', '-framerate', String(FPS), '-i', still];
  }
  const [cx, cy, cw, ch] = x.crop;
  const base = `[0:v]setpts=(PTS-STARTPTS)/${x.speed.toFixed(5)},fps=${FPS}`;
  let fc;
  if (x.mode === 'still') {
    const [z0, z1] = x.zoom;
    fc = `[0:v]crop=${cw}:${ch}:${cx}:${cy},scale=2160:3840:flags=lanczos,` +
      `zoompan=z='${z0}+(${z1 - z0})*on/${x.frames}':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=1:s=1080x1920:fps=${FPS},setsar=1[v]`;
  } else if (x.mode === 'full') {
    fc = `${base},crop=${cw}:${ch}:${cx}:${cy},scale=1080:1920:flags=lanczos,setsar=1[v]`;
    if (x.ig) {
      args.push('-loop', '1', '-i', igPng);
      fc = `${base},crop=${cw}:${ch}:${cx}:${cy},scale=1080:1920:flags=lanczos[f];[f][1:v]overlay=0:0:shortest=1,setsar=1[v]`;
    }
  } else {
    args.push('-loop', '1', '-i', mask(x.W, x.H), '-loop', '1', '-i', x.staticPng);
    for (const a of x.annPngs) args.push('-loop', '1', '-i', a.file);
    fc = `${base},split[a][b];` +
      `[a]scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920,scale=270:480,gblur=sigma=10,scale=1080:1920,colorchannelmixer=rr=.38:gg=.38:bb=.38[bg];` +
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
const baseMp4 = path.join(TMP, 'base.mp4');
execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'concat', '-safe', '0', '-i', list, '-c', 'copy', baseMp4]);

// ---------- final: text layers + audio ----------
const s12 = SHOTS.find((x) => x.src === 'app' && x.ss === 146.0), s13 = SHOTS.find((x) => x.src === 'app' && x.ss === 181.0);
const timed = [
  [layers.hook, 0, bounds[1]],
  [layers.h0, bounds[1], bounds[2]],
  [layers.h1, bounds[2], bounds[3]],
  [layers.h2, bounds[3], bounds[4]],
  [platformsPng, s12.f0 / FPS, s13.f1 / FPS],
  [layers.payoff, bounds[4], bounds[5]],
  [layers.cta, bounds[5], END],
];
const fin = ['-v', 'error', '-y', '-i', baseMp4];
for (const [f] of timed) fin.push('-loop', '1', '-framerate', String(FPS), '-i', f);
let fc = '';
let prev = '0:v';
timed.forEach(([, a, b], k) => {
  const n = k + 1;
  const fadeIn = k === 0 ? '' : `fade=in:st=${a.toFixed(3)}:d=0.2:alpha=1,`;
  fc += `[${n}:v]format=rgba,${fadeIn}fade=out:st=${(b - 0.12).toFixed(3)}:d=0.12:alpha=1[t${n}];[${prev}][t${n}]overlay=0:0:shortest=1:enable='between(t,${a.toFixed(3)},${b.toFixed(3)})'[o${n}];`;
  prev = `o${n}`;
});
fc += `[${prev}]format=yuv420p[vout]`;
const videoOnly = path.join(TMP, 'video.mp4');
execFileSync('ffmpeg', [...fin, '-filter_complex', fc, '-map', '[vout]', '-frames:v', String(Math.round(END * FPS)),
  '-c:v', 'libx264', '-preset', 'slow', '-crf', '17', '-pix_fmt', 'yuv420p', '-r', String(FPS), '-an', videoOnly]);

// music bed: decoded, looped sample-exactly, quieter under the voice and up after it
const voEnd = paras[5].e;
const mix = path.join(TMP, 'mix.wav');
const vd = Math.round(VO_OFFSET * 1000);
execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', path.join(W, 'vo.mp3'), '-i', path.join(COMMON, 'music.mp3'), '-filter_complex',
  `[0:a]aresample=48000,aformat=channel_layouts=stereo,adelay=${vd}|${vd},apad[vo];` +
  `[1:a]aresample=48000,aformat=channel_layouts=stereo,aloop=loop=-1:size=${48000 * 20},` +
  `volume='if(lt(t,${(voEnd + 0.1).toFixed(2)}),0.16,0.16+0.2*min(1,(t-${(voEnd + 0.1).toFixed(2)})/0.6))':eval=frame,` +
  `afade=in:d=0.4,afade=out:st=${(END - 1.6).toFixed(2)}:d=1.6[mus];` +
  `[vo][mus]amix=inputs=2:duration=longest:normalize=0,atrim=0:${END.toFixed(3)},loudnorm=I=-14:TP=-1.5:LRA=11[a]`,
  '-map', '[a]', '-ar', '48000', '-c:a', 'pcm_s16le', mix]);

const final = path.join(OUT, `stream-my-drone-3-adim-${code}.mp4`);
execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', videoOnly, '-i', mix, '-map', '0:v', '-map', '1:a', '-c:v', 'copy',
  '-c:a', 'aac', '-b:a', '192k', '-shortest', '-movflags', '+faststart', final]);
console.log('done', final, END.toFixed(2) + 's');
