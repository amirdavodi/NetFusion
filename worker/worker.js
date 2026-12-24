// NetFusion Worker: a private VLESS-over-WebSocket relay that runs on the owner's own Cloudflare account.
// It keeps no logs, calls no third party (except the DNS-over-HTTPS resolver for DNS lookups) and answers
// only to the owner's secret path plus UUID. Both come from secrets set by the NetFusion app at install time.
import { connect } from 'cloudflare:sockets';
import { parseVless, uuidToBytes, concat, splitFrames, frame, decodeEarly } from './vless.js';

import { buildSubscription, parseRoutes, parseQuota } from './sub.js';

const VERSION = '4';
const DOH = 'https://1.1.1.1/dns-query';

const json = (value) => new Response(JSON.stringify(value), { headers: { 'content-type': 'application/json', 'cache-control': 'no-store' } });

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === '/health') return json({ ok: true, app: 'netfusion-worker', v: VERSION });
    if (env.SUB_TOKEN && env.UUID && env.PATH_KEY && url.pathname === '/sub/' + env.SUB_TOKEN) {
      const sub = buildSubscription({ uuid: env.UUID, host: url.host, path: env.PATH_KEY, routes: parseRoutes(env.LINKS), quota: parseQuota(env.QUOTA) });
      return new Response(sub.body, { headers: sub.headers });
    }
    if ((request.headers.get('Upgrade') || '').toLowerCase() === 'websocket') {
      if (url.pathname === '/echo') return echo();
      if (env.PATH_KEY && env.UUID && url.pathname === '/' + env.PATH_KEY) return tunnel(env, request.headers.get('Sec-WebSocket-Protocol'));
    }
    return new Response('Not found', { status: 404 });
  }
};

/** Used by the app to measure whether uploads reach this Worker: it acknowledges every 5th message. */
function echo() {
  const [client, server] = Object.values(new WebSocketPair());
  server.accept();
  let n = 0;
  server.addEventListener('message', () => {
    n++;
    if (n % 5 === 0) server.send(JSON.stringify({ n }));
    if (n >= 400) server.close(1000, 'done');
  });
  return new Response(null, { status: 101, webSocket: client });
}

function tunnel(env, protocol) {
  const [client, server] = Object.values(new WebSocketPair());
  server.accept();
  const uuid = uuidToBytes(env.UUID);
  let remote = null, writer = null, mode = null, pending = new Uint8Array(0), chain = Promise.resolve();

  const shut = () => {
    try { server.close(1000, 'bye'); } catch (e) { /* already closed */ }
    try { remote && remote.close(); } catch (e) { /* already closed */ }
  };

  async function start(first) {
    const request = parseVless(first, uuid);
    if (request.error) return shut();
    if (request.cmd === 1) {
      mode = 'tcp';
      remote = connect({ hostname: request.host, port: request.port });
      writer = remote.writable.getWriter();
      // Answer at once and queue the first bytes: the socket finishes connecting in the background, which saves a
      // round trip on every connection. A failed connect closes the tunnel through the handlers below.
      server.send(new Uint8Array([request.version, 0]));
      remote.opened.catch(shut);
      if (request.payload.length) writer.write(request.payload).catch(shut);
      remote.readable.pipeTo(new WritableStream({
        write(chunk) { server.send(chunk); },
        close() { shut(); },
        abort() { shut(); }
      })).catch(shut);
    } else {
      // UDP: only DNS (port 53) is supported, answered through DNS-over-HTTPS.
      if (request.port !== 53) return shut();
      mode = 'dns';
      server.send(new Uint8Array([request.version, 0]));
      await dns(request.payload);
    }
  }

  async function dns(data) {
    const { frames, rest } = splitFrames(concat(pending, data));
    pending = rest;
    for (const query of frames) {
      const response = await fetch(DOH, { method: 'POST', headers: { 'content-type': 'application/dns-message', accept: 'application/dns-message' }, body: query });
      server.send(frame(new Uint8Array(await response.arrayBuffer())));
    }
  }

  const handle = (data) => {
    chain = chain.then(async () => {
      if (mode === null) return start(data);
      if (mode === 'tcp') return writer.write(data);
      return dns(data);
    }).catch(shut);
  };
  server.addEventListener('message', (event) => {
    if (typeof event.data === 'string') return shut();
    handle(new Uint8Array(event.data));
  });
  // Early data (the first bytes carried in the upgrade request) is processed before anything that follows.
  const early = decodeEarly(protocol);
  if (early) handle(early);
  server.addEventListener('close', shut);
  server.addEventListener('error', shut);
  // A client that offered a sub-protocol expects the server to select it.
  return new Response(null, { status: 101, webSocket: client, headers: early ? { 'Sec-WebSocket-Protocol': protocol } : {} });
}
