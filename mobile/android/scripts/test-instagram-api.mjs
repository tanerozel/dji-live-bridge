import { readFileSync } from 'node:fs';
import { Script, createContext } from 'node:vm';
import test from 'node:test';
import assert from 'node:assert/strict';

const source = readFileSync(new URL('../app/src/main/assets/instagram-api.js', import.meta.url), 'utf8');
const UPLOAD = 'rtmps://edgetee-upload-ist2-1.xx.fbcdn.net:443/rtmp/1234567890?s_bl=1&a=AbC';

/** A signed-in www.instagram.com page whose Instagram modules answer as on 2026-12-05. */
function page({ viewer = '42', pathname = '/', answer = () => ({ status: 'ok' }), helper = true, constants = true, viewerData } = {}) {
  const calls = [];
  const fetches = [];
  const modules = {
    PolarisConfig: { getViewerId: () => viewer, getCSRFToken: () => 'csrf', getIGAppID: () => '936619743392459',
      ...(viewerData ? { getViewerData_DO_NOT_USE: () => viewerData } : {}) },
    SiteData: { server_revision: 1 },
    DTSGInitialData: { token: 'dtsg' },
    ...(constants ? { PolarisMediaConstants: { MediaVisibility: { DEFAULT: 0, REHEARSAL: 3, CLOSE_FRIENDS: 5 } } } : {}),
    ...(helper ? { PolarisInstajax: {
      post_UNTYPED: async (path, body) => { calls.push({ method: 'POST', path, body }); return answer(path, body); },
      get_UNTYPED: async path => { calls.push({ method: 'GET', path }); return answer(path); },
    } } : {}),
  };
  const window = { require: name => { if (!(name in modules)) throw new Error('missing'); return modules[name]; } };
  window.top = window;
  const context = createContext({
    window, location: { origin: 'https://www.instagram.com', pathname },
    document: { cookie: 'csrftoken=csrf; other=1' },
    sessionStorage: { getItem: () => null },
    URLSearchParams, URL,
    fetch: async (path, init) => {
      fetches.push({ path, init });
      const json = answer(path);
      return { type: 'basic', ok: true, status: 200, json: async () => json };
    },
  });
  const run = (action, token, input = {}) => JSON.parse(new Script(source.replace("/*ACTION*/''", JSON.stringify(action))
    .replace("/*TOKEN*/''", JSON.stringify(token)).replace('/*INPUT*/{}', JSON.stringify(input))).runInContext(context));
  const settle = () => new Promise(resolve => setImmediate(resolve));
  return { calls, fetches, run, settle };
}

const createAnswer = path => path === '/api/v1/live/create/' ? { status: 'ok', broadcast_id: 1485217853002609, upload_url: UPLOAD } : { status: 'ok' };

test('create sends Live Producer\'s request with the practice audience and answers by poll', async () => {
  const p = page({ answer: createAnswer });
  assert.deepEqual(p.run('create', 'create-token-1', { title: 'My flight', audience: 'PRACTICE' }), { state: 'pending' });
  await p.settle();
  assert.deepEqual(p.run('poll', 'create-token-1'), { state: 'ok', broadcastId: '1485217853002609', uploadUrl: UPLOAD });
  assert.equal(p.calls.length, 1);
  assert.equal(p.calls[0].path, '/api/v1/live/create/');
  assert.equal(p.calls[0].body.broadcast_message, 'My flight');
  assert.equal(p.calls[0].body.visibility, '3');
  assert.equal(p.calls[0].body.source_type, '203');
});

test('public uses Instagram\'s DEFAULT visibility, also without the page constants', async () => {
  for (const constants of [true, false]) {
    const p = page({ answer: createAnswer, constants });
    p.run('create', 'create-public-1', { title: 'My flight', audience: 'PUBLIC' });
    await p.settle();
    assert.equal(p.calls[0].body.visibility, '0');
  }
});

test('a token runs once: a repeated evaluate never sends a second request', async () => {
  const p = page({ answer: createAnswer });
  p.run('create', 'create-token-2', { title: 'My flight', audience: 'PRACTICE' });
  p.run('create', 'create-token-2', { title: 'My flight', audience: 'PRACTICE' });
  await p.settle();
  p.run('create', 'create-token-2', { title: 'My flight', audience: 'PRACTICE' });
  await p.settle();
  assert.equal(p.calls.length, 1);
});

test('a signed-out page asks for sign-in without sending anything', async () => {
  const p = page({ viewer: null, answer: createAnswer });
  p.run('create', 'create-token-3', { title: 'My flight', audience: 'PRACTICE' });
  await p.settle();
  assert.deepEqual(p.run('poll', 'create-token-3'), { state: 'auth' });
  assert.equal(p.calls.length, 0);
});

test('sign-in, checkpoint and other origins are never used', () => {
  for (const pathname of ['/accounts/login/', '/challenge/1/', '/checkpoint/']) {
    const p = page({ pathname });
    assert.deepEqual(p.run('create', 'create-token-4', { title: 'x', audience: 'PRACTICE' }), { state: 'blocked' });
    assert.equal(p.calls.length, 0);
  }
});

