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
console.log('worker tests passed');
