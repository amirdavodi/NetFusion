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
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("NetFusion relay is running.\n", { status: 200 });
    }
    let origins = {};
    try {
      origins = JSON.parse(env.ORIGINS || "{}");
    } catch (e) {
      return new Response("ORIGINS is not valid JSON", { status: 500 });
    }
    const target = origins[new URL(request.url).pathname.replace(/^\/+/, "")];
    if (!target) return new Response("unknown location", { status: 404 });
    const cut = target.lastIndexOf(":");
    const hostname = target.slice(0, cut);
    const port = Number(target.slice(cut + 1));

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();

    const socket = connect({ hostname, port });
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
      const data = event.data;
      const bytes = typeof data === "string" ? new TextEncoder().encode(data) : new Uint8Array(data);
      writer.write(bytes).catch(shutdown);
    });
    server.addEventListener("close", shutdown);
    server.addEventListener("error", shutdown);
    socket.readable
      .pipeTo(new WritableStream({ write(chunk) { server.send(chunk); }, close: shutdown, abort: shutdown }))
      .catch(shutdown);
    return new Response(null, { status: 101, webSocket: client });
  },
};
