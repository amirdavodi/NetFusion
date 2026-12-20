// NetFusion relay: carries the app's TLS tunnel to your server through Cloudflare.
//   app --WebSocket (wss)--> this Worker --TCP--> server
// TLS runs end to end between the app and the server (pinned certificate), so this Worker
// only ever sees ciphertext. It connects ONLY to the origins listed in the ORIGINS variable.
//
// ORIGINS example: {"sg": "5.223.59.62:443", "de": "203.0.113.7:443"}
// Server code for the app: <server ip>:<port>#<fingerprint>@<this worker host>/<location>
//
// Other routes:
//   /probe/<location>  makes this Worker connect to the origin and reports what came back (open it in a browser)
//   /wsecho            WebSocket that counts the messages it receives and acknowledges every fifth; the app's
//                      "Find the best Cloudflare route" test uses it to check that uploads really arrive
//   /httpecho          POST that answers "ok" (a plain-HTTP upload check)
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
    if (path === "/httpecho") {
      await request.arrayBuffer();
      return new Response("ok", { headers: { "cache-control": "no-store" } });
    }
    if (path === "/wsecho" && request.headers.get("Upgrade") === "websocket") return echo();
    if (path.startsWith("/probe/")) return probe(origins, path.slice("/probe/".length));
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("NetFusion relay is running.\n", { status: 200 });
    }
    return relay(origins, path);
  },
};

function echo() {
  const pair = new WebSocketPair();
  const client = pair[0], server = pair[1];
  server.accept();
  let n = 0;
  server.addEventListener("message", () => {
    n++;
    if (n % 5 === 0) server.send(JSON.stringify({ n }));
  });
  return new Response(null, { status: 101, webSocket: client });
}

async function probe(origins, loc) {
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

// Kept deliberately light: every message costs CPU time, and the free plan allows little of it.
function relay(origins, path) {
  const target = origins[path.replace(/^\/+/, "")];
  if (!target) return new Response("unknown location", { status: 404 });
  const cut = target.lastIndexOf(":");
  const pair = new WebSocketPair();
  const client = pair[0], server = pair[1];
  server.accept();
  server.binaryType = "arraybuffer";
  const socket = connect({ hostname: target.slice(0, cut), port: Number(target.slice(cut + 1)) });
  const writer = socket.writable.getWriter();
  let closed = false;
  const shutdown = () => {
    if (closed) return;
    closed = true;
    try { writer.close(); } catch (e) {}
    try { socket.close(); } catch (e) {}
    try { server.close(1000, "done"); } catch (e) {}
  };
  server.addEventListener("message", (event) => {
    writer.write(new Uint8Array(event.data)).catch(shutdown);
  });
  server.addEventListener("close", shutdown);
  server.addEventListener("error", shutdown);
  (async () => {
    const reader = socket.readable.getReader();
    try {
      for (;;) {
        const r = await reader.read();
        if (r.done) break;
        server.send(r.value);
      }
    } catch (e) {}
    shutdown();
  })();
  return new Response(null, { status: 101, webSocket: client });
}
