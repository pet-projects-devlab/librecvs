// Renders a site page to PNG in headless Edge (or Chrome) over the DevTools protocol; nothing is installed.
// Usage: node site/render.mjs <page.html> <out-dir>
// Writes desktop-light, desktop-dark, mobile-light and mobile-dark PNGs of the whole page and fails when an image is
// broken, the page scrolls sideways, an in-page link has no target, or the page asks another site for anything.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { pathToFileURL } from 'node:url';

const [page, outDir] = process.argv.slice(2);
if (!page || !outDir) { console.error('usage: node site/render.mjs <page.html> <out-dir>'); process.exit(2); }
const url = pathToFileURL(path.resolve(page)).href;
fs.mkdirSync(outDir, { recursive: true });
const views = [
  { name: 'desktop-light', width: 1280, height: 900, mobile: false, scheme: 'light' },
  { name: 'desktop-dark', width: 1280, height: 900, mobile: false, scheme: 'dark' },
  { name: 'mobile-light', width: 390, height: 800, mobile: true, scheme: 'light' },
  { name: 'mobile-dark', width: 390, height: 800, mobile: true, scheme: 'dark' },
];
const browser = [`${process.env['ProgramFiles(x86)']}\\Microsoft\\Edge\\Application\\msedge.exe`,
  `${process.env.ProgramFiles}\\Microsoft\\Edge\\Application\\msedge.exe`,
  `${process.env.ProgramFiles}\\Google\\Chrome\\Application\\chrome.exe`].find((p) => fs.existsSync(p));
if (!browser) throw new Error('neither Edge nor Chrome is installed');
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'site-render-'));
const child = spawn(browser, ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run',
  '--disable-extensions', '--hide-scrollbars', '--disable-gpu', 'about:blank'], { stdio: ['ignore', 'ignore', 'pipe'] });
const failures = [];
const watchdog = setTimeout(() => { console.error('no answer from the browser'); child.kill(); process.exit(2); }, 90000);
try {
  const address = await new Promise((resolve, reject) => {
    let said = '';
    child.stderr.on('data', (d) => { said += d; const m = said.match(/DevTools listening on (ws:\/\/\S+)/); if (m) resolve(m[1]); });
    child.on('exit', (code) => reject(new Error(`the browser exited with ${code}`)));
    setTimeout(() => reject(new Error('the browser did not name its DevTools address')), 30000);
  });
  const ws = new WebSocket(address);
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Error('no connection to the browser')); });
  let last = 0;
  const waiting = new Map(), listeners = new Set();
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (!m.id) { for (const l of listeners) l(m); return; }
    const w = waiting.get(m.id);
    waiting.delete(m.id);
    if (m.error) w.reject(new Error(`${w.method}: ${m.error.message}`)); else w.resolve(m.result);
  };
  const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
    waiting.set(++last, { resolve, reject, method });
    ws.send(JSON.stringify({ id: last, method, params, sessionId }));
  });
  const { targetId } = await send('Target.createTarget', { url: 'about:blank', newWindow: true });
  const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const call = (method, params) => send(method, params, sessionId);
  await call('Page.enable');
  await call('Runtime.enable');
  await call('Network.enable');
  const asked = new Set();
  listeners.add((m) => {
    if (m.sessionId === sessionId && m.method === 'Network.requestWillBeSent' && !/^(file|data|about):/.test(m.params.request.url)) asked.add(m.params.request.url);
  });
  for (const v of views) {
    await call('Emulation.setDeviceMetricsOverride', { width: v.width, height: v.height, deviceScaleFactor: 1, mobile: v.mobile });
    await call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: v.scheme }] });
    const loaded = new Promise((resolve) => {
      const l = (m) => { if (m.method === 'Page.loadEventFired' && m.sessionId === sessionId) { listeners.delete(l); resolve(); } };
      listeners.add(l);
    });
    await call('Page.navigate', { url });
    await loaded;
    const r = (await call('Runtime.evaluate', { awaitPromise: true, returnByValue: true, expression: `(async () => {
      await document.fonts.ready;
      // A lazy image below the window never loads by itself, and its decode() would wait for ever.
      for (const i of document.images) i.loading = 'eager';
      await Promise.all([...document.images].map((i) => i.decode().catch(() => {})));
      const vw = document.documentElement.clientWidth;
      return { vw, width: document.documentElement.scrollWidth, height: document.documentElement.scrollHeight,
        broken: [...document.images].filter((i) => !i.complete || !i.naturalWidth).map((i) => i.getAttribute('src')),
        dead: [...document.querySelectorAll('a[href^="#"]')].filter((a) => !document.getElementById(a.getAttribute('href').slice(1))).map((a) => a.getAttribute('href')),
        fonts: [...document.fonts].filter((f) => f.status !== 'loaded').map((f) => f.family + ' ' + f.status),
        sticksOut: [...document.querySelectorAll('body *')].filter((e) => { if (e.closest('pre, .scroll') || e.ownerSVGElement) return false; const b = e.getBoundingClientRect(); return b.width > 0 && (b.right > vw + 0.5 || b.left < -0.5); })
          .map((e) => e.tagName.toLowerCase() + '.' + e.className + ' right=' + Math.round(e.getBoundingClientRect().right)).slice(0, 8) };
    })()` })).result.value;
    if (r.broken.length) failures.push(`${v.name}: broken images ${r.broken.join(', ')}`);
    if (r.dead.length) failures.push(`${v.name}: links without a target ${r.dead.join(', ')}`);
    if (r.width > r.vw) failures.push(`${v.name}: the page is ${r.width}px wide in a ${r.vw}px window`);
    if (r.sticksOut.length) failures.push(`${v.name}: sticks out: ${r.sticksOut.join('; ')}`);
    const shot = await call('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true, clip: { x: 0, y: 0, width: v.width, height: r.height, scale: 1 } });
    const file = path.join(outDir, `${v.name}.png`);
    fs.writeFileSync(file, Buffer.from(shot.data, 'base64'));
    console.log(`${file}  ${v.width}x${r.height}  unloaded fonts: ${r.fonts.length ? r.fonts.join(', ') : 'none'}`);
  }
  if (asked.size) failures.push(`the page asked other sites: ${[...asked].join(', ')}`);
  ws.close();
} finally {
  clearTimeout(watchdog);
  child.kill();
  await new Promise((r) => setTimeout(r, 500));
  try { fs.rmSync(profile, { recursive: true, force: true }); } catch { /* the browser may still hold it */ }
}
if (failures.length) { console.error(failures.join('\n')); process.exit(1); }
console.log('ok');
