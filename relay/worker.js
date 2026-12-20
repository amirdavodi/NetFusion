// NetFusion relay: carries the app's TLS tunnel to your server through Cloudflare.
//   app --WebSocket (wss)--> this Worker --TCP--> server
// TLS runs end to end between the app and the server (pinned certificate), so this Worker
// only ever sees ciphertext. It connects ONLY to the origins listed in the ORIGINS variable.
//
// ORIGINS example: {"sg": "5.223.59.62:443", "de": "203.0.113.7:443"}
// Server code for the app: <server ip>:<port>#<fingerprint>@<this worker host>/<location>
import { connect } from "cloudflare:sockets";

export default {
  async fetch(request, env) {
    let origins = {};
    try {
      origins = JSON.parse(env.ORIGINS || "{}");
    } catch (e) {
      return new Response("ORIGINS is not valid JSON", { status: 500 });
    }
    const path = new URL(request.url).pathname;
    // Diagnostics: open https://<worker>/probe/<location> in a browser. It makes this Worker
    // connect to the origin, send a plain HTTP line and report what came back.
    if (path.startsWith("/probe/")) {
      const loc = path.slice("/probe/".length);
      const out = { location: loc, target: origins[loc] || null };
      if (!out.target) return Response.json({ ...out, error: "unknown location" }, { status: 404 });
      const wait = (ms) => new Promise((_, reject) => setTimeout(() => reject(new Error("timeout after " + ms + " ms")), ms));
      const t0 = Date.now();
      const cut = out.target.lastIndexOf(":");
      try {
        const s = connect({ hostname: out.target.slice(0, cut), port: Number(out.target.slice(cut + 1)) });
        await Promise.race([s.opened, wait(6000)]);
        out.connectedMs = Date.now() - t0;
        const w = s.writable.getWriter();
        await w.write(new TextEncoder().encode("GET / HTTP/1.0\r\n\r\n"));
        const first = await Promise.race([s.readable.getReader().read(), wait(6000)]);
        out.replyBytes = first.value ? first.value.length : 0;
        out.replyStart = first.value ? new TextDecoder().decode(first.value.slice(0, 80)) : "";
        try { s.close(); } catch (e) {}
      } catch (e) {
        out.error = String(e);
      }
      return Response.json(out);
    }
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("NetFusion relay is running.\n", { status: 200 });
    }
    return relay(origins, path);
  },
};

// Binary WebSocket messages arrive as Blob by default in Workers; turn whatever arrives into bytes.
async function toBytes(data) {
  if (typeof data === "string") return new TextEncoder().encode(data);
  if (data instanceof ArrayBuffer) return new Uint8Array(data);
  if (ArrayBuffer.isView(data)) return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
  return new Uint8Array(await data.arrayBuffer());
}

async function relay(origins, path) {
  const target = origins[path.replace(/^\/+/, "")];
  if (!target) return new Response("unknown location", { status: 404 });
  const cut = target.lastIndexOf(":");
  const pair = new WebSocketPair();
  const [client, server] = Object.values(pair);
  server.accept();
  try { server.binaryType = "arraybuffer"; } catch (e) {}
  const t0 = Date.now();
  const sid = Math.random().toString(36).slice(2, 8);
  const st = { sid, upMsgs: 0, upBytes: 0, downChunks: 0, downBytes: 0, lastUp: 0, lastDown: 0 };
  const log = (what, extra) => console.log(JSON.stringify({ sid, what, ms: Date.now() - t0, up: st.upMsgs + "/" + st.upBytes, down: st.downChunks + "/" + st.downBytes, lastUp: st.lastUp, lastDown: st.lastDown, ...extra }));
  const socket = connect({ hostname: target.slice(0, cut), port: Number(target.slice(cut + 1)) });
  const writer = socket.writable.getWriter();
  let closed = false;
  const shutdown = (why, err) => {
    if (closed) return;
    closed = true;
    log("shutdown", { why: String(why), err: err ? String(err) : undefined });
    try { writer.close(); } catch (e) {}
    try { socket.close(); } catch (e) {}
    try { server.close(1000, "done"); } catch (e) {}
  };
  let chain = Promise.resolve(); // keeps messages in order even when a Blob has to be read
  server.addEventListener("message", (event) => {
    chain = chain.then(async () => {
      const bytes = await toBytes(event.data);
      st.upMsgs++; st.upBytes += bytes.length; st.lastUp = Date.now() - t0;
      if (st.upMsgs <= 6) log("up", { n: bytes.length });
      await writer.write(bytes);
    }).catch((e) => shutdown("write-failed", e));
  });
  server.addEventListener("close", (e) => shutdown("ws-close " + e.code + " " + e.reason));
  server.addEventListener("error", (e) => shutdown("ws-error", e && e.message));
  socket.readable
    .pipeTo(new WritableStream({
      write(chunk) {
        st.downChunks++; st.downBytes += chunk.length; st.lastDown = Date.now() - t0;
        if (st.downChunks <= 6) log("down", { n: chunk.length });
        server.send(chunk);
      },
      close() { shutdown("origin-closed"); },
      abort(e) { shutdown("origin-abort", e); },
    }))
    .catch((e) => shutdown("pipe-failed", e));
  log("open");
  return new Response(null, { status: 101, webSocket: client });
}
