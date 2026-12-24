// Runs the real Worker in a local workerd (wrangler dev) and drives it with a VLESS client over WebSocket.
// Needs Node 22 (global WebSocket). Usage: node ci/worker-e2e.mjs
import { spawn } from 'node:child_process';
import net from 'node:net';
import assert from 'node:assert/strict';
import { uuidToBytes } from '../worker/vless.js';

const UUID = '11111111-2222-3333-4444-555555555555';
const PATH_KEY = 'secretpath123';
const PORT = 8788;
const echo = net.createServer((s) => s.on('data', (d) => s.write(d))).listen(9100, '127.0.0.1');

const dev = spawn('npx', ['--yes', 'wrangler@4', 'dev', 'worker/worker.js', '--port', String(PORT), '--compatibility-date', '2025-11-04',
  '--var', `UUID:${UUID}`, '--var', `PATH_KEY:${PATH_KEY}`, '--var', 'SUB_TOKEN:subtok99',
  '--var', 'LINKS:[{"ip":"1.2.3.4","port":443,"name":"Test"}]', '--var', 'QUOTA:{"used":10,"limit":100000,"at":"2026-12-23T08:30:00Z"}'], { stdio: ['ignore', 'pipe', 'pipe'] });
let log = '';
dev.stdout.on('data', (d) => (log += d));
dev.stderr.on('data', (d) => (log += d));

async function waitUp() {
  for (let i = 0; i < 90; i++) {
    try { const r = await fetch(`http://127.0.0.1:${PORT}/health`); if (r.ok) return; } catch (e) { /* not yet */ }
    await new Promise((r) => setTimeout(r, 1000));
  }
  throw new Error('worker did not start\n' + log);
}

const open = (path) => new Promise((resolve, reject) => {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}${path}`);
  ws.binaryType = 'arraybuffer';
  ws.onopen = () => resolve(ws);
  ws.onerror = () => reject(new Error('websocket error on ' + path));
});

function request(uuid, host, port, payload, type = 'domain') {
  const addr = type === 'domain' ? [2, host.length, ...Buffer.from(host)] : [1, ...host.split('.').map(Number)];
  return new Uint8Array([0, ...uuid, 0, 1, port >> 8, port & 255, ...addr, ...payload]);
}

let failed = false;
try {
  await waitUp();
  const health = await (await fetch(`http://127.0.0.1:${PORT}/health`)).json();
  assert.equal(health.app, 'netfusion-worker');
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/nothing`)).status, 404);
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/${PATH_KEY}`)).status, 404, 'tunnel path needs a websocket upgrade');

  // subscription: right token returns base64 links + title header, wrong token is 404
  const subRes = await fetch(`http://127.0.0.1:${PORT}/sub/subtok99`);
  assert.equal(subRes.status, 200);
  assert.ok(subRes.headers.get('profile-title').includes('99990 of 100000'));
  const links = Buffer.from(await subRes.text(), 'base64').toString();
  assert.ok(links.startsWith(`vless://${UUID}@1.2.3.4:443?`) && links.includes(`path=%2F${PATH_KEY}`) && links.endsWith('#Test'));
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/sub/wrong`)).status, 404);

  // tunnel: VLESS header + payload to the local echo server must come back behind the 2-byte response header
  const ws = await open('/' + PATH_KEY);
  const got = new Promise((resolve) => {
    let bytes = [];
    ws.onmessage = (e) => { bytes = bytes.concat(Array.from(new Uint8Array(e.data))); if (bytes.length >= 2 + 5) resolve(bytes); };
  });
  ws.send(request(uuidToBytes(UUID), '127.0.0.1', 9100, Buffer.from('hello'), 'ipv4'));
  const bytes = await Promise.race([got, new Promise((_, rej) => setTimeout(() => rej(new Error('no echo through the tunnel')), 15000))]);
  assert.deepEqual(bytes.slice(0, 2), [0, 0]);
  assert.equal(Buffer.from(bytes.slice(2)).toString(), 'hello');
  ws.send(Buffer.from('again'));
  const more = await new Promise((resolve) => { ws.onmessage = (e) => resolve(Buffer.from(e.data).toString()); });
  assert.equal(more, 'again');
  ws.close();

  // early data: the VLESS request rides in the upgrade request's Sec-WebSocket-Protocol header
  const first = Buffer.from(request(uuidToBytes(UUID), '127.0.0.1', 9100, Buffer.from('early'), 'ipv4')).toString('base64url');
  const ews = new WebSocket(`ws://127.0.0.1:${PORT}/${PATH_KEY}`, [first]);
  ews.binaryType = 'arraybuffer';
  const early = new Promise((resolve, reject) => {
    let bytes = [];
    ews.onmessage = (e) => { bytes = bytes.concat(Array.from(new Uint8Array(e.data))); if (bytes.length >= 2 + 5) resolve(bytes); };
    ews.onerror = () => reject(new Error('early-data websocket error'));
  });
  const earlyBytes = await Promise.race([early, new Promise((_, rej) => setTimeout(() => rej(new Error('no echo with early data')), 15000))]);
  assert.deepEqual(earlyBytes.slice(0, 2), [0, 0]);
  assert.equal(Buffer.from(earlyBytes.slice(2)).toString(), 'early');
  assert.equal(ews.protocol, first, 'server selects the offered sub-protocol');
  ews.close();

  // wrong UUID: the Worker closes the socket and sends nothing
  const bad = await open('/' + PATH_KEY);
  const closed = new Promise((resolve) => { bad.onclose = () => resolve('closed'); bad.onmessage = () => resolve('LEAK'); });
  bad.send(request(uuidToBytes('99999999-2222-3333-4444-555555555555'), '127.0.0.1', 9100, [1], 'ipv4'));
  assert.equal(await closed, 'closed');

  // echo: acknowledges every 5th message
  const probe = await open('/echo');
  const ack = new Promise((resolve) => { probe.onmessage = (e) => resolve(JSON.parse(e.data).n); });
  for (let i = 0; i < 5; i++) probe.send(new Uint8Array(100));
  assert.equal(await ack, 5);
  probe.close();
  console.log('worker e2e passed');
} catch (e) {
  failed = true;
  console.error('worker e2e FAILED:', e.message);
  console.error(log.split('\n').slice(-30).join('\n'));
} finally {
  dev.kill();
  echo.close();
  process.exit(failed ? 1 : 0);
}
