// Runs generated production JS with synthetic responses. No network or browser is used.
import fs from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';

import path from 'node:path';
const fixture = process.argv[2] ?? 'app/build/test-fixtures/fetch-lifecycle.js';
const script = fs.readFileSync(fixture, 'utf8');
const auth = fs.readFileSync(path.join(path.dirname(fixture), 'auth-lifecycle.js'), 'utf8');
const firstPageScript = fs.readFileSync(path.join(path.dirname(fixture), 'first-page.js'), 'utf8');
const origin = new URL(script.split('\n', 1)[0].replace(/^\/\/ Origin: /, '')).origin;
const firstPage = origin + '/forum/tracker.php?nm=x';
const normalHtml = '<html><body><a href="login.php?logout">Logout</a><form action="tracker.php"><table id="tor-tbl"></table></form></body></html>';
const deferred = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
};
const flush = async () => { for (let i = 0; i < 4; i++) await new Promise(setImmediate); };

function harness() {
  let clock = 0, timerId = 0;
  const timers = new Map(), events = [], signals = [];
  const state = { parsed: 0, requests: 0, rows: [] };
  const response = (html = normalHtml, headers = {}, body) => ({
    ok: true, status: 200,
    url: firstPage + '&start=50',
    headers: { get: name => headers[name] ?? (name === 'content-type' ? 'text/html' : null) },
    arrayBuffer: body ?? (() => { clock += 30; return Promise.resolve(new TextEncoder().encode(html).buffer); }),
  });
  let handler = url => { clock += 20; return Promise.resolve({ ...response(), url }); };
  const context = {
    URL, AbortController, TextDecoder, Uint8Array,
    location: { href: firstPage },
    performance: { now: () => clock },
    setTimeout: fn => { timers.set(++timerId, fn); return timerId; },
    clearTimeout: id => timers.delete(id),
    fetch: (url, options) => { state.requests++; signals.push(options.signal); return handler(url, options); },
    DOMParser: class {
      parseFromString(html) {
        state.parsed++; clock += 7;
        const links = html.includes('href="login.php?logout"') ? [{ getAttribute: () => 'login.php?logout' }] : [];
        return { documentElement: { outerHTML: html }, body: { textContent: html },
          querySelectorAll: selector => selector === 'a[href]' ? links : selector === 'tr' ? state.rows : [] };
      }
    },
    RuTrackerSearchBridge: {
      onPageResults: (...args) => events.push(['results', ...args]),
      onPageMetrics: (...args) => events.push(['metrics', ...args]),
      onPageError: (...args) => events.push(['error', ...args]),
      onChallenge: (...args) => events.push(['challenge', ...args]),
      onComplete: (...args) => events.push(['complete', ...args]),
    },
  };
  context.window = context;
  vm.createContext(context);
  return {
    context, events, signals, state, response,
    fetch: fn => { handler = fn; },
    run: (id = 'run-A', source = script) => vm.runInContext(source.replaceAll('run-A', id), context),
    cancel: id => context.__ruTrackerFetchCancel(id),
    timeout: () => { for (const fn of [...timers.values()]) fn(); },
  };
}