test('Instagram\'s errors become fixed codes; its text never leaves the page', async () => {
  const cases = [
    [{ statusCode: 400, responseObject: { status: 'fail', message: 'login_required' } }, { state: 'auth' }],
    [{ statusCode: 400, responseObject: { status: 'fail', message: 'checkpoint_required' } }, { state: 'auth' }],
    [{ statusCode: 400, responseObject: { status: 'fail', message: 'feedback_required: secret text' } }, { state: 'error', code: 'blocked-by-instagram' }],
    [{ statusCode: 500, responseObject: { status: 'fail', message: 'Something private' } }, { state: 'error', code: 'server' }],
    [{ statusCode: 429 }, { state: 'error', code: 'rate-limited' }],
    [{ networkError: true }, { state: 'error', code: 'network' }],
  ];
  for (const [error, expected] of cases) {
    const p = page({ answer: () => { throw error; } });
    p.run('start', 'start-token-1', { broadcastId: '1485217853002609' });
    await p.settle();
    assert.deepEqual(p.run('poll', 'start-token-1'), expected);
  }
});

test('bad input is refused before any request', async () => {
  const p = page({ answer: createAnswer });
  for (const [action, input] of [['create', { title: '', audience: 'PRACTICE' }], ['create', { title: 'x', audience: 'FRIENDS' }],
    ['create', { title: 'x'.repeat(101), audience: 'PRACTICE' }], ['start', { broadcastId: '12/../1' }], ['end', {}], ['status', { broadcastId: 'abc' }]]) {
    const token = `bad-${action}-${p.calls.length}-${Math.random().toString(36).slice(2, 8)}`;
    p.run(action, token, input);
    await p.settle();
    assert.deepEqual(p.run('poll', token), { state: 'error', code: 'input' });
  }
  assert.equal(p.calls.length, 0);
});

test('a create answer without an RTMPS ingest is not accepted', async () => {
  const p = page({ answer: () => ({ status: 'ok', broadcast_id: 1485217853002609, upload_url: 'https://example.com/x' }) });
  p.run('create', 'create-token-5', { title: 'My flight', audience: 'PRACTICE' });
  await p.settle();
  assert.deepEqual(p.run('poll', 'create-token-5'), { state: 'error', code: 'response' });
});

test('start confirms only a live media; status reports Instagram\'s broadcast status', async () => {
  const p = page({ answer: path => path.endsWith('/start/') ? { status: 'ok', media_id: '1_2', media: { product_type: 'live' } } :
    { status: 'ok', broadcast_status: 'active' } });
  p.run('start', 'start-token-2', { broadcastId: '1485217853002609' });
  p.run('status', 'status-token-1', { broadcastId: '1485217853002609' });
  p.run('end', 'end-token-1', { broadcastId: '1485217853002609' });
  await p.settle();
  assert.deepEqual(p.run('poll', 'start-token-2'), { state: 'ok', live: true });
  assert.deepEqual(p.run('poll', 'status-token-1'), { state: 'ok', broadcastStatus: 'active' });
  assert.deepEqual(p.run('poll', 'end-token-1'), { state: 'ok' });
  assert.deepEqual(p.calls.map(c => c.path), ['/api/v1/live/1485217853002609/start/',
    '/api/v1/live/1485217853002609/heartbeat_and_get_viewer_count/', '/api/v1/live/1485217853002609/end_broadcast/']);
});

test('without Instagram\'s request helper the page\'s own CSRF token and fb_dtsg are sent', async () => {
  const p = page({ helper: false, answer: createAnswer });
  p.run('create', 'create-token-6', { title: 'My flight', audience: 'PRACTICE' });
  await p.settle(); await p.settle();
  assert.equal(p.run('poll', 'create-token-6').state, 'ok');
  const { path, init } = p.fetches[0];
  assert.equal(path, '/api/v1/live/create/');
  assert.equal(init.method, 'POST');
  assert.equal(init.headers['X-CSRFToken'], 'csrf');
  assert.match(init.body, /fb_dtsg=dtsg/);
  assert.match(init.body, /jazoest=2\d+/);
});

test('an unknown token polls as unknown, never as a result of another run', () => {
  const p = page();
  assert.deepEqual(p.run('poll', 'never-started-1'), { state: 'unknown' });
  assert.deepEqual(p.run('poll', 'x'), { state: 'error', code: 'token' });
});

test('create names the signed-in account from the page\'s viewer data, and nothing else of it', async () => {
  const viewerData = { username: 'drone.pilot_1', full_name: '  Drone Pilot  ', profile_pic_url: 'https://instagram.fist1-1.fna.fbcdn.net/v/p.jpg?oe=1',
    biography: 'private', has_phone_number: true, fbid: '1' };
  const p = page({ answer: createAnswer, viewerData });
  p.run('create', 'create-account-1', { title: 'My flight', audience: 'PRACTICE' });
  await p.settle();
  assert.deepEqual(p.run('poll', 'create-account-1').account,
    { username: 'drone.pilot_1', fullName: 'Drone Pilot', picture: 'https://instagram.fist1-1.fna.fbcdn.net/v/p.jpg?oe=1' });
  assert.equal(p.calls.length, 1);
});

test('an odd username or a picture off Instagram\'s CDN is left out', async () => {
  for (const [viewerData, expected] of [
    [{ username: 'bad name<', profile_pic_url: 'https://x.fbcdn.net/p.jpg' }, undefined],
    [{ username: 'pilot', profile_pic_url: 'https://evil.example/fbcdn.net.jpg' }, { username: 'pilot', fullName: '' }],
    [{ username: 'pilot', profile_pic_url: 'http://x.fbcdn.net/p.jpg' }, { username: 'pilot', fullName: '' }],
  ]) {
    const p = page({ answer: createAnswer, viewerData });
    p.run('create', 'create-account-2', { title: 'My flight', audience: 'PRACTICE' });
    await p.settle();
    assert.deepEqual(p.run('poll', 'create-account-2').account, expected);
  }
});
