(() => {
  'use strict';
  // Instagram's own web Live API, called from inside the signed-in www.instagram.com page with
  // the page's own session, CSRF token and fb_dtsg, exactly as Live Producer calls it. Nothing
  // here reads a password, cookie value or anything but the Live responses below.
  //
  // One action per run. The app's evaluate call cannot await a promise on Android, so a run
  // starts the request, keeps its outcome under its token, and `poll` reads it later.
  //   create  {title, audience}  -> {state: 'ok', broadcastId, uploadUrl, account?}: account is
  //                                 the signed-in profile the page already holds (username, name,
  //                                 picture URL), shown in the app so the user sees who goes live
  //   start   {broadcastId}      -> {state: 'ok', live: true}
  //   end     {broadcastId}      -> {state: 'ok'}
  //   status  {broadcastId}      -> {state: 'ok', broadcastStatus}: Live Producer's heartbeat,
  //                                 which the app sends every few seconds to keep it alive
  //   comments {broadcastId, since} -> {state: 'ok', comments: [{id, name, message, at, avatar}]}: viewers'
  //                                 comments written after `since` (seconds), for the pilot's
  //                                 screen only; name is the commenter's @username and
  //                                 avatar the https address of their picture, or null
  //   poll                       -> the outcome of the run with that token, or {state: 'pending'}
  // Failures: {state: 'auth'} (sign-in or verification needed), {state: 'error', code}.
  const action = /*ACTION*/'';
  const token = /*TOKEN*/'';
  const input = /*INPUT*/{};
  const reply = value => JSON.stringify(value);
  if (window.top !== window || location.origin !== 'https://www.instagram.com' ||
      /^\/(accounts|auth_platform|challenge|checkpoint)(\/|$)/.test(location.pathname)) return reply({ state: 'blocked' });
  if (!token || !/^[A-Za-z0-9:_-]{8,80}$/.test(token)) return reply({ state: 'error', code: 'token' });

  const storeKey = Symbol.for('streammydrone.instagram.api');
  if (!(window[storeKey] instanceof Map)) window[storeKey] = new Map();
  const store = window[storeKey];
  if (action === 'poll') return reply(store.get(token) || { state: 'unknown' });
  // A token runs once: a lost callback or a second evaluate never sends a request twice.
  if (store.has(token)) return reply(store.get(token));
  if (store.size > 64) store.delete(store.keys().next().value);

  const id = value => (typeof value === 'string' || typeof value === 'number') && /^\d{5,30}$/.test(String(value)) ? String(value) : null;
  const module = name => { try { return window.require(name); } catch { return null; } };
  // Live Producer sends practice as MediaVisibility.REHEARSAL and public as DEFAULT; the page's
  // own constants win, the numbers seen on 2026-12-05 are the fallback.
  const visibilityFor = audience => {
    const constants = module('PolarisMediaConstants');
    const values = (constants && constants.MediaVisibility) || {};
    const pick = (value, fallback) => Number.isInteger(value) ? String(value) : fallback;
    return audience === 'PRACTICE' ? pick(values.REHEARSAL, '3') : audience === 'PUBLIC' ? pick(values.DEFAULT, '0') : null;
  };

  // A short fixed code for a failed answer; never Instagram's text.
  const failure = (statusCode, json, network) => {
    const message = json && typeof json.message === 'string' ? json.message : '';
    if ((json && json.require_login) || statusCode === 401 || /login_required|checkpoint_required|challenge_required/.test(message)) return { state: 'auth' };
    if (network) return { state: 'error', code: 'network' };
    if (/feedback_required|spam/.test(message)) return { state: 'error', code: 'blocked-by-instagram' };
    return { state: 'error', code: statusCode === 429 ? 'rate-limited' : statusCode >= 500 ? 'server' : `http-${statusCode || 0}` };
  };

  // Instagram's own request helper adds the same headers, CSRF token and fb_dtsg as Live Producer.
  const send = async (path, form) => {
    const ajax = module('PolarisInstajax');
    if (ajax && typeof ajax.post_UNTYPED === 'function' && typeof ajax.get_UNTYPED === 'function') {
      try {
        const json = form ? await ajax.post_UNTYPED(path, form) : await ajax.get_UNTYPED(path);
        return json && json.status === 'ok' ? { state: 'ok', json } : failure(json && json.statusCode, json, false);
      } catch (error) {
        return failure(error && error.statusCode, error && error.responseObject, !!(error && error.networkError));
      }
    }
    return sendDirectly(path, form);
  };

  // The same request without the helper, should Instagram rename it.
  const sendDirectly = async (path, form) => {
    const config = module('PolarisConfig');
    const cookie = (document.cookie.match(/(?:^|; )csrftoken=([^;]+)/) || [])[1];
    const csrf = (config && typeof config.getCSRFToken === 'function' && config.getCSRFToken()) || cookie;
    const appId = (config && typeof config.getIGAppID === 'function' && config.getIGAppID()) || '936619743392459';
    if (!csrf) return { state: 'auth' };
    const headers = {
      'X-CSRFToken': csrf,
      'X-IG-App-ID': String(appId),
      'X-Requested-With': 'XMLHttpRequest',
      'X-ASBD-ID': '359341',
      'X-IG-WWW-Claim': sessionStorage.getItem('www-claim-v2') || '0',
    };
    const revision = module('SiteData') && module('SiteData').server_revision;
    if (revision) headers['X-Instagram-AJAX'] = String(revision);
    let body;
    if (form) {
      const dtsg = module('DTSGInitialData') && module('DTSGInitialData').token;
      const fields = new URLSearchParams(form);
      if (dtsg) {
        fields.set('fb_dtsg', dtsg);
        fields.set('jazoest', '2' + Array.from(dtsg).reduce((sum, c) => sum + c.charCodeAt(0), 0));
      }
      headers['Content-Type'] = 'application/x-www-form-urlencoded';
      body = fields.toString();
    }
    let response;
    try {
      response = await fetch(path, { method: form ? 'POST' : 'GET', credentials: 'include', headers, body, redirect: 'manual' });
    } catch {
      return { state: 'error', code: 'network' };
    }
    if (response.type === 'opaqueredirect') return { state: 'auth' };
    let json = null;
    try { json = await response.json(); } catch {}
    return response.ok && json && json.status === 'ok' ? { state: 'ok', json } : failure(response.status, json, false);
  };

  const signedIn = () => {
    const config = module('PolarisConfig');
    if (!config || typeof config.getViewerId !== 'function') return true;
    try { return !!config.getViewerId(); } catch { return true; }
  };

  // The signed-in profile from the page's own viewer data: no request. Only these three fields.
  const account = () => {
    const config = module('PolarisConfig');
    let viewer = null;
    try { viewer = config && typeof config.getViewerData_DO_NOT_USE === 'function' ? config.getViewerData_DO_NOT_USE() : null; } catch {}
    if (!viewer || typeof viewer.username !== 'string' || !/^[A-Za-z0-9._]{1,30}$/.test(viewer.username)) return undefined;
    const fullName = typeof viewer.full_name === 'string' ? viewer.full_name.trim().slice(0, 64) : '';
    let picture;
    try {
      const url = new URL(viewer.profile_pic_url);
      if (url.protocol === 'https:' && !url.username && /(^|\.)(fbcdn\.net|cdninstagram\.com)$/.test(url.hostname)) picture = url.href;
    } catch {}
    return { username: viewer.username, fullName, picture };
  };

  const run = async () => {
    // A signed-out page has no viewer: sign in first, without asking Instagram anything.
    if (!signedIn()) return { state: 'auth' };
    if (action === 'create') {
      const title = typeof input.title === 'string' ? input.title.trim() : '';
      const visibility = visibilityFor(input.audience);
      if (!title || title.length > 100 || !visibility) return { state: 'error', code: 'input' };
      const result = await send('/api/v1/live/create/', {
        broadcast_message: title, internal_only: 'false', preview_height: '600', preview_width: '337',
        source_type: '203', visibility,
      });
      if (result.state !== 'ok') return result;
      const broadcastId = id(result.json.broadcast_id);
      const uploadUrl = typeof result.json.upload_url === 'string' ? result.json.upload_url : '';
      if (!broadcastId || !/^rtmps:\/\//.test(uploadUrl)) return { state: 'error', code: 'response' };
      return { state: 'ok', broadcastId, uploadUrl, account: account() };
    }
    const broadcastId = id(input.broadcastId);
    if (!broadcastId) return { state: 'error', code: 'input' };
    if (action === 'start') {
      const result = await send(`/api/v1/live/${broadcastId}/start/`, {});
      if (result.state !== 'ok') return result;
      const live = !!(result.json.media_id || (result.json.media && result.json.media.product_type === 'live'));
      return live ? { state: 'ok', live: true } : { state: 'error', code: 'response' };
    }
    if (action === 'end') {
      const result = await send(`/api/v1/live/${broadcastId}/end_broadcast/`, {});
      return result.state === 'ok' ? { state: 'ok' } : result;
    }
    if (action === 'status') {
      const result = await send(`/api/v1/live/${broadcastId}/heartbeat_and_get_viewer_count/`, {});
      if (result.state !== 'ok') return result;
      const status = typeof result.json.broadcast_status === 'string' && /^[a-z_]{1,32}$/.test(result.json.broadcast_status) ? result.json.broadcast_status : 'unknown';
      return { state: 'ok', broadcastStatus: status };
    }
    if (action === 'comments') {
      const since = Number.isInteger(input.since) && input.since > 0 ? input.since : 0;
      const result = await send(`/api/v1/live/${broadcastId}/get_comment/?last_comment_ts=${since}`);
      if (result.state !== 'ok') return result;
      const list = Array.isArray(result.json.comments) ? result.json.comments.slice(-50) : [];
      const comments = list.map(item => {
        if (!item || typeof item !== 'object') return null;
        const message = typeof item.text === 'string' ? item.text.trim().slice(0, 300) : '';
        const user = item.user && typeof item.user.username === 'string' && /^[A-Za-z0-9._]{1,30}$/.test(item.user.username) ? item.user.username : null;
        const at = Number.isFinite(item.created_at) && item.created_at > 0 ? Math.floor(item.created_at) : 0;
        // A numeric pk past 2^53 loses its last digits in JSON.parse: the time and name keep two
        // such comments apart.
        const commentId = id(item.pk_id) || id(typeof item.pk === 'string' ? item.pk : null) ||
          (Number.isFinite(item.pk) ? `${Math.round(item.pk)}-${at}-${user || ''}` : null);
        const picture = item.user && typeof item.user.profile_pic_url === 'string' ? item.user.profile_pic_url : '';
        const avatar = picture.startsWith('https://') && picture.length <= 2000 ? picture : null;
        return commentId && message ? { id: commentId, name: user, message, at, avatar } : null;
      }).filter(Boolean);
      return { state: 'ok', comments };
    }
    return { state: 'error', code: 'action' };
  };

  store.set(token, { state: 'pending' });
  run().then(result => store.set(token, result), () => store.set(token, { state: 'error', code: 'script' }));
  return reply({ state: 'pending' });
})();
