// Plain Node tests for the pure parts of the Worker (worker/vless.js). Run: node ci/worker-test.mjs
import assert from 'node:assert/strict';
import { uuidToBytes, parseVless, concat, splitFrames, frame } from '../worker/vless.js';

const uuid = uuidToBytes('11111111-2222-3333-4444-555555555555');
const other = uuidToBytes('11111111-2222-3333-4444-555555555556');
assert.equal(uuidToBytes('nope'), null);

const domain = new Uint8Array([0, ...uuid, 0, 1, 0x01, 0xbb, 2, 11, ...Buffer.from('example.com'), 65, 66]);
const a = parseVless(domain, uuid);
assert.deepEqual({ cmd: a.cmd, port: a.port, host: a.host, payload: Array.from(a.payload) }, { cmd: 1, port: 443, host: 'example.com', payload: [65, 66] });
assert.equal(parseVless(domain, other).error, 'uuid');

const v4 = new Uint8Array([0, ...uuid, 0, 1, 0, 80, 1, 1, 2, 3, 4]);
assert.equal(parseVless(v4, uuid).host, '1.2.3.4');
const v6 = new Uint8Array([0, ...uuid, 0, 1, 0, 80, 3, 0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1]);
assert.equal(parseVless(v6, uuid).host, '2001:db8:0:0:0:0:0:1');
const withAddons = new Uint8Array([0, ...uuid, 2, 9, 9, 1, 0, 80, 1, 1, 2, 3, 4]);
assert.equal(parseVless(withAddons, uuid).host, '1.2.3.4');
assert.equal(parseVless(new Uint8Array(10), uuid).error, 'short');
assert.equal(parseVless(new Uint8Array([0, ...uuid, 0, 9, 0, 80, 1, 1, 2, 3, 4]), uuid).error, 'command');
assert.equal(parseVless(new Uint8Array([0, ...uuid, 0, 1, 0, 80, 9, 1, 2, 3, 4]), uuid).error, 'address');
assert.equal(parseVless(new Uint8Array([0, ...uuid, 0, 1, 0, 0, 1, 1, 2, 3, 4]), uuid).error, 'port');
assert.equal(parseVless(new Uint8Array([0, ...uuid, 0, 1, 0, 80, 2, 200, 1]), uuid).error, 'short');

const joined = concat(frame(new Uint8Array([1, 2, 3])), frame(new Uint8Array([4])), new Uint8Array([0, 5, 9]));
const { frames, rest } = splitFrames(joined);
assert.deepEqual(frames.map((f) => Array.from(f)), [[1, 2, 3], [4]]);
assert.deepEqual(Array.from(rest), [0, 5, 9]);

import { parseRoutes, parseQuota, vlessLink, profileTitle, buildSubscription } from '../worker/sub.js';
assert.deepEqual(parseRoutes('not json'), []);
assert.deepEqual(parseRoutes('{"a":1}'), []);
const routes = parseRoutes(JSON.stringify([{ ip: '1.2.3.4', port: 443, name: 'A' }, { ip: 'evil host', port: 443 }, { ip: '1.1.1.1', port: 70000 }, { ip: '2606:4700::1', port: 2053 }]));
assert.equal(routes.length, 2);
assert.equal(parseQuota('{"used":10}'), null);
const quota = parseQuota('{"used":1500,"limit":100000,"at":"2026-12-23T08:30:00Z"}');
assert.equal(profileTitle(quota), 'NetFusion | 98500 of 100000 requests left (snapshot 2026-12-23 08:30 UTC)');
assert.equal(profileTitle(null), 'NetFusion');
const link = vlessLink({ uuid: 'U', host: 'h.workers.dev', path: 'p' }, routes[1]);
assert.ok(link.startsWith('vless://U@[2606:4700::1]:2053?') && link.includes('path=%2Fp') && link.endsWith('#NF-2606%3A4700%3A%3A1-2053'));
const sub = buildSubscription({ uuid: 'U', host: 'h.workers.dev', path: 'p', routes, quota });
assert.equal(sub.count, 2);
assert.equal(Buffer.from(sub.body, 'base64').toString().split('\n').length, 2);
assert.ok(!('subscription-userinfo' in sub.headers), 'no invented byte quota');
const empty = buildSubscription({ uuid: 'U', host: 'h.workers.dev', path: 'p', routes: [], quota: null });
assert.equal(empty.count, 1);
assert.ok(Buffer.from(empty.body, 'base64').toString().startsWith('vless://U@h.workers.dev:443?'));
import { decodeEarly } from '../worker/vless.js';
assert.deepEqual(Array.from(decodeEarly(Buffer.from([1, 2, 250, 251, 255]).toString('base64url'))), [1, 2, 250, 251, 255]);
assert.equal(decodeEarly(null), null);
assert.equal(decodeEarly(''), null);
assert.equal(decodeEarly('not base64!'), null);
console.log('worker tests passed');
