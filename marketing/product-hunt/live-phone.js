// A realistic phone showing the live broadcast, drawn for a given time `t` (seconds), so the same code makes the
// Product Hunt stills (gallery.html) and the animated video layer (video-layer.html). Names and comments are made up.
// Every screen is laid out at 1080x2376 and scaled down.
(function () {
  const HERE = document.currentScript.src.replace(/[^/]*$/, '');
  const ICO = (n) => `${HERE}../../mobile/ios/StreamMyDrone/Resources/Assets.xcassets/platform-${n}.imageset/platform-${n}.svg`;
  const APP = `${HERE}../../mobile/android/store-assets/promo-screenshots/source/raw/en-US/`;
  const LOGO = `${HERE}../../branding/streammydrone-play-store-512.png`;
  const BG = { youtube: '#FF0000', instagram: 'radial-gradient(circle at 30% 107%,#fdf497 0%,#fdf497 5%,#fd5949 45%,#d6249f 60%,#285AEB 90%)', facebook: '#0866FF', tiktok: '#000', twitch: '#9146FF', kick: '#53FC18', custom: '#5B57D9' };
  const LIVE = { youtube: '#FF0000', instagram: 'linear-gradient(90deg,#FF0069,#D300C5)', facebook: '#F3425F', tiktok: '#FE2C55' };
  const tile = (n, s) => `<i class="tile ${n}" style="width:${s}px;height:${s}px;border-radius:${s * 0.27}px;background:${BG[n]}"><img src="${ICO(n)}"></i>`;

  const PEOPLE = { Maya: '#F97316', Leo: '#0EA5E9', Jonas: '#22C55E', Nina: '#EC4899', Sam: '#8B5CF6', Priya: '#EAB308', Tom: '#14B8A6', Elif: '#EF4444', Diego: '#6366F1', Hana: '#F43F5E', You: '#64748B' };
  // [time, name, text]; a comment by "You" is typed letter by letter in the input field first
  const CHAT = {
    instagram: [[-9, 'Leo', 'just joined 👋'], [-6, 'Hana', 'those trees 🍂😍'], [-3.6, 'Tom', 'hello from Berlin!'], [-1.6, 'Maya', 'wow, what a view'], [0.7, 'Priya', 'is this live right now?'], [2.6, 'You', 'So beautiful! Where is this?'], [3.6, 'Jonas', 'fly over the river next 🙏'], [4.9, 'Nina', '😍😍😍'], [6.3, 'Diego', 'autumn from above 🔥'], [7.4, 'Sam', 'which drone is that?']],
    youtube: [[-8, 'Sam', 'here from the start'], [-5, 'Diego', 'picture is so smooth'], [-2.4, 'Elif', 'good morning everyone ☀️'], [0.4, 'Jonas', 'go a bit higher!'], [1.9, 'Nina', 'love the colours 🍁'], [3.1, 'Tom', 'how far can it fly?'], [4.4, 'Hana', '👏👏👏'], [5.6, 'Leo', 'turn left, over the hill'], [7, 'Maya', 'so calm 😌']],
    facebook: [[-8, 'Priya', 'Hi from Mumbai 👋'], [-5.5, 'Tom', 'What a morning'], [-2, 'Hana', 'Is that the old path?'], [0.9, 'Elif', 'Looks amazing ❤️'], [2.3, 'Sam', 'Can you show the hill?'], [3.7, 'Maya', 'Sharing this with dad'], [5.1, 'Diego', '🔥🔥'], [6.6, 'Nina', 'Beautiful place']],
    tiktok: [[-8, 'Nina', 'first 😎'], [-5, 'Leo', 'drone goals'], [-2.5, 'Sam', 'the light 😍'], [0.5, 'Diego', 'go lower go lower'], [1.7, 'Maya', 'hi from Lisbon 🇵🇹'], [3.2, 'Jonas', 'is it windy up there?'], [4.6, 'Priya', '🍂🍂🍂'], [6, 'Elif', 'don\'t stop!']],
    voice: [[-9, 'Leo', 'we can hear you 🎙️'], [-6, 'Maya', 'hi! sound is clear'], [-3.5, 'Tom', 'tell us about the valley'], [-1.4, 'Hana', 'nice commentary 😄'], [0.7, 'Priya', 'what\'s behind the hill?'], [2.6, 'You', 'Can you fly closer to the trees?'], [3.6, 'Jonas', '👏👏']],
  };
  const TYPE_CPS = 14;
  const ease = (x) => 1 - Math.pow(1 - Math.min(1, Math.max(0, x)), 3);

  const CSS = `
.ph{position:absolute;isolation:isolate}
.ph .scr{position:absolute;inset:0;overflow:hidden}
.ph .in{position:absolute;left:0;top:0;width:1080px;height:2376px;transform-origin:0 0;font-family:Inter,"Apple Color Emoji",sans-serif;color:#fff}
.ph .btn{position:absolute;background:linear-gradient(90deg,#20242c,#6d7684 60%,#2a2f39);border-radius:3px}
.ph .glare{position:absolute;inset:0;background:linear-gradient(112deg,rgba(255,255,255,.13) 0,rgba(255,255,255,.04) 22%,rgba(255,255,255,0) 22.3%);pointer-events:none}
.lv{position:absolute;inset:0;text-shadow:0 2px 10px rgba(0,0,0,.55)}
.lv .pic{position:absolute;inset:0;width:100%;height:100%;object-fit:cover}
.lv .sh1{position:absolute;left:0;right:0;top:0;height:460px;background:linear-gradient(rgba(0,0,0,.55),rgba(0,0,0,0))}
.lv .sh2{position:absolute;left:0;right:0;bottom:0;height:1300px;background:linear-gradient(rgba(0,0,0,0),rgba(0,0,0,.66))}
.stat{position:absolute;left:62px;right:54px;top:24px;height:56px;display:flex;align-items:center;font-size:38px;font-weight:600;letter-spacing:-.01em}
.stat svg{margin-left:14px}
.hole{position:absolute;left:510px;top:26px;width:60px;height:60px;border-radius:50%;background:radial-gradient(circle at 42% 38%,#27324a 0 14%,#05070b 34%)}
.lv .top{position:absolute;left:40px;right:40px;top:122px;display:flex;align-items:center;gap:22px}
.lv .av{flex:none;border-radius:50%;display:flex;align-items:center;justify-content:center;font-weight:700;text-shadow:none;overflow:hidden}
.lv .top b{display:block;font-size:44px;line-height:1.1;font-weight:700;letter-spacing:-.02em}
.lv .top small{display:flex;align-items:center;gap:12px;margin-top:6px;font-size:33px;font-weight:500;opacity:.92}
.lv .pill{height:66px;padding:0 24px;border-radius:16px;display:flex;align-items:center;gap:12px;font-size:36px;font-weight:700;text-shadow:none}
.lv .chat{position:absolute;left:40px;right:190px;bottom:226px;height:1000px;overflow:hidden;display:flex;flex-direction:column;justify-content:flex-end;-webkit-mask-image:linear-gradient(transparent,#000 34%)}
.lv .c{flex:none;display:flex;gap:22px;align-items:flex-start;padding:15px 0}
.lv .c p{line-height:1.24;letter-spacing:-.01em}
.lv .c b{display:block;font-weight:600;opacity:.82;font-size:.82em}
.lv .inp{position:absolute;left:40px;right:40px;bottom:78px;display:flex;align-items:center;gap:26px}
.lv .fld{flex:1;min-width:0;height:112px;border-radius:56px;border:3px solid rgba(255,255,255,.62);background:rgba(0,0,0,.28);display:flex;align-items:center;padding:0 40px;font-size:44px;white-space:nowrap;overflow:hidden}
.lv .fld.on{background:rgba(0,0,0,.55);border-color:#fff}
.lv .car{display:inline-block;width:5px;height:56px;margin-left:4px;background:#4DA3FF;border-radius:3px}
.lv .send{flex:none;width:108px;height:108px;border-radius:50%;background:#2F8BFF;display:flex;align-items:center;justify-content:center}
.lv .ht{position:absolute;font-size:96px;text-shadow:none;filter:drop-shadow(0 4px 10px rgba(0,0,0,.35))}
.tile{display:inline-flex;flex:none;align-items:center;justify-content:center}
.tile img{width:68%;height:68%;filter:brightness(0) invert(1)}
.tile.kick img{filter:none}
.pl{position:absolute;inset:0;background:#070a08}
.pl .pic{position:absolute;left:0;top:264px;width:1080px;height:1920px;object-fit:cover}
.pl .cut{position:absolute;inset:96px 0 0 0;background-size:1080px 2280px}
.pl .rec{position:absolute;left:611px;top:170px;width:27px;height:27px;border-radius:50%;background:#ff5c5c}
.hs{position:absolute;inset:0;background:#0f1318}
.hs h3{position:absolute;left:64px;top:190px;font-size:88px;font-weight:600;letter-spacing:-.03em}
.hs .r{position:absolute;left:48px;right:48px;border-radius:56px;background:#1c222b;padding:46px 50px;display:flex;align-items:center;justify-content:space-between;font-size:52px;font-weight:600}
.hs .r small{display:block;margin-top:12px;font-size:42px;font-weight:500;color:#9aa6b5}
.hs .sw{width:148px;height:84px;border-radius:42px;background:#20D7F1;position:relative}
.hs .sw:after{content:"";position:absolute;right:9px;top:9px;width:66px;height:66px;border-radius:50%;background:#04122f}`;
  const st = document.createElement('style'); st.textContent = CSS; document.head.appendChild(st);

  const status = (time) => `<div class="stat"><span>${time}</span><span style="flex:1"></span>
    <svg width="44" height="34" viewBox="0 0 22 17" fill="#fff"><rect x="0" y="11" width="4" height="6" rx="1"/><rect x="6" y="7.5" width="4" height="9.5" rx="1"/><rect x="12" y="4" width="4" height="13" rx="1"/><rect x="18" y="0" width="4" height="17" rx="1"/></svg>
    <svg width="66" height="34" viewBox="0 0 33 17"><rect x="1" y="1" width="27" height="15" rx="4.5" fill="none" stroke="#fff" stroke-opacity=".6" stroke-width="1.6"/><rect x="3.4" y="3.4" width="19" height="10.2" rx="2.6" fill="#fff"/><rect x="29.6" y="5.6" width="2.4" height="6" rx="1.2" fill="#fff" fill-opacity=".6"/></svg></div><div class="hole"></div>`;
  const avatar = (name, s) => `<span class="av" style="width:${s}px;height:${s}px;background:${PEOPLE[name] || Object.values(PEOPLE)[[...name].reduce((a, c) => a + c.codePointAt(0), 0) % 10]};font-size:${s * 0.44}px">${[...name][0]}</span>`;
  const pic = (img) => (img ? `<img class="pic" src="${img}">` : '');

  // What viewers see. o: {platform, chat, t, img, viewers, text (font scale), bar (show input)}
  function viewer(o) {
    const { platform = 'instagram', t = 0, text = 1, viewers = 214 } = o;
    const chat = o.lines || CHAT[o.chat || platform]; // o.lines and o.field: the same in another language
    const fs = 45 * text;
    const lines = chat.filter((c) => c[0] <= t).slice(-7).map((c, i, a) => {
      const k = i === a.length - 1 ? ease((t - c[0]) / 0.35) : 1;
      return `<div class="c" data-k="${k}" style="opacity:${k}">${avatar(c[1], 74 * text)}<p style="font-size:${fs}px"><b>${c[1]}</b>${c[2]}</p></div>`;
    }).join('');
    // the viewer's own comment while it is being typed
    const mine = chat.find((c) => c[1] === 'You');
    let field = `<span style="opacity:.85">${o.field || 'Comment…'}</span>`, typing = false;
    if (mine && t < mine[0]) {
      const letters = [...mine[2]];
      const n = Math.floor((t - (mine[0] - 0.35 - letters.length / TYPE_CPS)) * TYPE_CPS);
      if (n > 0) { typing = true; field = `${letters.slice(0, n).join('')}<i class="car"></i>`; }
    }
    let hearts = '';
    for (let k = -8; k < 40; k++) {
      const born = k * 0.42 + (k % 3) * 0.1, a = (t - born) / 2.6;
      if (a < 0 || a > 1) continue;
      const x = 905 + Math.sin(a * 7 + k * 1.7) * 46 + ((k * 37) % 50) - 25;
      hearts += `<span class="ht" style="left:${x}px;bottom:${250 + a * 1000}px;opacity:${Math.min(1, a * 8) * (1 - a) ** 0.7};transform:scale(${0.55 + Math.min(0.45, a * 2)}) rotate(${Math.sin(k * 2 + a * 4) * 14}deg)">${['❤️', '❤️', '😍', '❤️', '👏', '❤️', '🔥'][((k % 7) + 7) % 7]}</span>`;
    }
    const n = viewers + Math.max(0, Math.floor((t + 9) * 1.7));
    return `<div class="lv">${pic(o.img)}<div class="sh1"></div><div class="sh2"></div>${status('17:42')}
      <div class="top"><span class="av" style="width:104px;height:104px;border:4px solid #fff"><img src="${LOGO}" style="width:100%"></span><div><b>Drone Live</b><small>${tile(platform, 38)}${{ youtube: 'YouTube', instagram: 'Instagram', facebook: 'Facebook', tiktok: 'TikTok' }[platform]}</small></div>
      <span style="flex:1"></span><span class="pill" style="background:${LIVE[platform]}">LIVE</span><span class="pill" style="background:rgba(0,0,0,.5)"><svg width="42" height="32" viewBox="0 0 24 18"><path d="M12 1C6 1 2 6 1 9c1 3 5 8 11 8s10-5 11-8c-1-3-5-8-11-8z" fill="none" stroke="#fff" stroke-width="2.2"/><circle cx="12" cy="9" r="3.4" fill="#fff"/></svg>${n}</span></div>
      <div class="chat">${lines}</div>${hearts}
      <div class="inp"><div class="fld ${typing ? 'on' : ''}"><span>${field}</span></div>${typing
    ? '<span class="send"><svg width="52" height="52" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20V4M5 11l7-7 7 7"/></svg></span>'
    : '<svg width="92" height="84" viewBox="0 0 50 46"><path d="M25 42S4 29 4 15a10.5 10.5 0 0 1 21-3 10.5 10.5 0 0 1 21 3c0 14-21 27-21 27z" fill="none" stroke="#fff" stroke-width="3.6"/></svg>'}</div></div>`;
  }
  // new comments push the older ones up smoothly (needs layout, so it runs after the HTML is in place)
  const settle = (root) => root.querySelectorAll('.c').forEach((c) => { const k = +c.dataset.k; if (k < 1) c.style.marginBottom = `${-(1 - k) * c.offsetHeight}px`; });

  // The pilot's screen: the real app screenshot (live.jpg), its own picture replaced by `img`
  const rr = (x, y, w, h, r) => `M${x + r} ${y}h${w - 2 * r}a${r} ${r} 0 0 1 ${r} ${r}v${h - 2 * r}a${r} ${r} 0 0 1 ${-r} ${r}h${-(w - 2 * r)}a${r} ${r} 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a${r} ${r} 0 0 1 ${r} ${-r}z`;
  const CUT = [[0, 0, 1080, 168, 0], [32, 183, 256, 68, 34], [304, 183, 243, 68, 34], [563, 183, 180, 68, 34], [32, 267, 291, 68, 34],
    [934, 348, 124, 124, 62], [934, 474, 124, 124, 62], [934, 600, 124, 124, 62], [32, 1718, 1016, 368, 48], [0, 2088, 1080, 192, 0]].map((a) => rr(...a)).join('');
  const pilot = (o) => `<div class="pl">${pic(o.img)}<div class="cut" style="background-image:url(${APP}live.jpg);clip-path:path('${CUT}')"></div>${status('17:42')}</div>`;
  const shot = (o) => `<div class="pl" style="background:#0a0f17"><div class="cut" style="background-image:url(${APP}${o.raw}.jpg)"></div>${status('17:40')}</div>`;
  const hotspot = () => `<div class="hs">${status('17:39')}<h3>Mobile hotspot</h3>
    <div class="r" style="top:380px;background:#17303a"><span>On</span><span class="sw"></span></div>
    <div class="r" style="top:610px"><span>Network name<small>My phone</small></span></div>
    <div class="r" style="top:850px"><span>Password<small>••••••••••</small></span></div>
    <div class="r" style="top:1130px"><span>Connected devices<small style="color:#4ade80">● DJI controller</small></span><span style="color:#9aa6b5">1</span></div></div>`;
  const SCREENS = { viewer, pilot, shot, hotspot };

  // Fills `el` (an absolutely placed .ph) with a phone of screen width o.w
  function phone(el, o) {
    const w = o.w, s = w / 1080, h = Math.round(2376 * s), b = Math.max(5, w * 0.026), r = w * 0.115;
    el.classList.add('ph');
    el.style.width = `${w}px`; el.style.height = `${h}px`;
    const rim = `0 0 0 ${b}px #07090d,0 0 0 ${b + w * 0.007}px #8a93a1,0 0 0 ${b + w * 0.014}px #2b303a,0 0 0 ${b + w * 0.017}px #596270,0 ${w * 0.1}px ${w * 0.22}px ${b}px rgba(0,0,0,.6)`;
    const bx = b + w * 0.017;
    el.innerHTML = `<span class="btn" style="right:${-bx - w * 0.009}px;top:${h * 0.2}px;width:${w * 0.02}px;height:${h * 0.1}px"></span><span class="btn" style="right:${-bx - w * 0.009}px;top:${h * 0.34}px;width:${w * 0.02}px;height:${h * 0.06}px"></span>
      <div style="position:absolute;inset:0;border-radius:${r}px;box-shadow:${rim}"></div><div class="scr" style="border-radius:${r}px"><div class="in" style="transform:scale(${s})">${SCREENS[o.screen || 'viewer'](o)}</div>${o.glare === false ? '' : '<div class="glare"></div>'}</div>`;
    settle(el);
  }
  window.LivePhone = { phone, viewer, settle, tile, BG };
}());
