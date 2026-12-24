// Pure helpers for the NetFusion Worker: VLESS request parsing and DNS framing. No Cloudflare APIs here, so
// they can be unit-tested with plain Node (ci/worker-test.mjs).

export function uuidToBytes(text) {
  const hex = String(text || '').replace(/-/g, '').toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return null;
  const out = new Uint8Array(16);
  for (let i = 0; i < 16; i++) out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  return out;
}

function sameBytes(a, b) {
  let diff = 0;
  for (let i = 0; i < 16; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

function ipv6(bytes) {
  const groups = [];
  for (let i = 0; i < 16; i += 2) groups.push(((bytes[i] << 8) | bytes[i + 1]).toString(16));
  return groups.join(':');
}

/**
 * VLESS request: version(1) uuid(16) addonsLength(1) addons cmd(1) port(2, big endian) addressType(1) address payload.
 * Address type 1 = IPv4, 2 = domain (length byte first), 3 = IPv6. cmd 1 = TCP, 2 = UDP.
 */
export function parseVless(data, uuid) {
  if (data.length < 24) return { error: 'short' };
  if (!sameBytes(data.subarray(1, 17), uuid)) return { error: 'uuid' };
  let o = 18 + data[17];
  if (data.length < o + 4) return { error: 'short' };
  const cmd = data[o++];
  const port = (data[o] << 8) | data[o + 1];
  o += 2;
  const type = data[o++];
  let host;
  if (type === 1) {
    if (data.length < o + 4) return { error: 'short' };
    host = Array.from(data.subarray(o, o + 4)).join('.');
    o += 4;
  } else if (type === 2) {
    const length = data[o++];
    if (length === 0 || data.length < o + length) return { error: 'short' };
    host = new TextDecoder().decode(data.subarray(o, o + length));
    o += length;
  } else if (type === 3) {
    if (data.length < o + 16) return { error: 'short' };
    host = ipv6(data.subarray(o, o + 16));
    o += 16;
  } else {
    return { error: 'address' };
  }
  if (cmd !== 1 && cmd !== 2) return { error: 'command' };
  if (port === 0) return { error: 'port' };
  return { version: data[0], cmd, port, host, payload: data.subarray(o) };
}

export function concat(...parts) {
  let size = 0;
  for (const p of parts) size += p.length;
  const out = new Uint8Array(size);
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}

/** UDP over VLESS carries each datagram behind a 2-byte length. Returns the whole frames and what is left over. */
export function splitFrames(buffer) {
  const frames = [];
  let o = 0;
  while (buffer.length - o >= 2) {
    const length = (buffer[o] << 8) | buffer[o + 1];
    if (buffer.length - o - 2 < length) break;
    frames.push(buffer.subarray(o + 2, o + 2 + length));
    o += 2 + length;
  }
  return { frames, rest: buffer.subarray(o) };
}

export function frame(payload) {
  const out = new Uint8Array(payload.length + 2);
  out[0] = payload.length >> 8;
  out[1] = payload.length & 255;
  out.set(payload, 2);
  return out;
}

/** WebSocket "early data": the client may put its first bytes, base64url, in the Sec-WebSocket-Protocol header. */
export function decodeEarly(header) {
  if (!header || !/^[A-Za-z0-9_-]+$/.test(header)) return null;
  try {
    const bin = atob(header.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (header.length % 4)) % 4));
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out.length ? out : null;
  } catch (e) { return null; }
}