// Success: sequential fetches, distinct deterministic network/body and DOM/JS timings.
{
  const h = harness(); h.run(); await flush();
  assert.equal(h.state.requests, 2);
  assert.equal(h.events.filter(x => x[0] === 'results').length, 2);
  assert.equal(h.events.filter(x => x[0] === 'complete').length, 1);
  for (const event of h.events.filter(x => x[0] === 'metrics')) {
    assert.equal(event[2], 50); assert.equal(event[3], 7); assert.ok(event[4] > 0);
  }
}
// Cancellation while waiting for headers, even if a mocked transport ignores abort.
{
  const h = harness(), pending = deferred(); h.fetch(() => pending.promise);
  h.run(); h.cancel('run-A'); assert.equal(h.signals[0].aborted, true);
  pending.resolve(h.response()); await flush();
  assert.equal(h.state.parsed, 0); assert.deepEqual(h.events, []); assert.equal(h.state.requests, 1);
}
// Cancellation during body download must not proceed to DOMParser or callbacks.
{
  const h = harness(), body = deferred(); h.fetch(() => Promise.resolve(h.response(normalHtml, {}, () => body.promise)));
  h.run(); await flush(); h.cancel('run-A');
  body.resolve(new TextEncoder().encode(normalHtml).buffer); await flush();
  assert.equal(h.state.parsed, 0); assert.deepEqual(h.events, []);
}
// A fresh run cancels the old run; a delayed scoped cancel must not stop the fresh run.
{
  const h = harness(), old = deferred(), fresh = deferred(); let calls = 0;
  h.fetch(url => ++calls === 1 ? old.promise : calls === 2 ? fresh.promise : Promise.resolve({ ...h.response(), url }));
  h.run('run-A'); h.run('run-B');
  assert.equal(h.signals[0].aborted, true);
  h.cancel('run-A'); assert.equal(h.signals[1].aborted, false);
  old.resolve(h.response()); await flush(); assert.deepEqual(h.events, []);
  fresh.resolve(h.response()); await flush();
  assert.equal(h.events.filter(x => x[0] === 'results').length, 2);
  assert.ok(h.events.every(x => x[1] === 'run-B'));
}
// Cloudflare response headers pause the run before parsing or fetching another page.
{
  const h = harness(); h.fetch(() => Promise.resolve(h.response('', { 'cf-mitigated': 'challenge' })));
  h.run(); await flush();
  assert.equal(h.state.parsed, 0); assert.equal(h.state.requests, 1);
  assert.deepEqual(h.events.map(x => x[0]), ['challenge']);
}
// An HTML challenge without a special response header follows the same pause path.
{
  const h = harness(); h.fetch(() => Promise.resolve(h.response('<html><title>Just a moment...</title><form id="challenge-form"></form></html>')));
  h.run(); await flush();
  assert.equal(h.state.requests, 1); assert.deepEqual(h.events.map(x => x[0]), ['challenge']);
}
// A real timeout/error stops the queue, whereas intentional cancellation is silent.
{
  const h = harness();
  h.fetch((url, options) => new Promise((resolve, reject) => options.signal.addEventListener('abort', () => reject(new Error('aborted')))));
  h.run(); h.timeout(); await flush();
  assert.equal(h.state.requests, 1); assert.deepEqual(h.events.map(x => x[0]), ['error']);
}
// Guest search pages may include a real empty results table.
{
  const h = harness(); h.fetch(() => Promise.resolve(h.response(normalHtml.replace('login.php?logout', 'login.php'))));
  h.run(); await flush();
  assert.equal(h.state.requests, 1); assert.deepEqual(h.events.map(x => x[0]), ['challenge']);
  assert.match(h.events[0][3], /войти/);
}
// A WebView without AbortController must never infer a verified session from cookies alone.
for (const loggedIn of [true, false]) {
  const h = harness();
  h.context.AbortController = undefined;
  h.context.location = new URL(origin + '/forum/login.php');
  h.context.document = new h.context.DOMParser().parseFromString(loggedIn ? normalHtml : '<html></html>');
  const state = JSON.parse(vm.runInContext(auth, h.context));
  assert.equal(!!state.manualVerification, loggedIn);
  assert.equal(!!state.sessionVerified, false);
  assert.equal(h.state.requests, 0);
}
// A protected session probe must request visible manual verification once, even after the retry interval.
for (const [html, headers] of [['', { 'cf-mitigated': 'challenge' }], ['<div id="challenge-stage"></div>', {}], ['<input name="captcha">', {}]]) {
  const h = harness();
  h.context.location = new URL(origin + '/forum/index.php');
  h.context.document = new h.context.DOMParser().parseFromString(normalHtml);
  h.fetch(async () => h.response(html, headers));
  const inspect = () => JSON.parse(vm.runInContext(auth, h.context));
  assert.equal(inspect().verifyingSession, true);
  await flush();
  h.context.__ruTorrentAuthVerification.started = 0;
  assert.equal(inspect().manualVerification, true);
  assert.equal(inspect().sessionVerified, false);
  assert.equal(h.state.requests, 1);
}
// An interrupted page cannot also complete the run or discard earlier callbacks.
{
  const h = harness();
  h.fetch(async () => {
    if (h.state.requests === 2) throw new Error('offline');
    return h.response();
  });
  h.run(); await flush();
  assert.deepEqual(h.events.map(x => x[0]), ['results', 'metrics', 'error']);
}
// The final URL must still identify the requested page. Both byte sequences below are
// invalid UTF-8. URLSearchParams alone would replace distinct Russian letters with U+FFFD.
const russian = script.replaceAll('?nm=x', '?nm=%DF+%E8&o=10&f%5B%5D=-1');
const equivalent = url => origin + '/forum/tracker.php?f[]=-1&start=' +
  new URL(url).searchParams.get('start') + '&nm=%df%20%e8&o=10#results';
{
  const h = harness();
  h.fetch(async url => ({ ...h.response(), url: equivalent(url) }));
  h.run('run-A', russian); await flush();
  assert.deepEqual(h.events.map(e => e[0]), ['results', 'metrics', 'results', 'metrics', 'complete']);
}
for (const wrongUrl of [
  url => url.replace('&start=50', ''),
  url => url.replace('start=50', 'start=100'),
  url => url.replace('%df', '%de'),
  url => url.replace('o=10', 'o=1'),
  url => url.replace('f[]=-1', 'f[]=1105'),
  url => url.replace('#results', '&start=0'),
  () => 'https://other.invalid/cdn-cgi/challenge-platform/x',
]) {
  const h = harness();
  h.fetch(async url => ({ ...h.response(), url: wrongUrl(equivalent(url)) }));
  h.run('run-A', russian); await flush();
  assert.equal(h.state.requests, 1);
  assert.deepEqual(h.events.map(e => e[0]), ['error']);
}
// A redirect back to the first page after one successful fetch must not report completion.
{
  const h = harness();
  h.fetch(async url => ({ ...h.response(), url: h.state.requests === 1 ? url : firstPage }));
  h.run(); await flush();
  assert.deepEqual(h.events.map(e => e[0]), ['results', 'metrics', 'error']);
}
// A same-site verification path can arrive without a challenge header or HTML markers.
{
  const h = harness();
  h.fetch(async () => ({ ...h.response('', { 'content-type': 'text/plain' }),
    url: origin + '/cdn-cgi/challenge-platform/h/orchestrate/x' }));
  h.run(); await flush();
  assert.equal(h.state.parsed, 0);
  assert.deepEqual(h.events.map(e => e[0]), ['challenge']);
  assert.equal(h.events[0][2], firstPage + '&start=50');
  assert.match(h.events[0][3], /Cloudflare/);
}
// Check the login document before matching search parameters on a redirect.
{
  const h = harness();
  h.fetch(async () => ({ ...h.response('<input name="login_username"><input name="captcha">'),
    url: origin + '/forum/login.php' }));
  h.run(); await flush();
  assert.deepEqual(h.events.map(e => e[0]), ['challenge']);
  assert.match(h.events[0][3], /Войдите.*капчу/);
}
// The source title has its own date. Fetched DOM documents may expose only textContent.
for (const date of ['04.12.2026 12:45', '10-Ноя-26', 'Вчера 13:15', '']) {
  const h = harness();
  const title = 'Фильм 15.01.2005 WEB-DL 1080p';
  const row = { textContent: title + ' 1 GB ' + date, cells: [{ textContent: title }, { textContent: date }] };
  const link = (href, textContent) => ({ getAttribute: () => href, textContent, closest: () => row });
  row.querySelector = s => s.includes('dl.php') ? link('dl.php?t=42', '1 GB') : null;
  row.querySelectorAll = s => s.includes('viewtopic') ? [link('viewtopic.php?t=42', title)] : [];
  h.state.rows.push(row);
  h.run(); await flush();
  assert.equal(h.events[0][0], 'results');
  assert.equal(JSON.parse(h.events[0][3])[0].addedDate, date);
}
// A probe must still report session problems while the document is loading.
for (const [readyState, html, problem, scan] of [
  ['loading', normalHtml, /^$/, false],
  ['loading', '<input name="captcha">', /капчу/, false],
  ['complete', '<input name="login_username">', /войти/i, false],
  ['interactive', normalHtml, /^$/, true],
]) {
  const selectors = [];
  const location = new URL(firstPage);
  const document = {
    readyState, documentElement: { outerHTML: html }, body: { textContent: '' },
    querySelectorAll(selector) {
      selectors.push(selector);
      return selector === 'a[href]' && html === normalHtml ? [{ getAttribute: () => 'login.php?logout' }] : [];
    },
  };
  const result = JSON.parse(vm.runInNewContext(firstPageScript, { document, location, window: { location }, URL }));
  assert.equal(result.pageUrl, firstPage);
  assert.equal(result.ready, readyState !== 'loading');
  assert.match(result.sessionProblem, problem);
  assert.equal(selectors.includes('tr'), scan);
  assert.equal(selectors.some(s => s.includes('start=')), scan);
}
console.log('PASS: 33 generated-JS lifecycle scenarios; synthetic responses only, no network.');
