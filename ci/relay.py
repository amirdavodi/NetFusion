"""A stand-in for the Cloudflare Worker (relay/worker.js) used by the emulator test.

Accepts a WebSocket on 0.0.0.0:<port>, and for path /<loc> pipes binary messages to and from a TCP connection
to <origin host>:<origin port>. Standard library only. Usage: relay.py <port> <origin host> <origin port>
"""
import asyncio
import base64
import hashlib
import struct
import sys
import time

GUID = b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


async def read_frame(reader):
    head = await reader.readexactly(2)
    opcode, masked, length = head[0] & 0x0F, head[1] >> 7, head[1] & 0x7F
    if length == 126:
        length = struct.unpack(">H", await reader.readexactly(2))[0]
    elif length == 127:
        length = struct.unpack(">Q", await reader.readexactly(8))[0]
    mask = await reader.readexactly(4) if masked else None
    data = await reader.readexactly(length)
    if mask and length:
        key = (mask * (length // 4 + 1))[:length]
        data = (int.from_bytes(data, "big") ^ int.from_bytes(key, "big")).to_bytes(length, "big")
    return opcode, data


def frame(opcode, data):
    n = len(data)
    if n < 126:
        head = bytes([0x80 | opcode, n])
    elif n < 65536:
        head = bytes([0x80 | opcode, 126]) + struct.pack(">H", n)
    else:
        head = bytes([0x80 | opcode, 127]) + struct.pack(">Q", n)
    return head + data


async def handle(reader, writer):
    started = time.time()
    up = down = 0
    try:
        request = await reader.readuntil(b"\r\n\r\n")
        lines = request.decode().split("\r\n")
        path = lines[0].split(" ")[1]
        headers = {l.split(":", 1)[0].strip().lower(): l.split(":", 1)[1].strip() for l in lines[1:] if ":" in l}
        accept = base64.b64encode(hashlib.sha1(headers["sec-websocket-key"].encode() + GUID).digest()).decode()
        if path == "/wsecho":
            writer.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                          "Sec-WebSocket-Accept: %s\r\n\r\n" % accept).encode())
            await writer.drain()
            n = 0
            while True:  # like the Worker: count messages, acknowledge every fifth
                opcode, data = await read_frame(reader)
                if opcode == 8:
                    return
                if opcode in (0, 1, 2):
                    n += 1
                    if n % 5 == 0:
                        writer.write(frame(1, ('{"n":%d}' % n).encode()))
                        await writer.drain()
        if path != "/sg":
            writer.write(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n")
            await writer.drain()
            return
        writer.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      "Sec-WebSocket-Accept: %s\r\n\r\n" % accept).encode())
        await writer.drain()
        print("relay: websocket open for", path, flush=True)
        origin_reader, origin_writer = await asyncio.open_connection(ORIGIN[0], ORIGIN[1])

        async def to_origin():
            nonlocal up
            while True:
                opcode, data = await read_frame(reader)
                if opcode == 8:
                    return
                if opcode == 9:
                    writer.write(frame(10, data))
                    await writer.drain()
                elif opcode in (0, 1, 2):
                    up += len(data)
                    origin_writer.write(data)
                    await origin_writer.drain()

        async def to_client():
            nonlocal down
            while True:
                data = await origin_reader.read(16384)
                if not data:
                    return
                down += len(data)
                writer.write(frame(2, data))
                await writer.drain()

        done, pending = await asyncio.wait(
            [asyncio.ensure_future(to_origin()), asyncio.ensure_future(to_client())], return_when=asyncio.FIRST_COMPLETED)
        for task in pending:
            task.cancel()
        origin_writer.close()
    except (asyncio.IncompleteReadError, ConnectionError, KeyError, IndexError):
        pass
    finally:
        print("relay: closed after %.1fs, %d bytes to the server, %d bytes back" % (time.time() - started, up, down), flush=True)
        writer.close()


async def main():
    server = await asyncio.start_server(handle, "0.0.0.0", int(sys.argv[1]))
    print("relay listening on", sys.argv[1], "origin", ORIGIN, flush=True)
    async with server:
        await server.serve_forever()


ORIGIN = (sys.argv[2], int(sys.argv[3]))
asyncio.run(main())
