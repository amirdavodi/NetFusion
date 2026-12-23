// Subscription builder for the NetFusion Worker. Pure functions, no Cloudflare APIs, so they are testable in Node.
// The app pushes the route list and a usage snapshot into plain-text bindings (LINKS, QUOTA); the Worker only formats them.

const enc = encodeURIComponent;

/** Parses the LINKS binding: a JSON array of {ip, port, name}. Invalid entries are dropped, never guessed. */
export function parseRoutes(raw) {
  let list;
  try { list = JSON.parse(raw || '[]'); } catch (e) { return []; }
  if (!Array.isArray(list)) return [];
  return list
    .filter((r) => r && typeof r.ip === 'string' && /^[0-9a-fA-F:.]+$/.test(r.ip) && Number.isInteger(r.port) && r.port > 0 && r.port < 65536)
    .slice(0, 50)
    .map((r) => ({ ip: r.ip, port: r.port, name: typeof r.name === 'string' ? r.name.slice(0, 40) : '' }));
}

/** Parses the QUOTA binding: {used, limit, at} where at is an ISO time. Returns null when absent or malformed. */
export function parseQuota(raw) {
  let q;
  try { q = JSON.parse(raw || 'null'); } catch (e) { return null; }
  if (!q || !Number.isFinite(q.used) || !Number.isFinite(q.limit) || typeof q.at !== 'string') return null;
  return { used: Math.max(0, Math.round(q.used)), limit: Math.max(1, Math.round(q.limit)), at: q.at };
}

export function vlessLink({ uuid, host, path }, route) {
  const ip = route.ip.includes(':') ? `[${route.ip}]` : route.ip;
  const name = route.name || `NF-${route.ip}-${route.port}`;
  return `vless://${uuid}@${ip}:${route.port}?encryption=none&security=tls&sni=${host}&fp=chrome&type=ws&host=${host}&path=${enc('/' + path)}#${enc(name)}`;
}

function base64(text) {
  const bytes = new TextEncoder().encode(text);
  let bin = '';
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin);
}

/** Title shown by v2box / v2rayNG. States plainly that the number is a snapshot taken by the app. */
export function profileTitle(quota) {
  if (!quota) return 'NetFusion';
  const left = Math.max(0, quota.limit - quota.used);
  return `NetFusion | ${left} of ${quota.limit} requests left (snapshot ${quota.at.slice(0, 16).replace('T', ' ')} UTC)`;
}

/** Builds the subscription response parts: base64 body of links + headers. */
export function buildSubscription({ uuid, host, path, routes, quota }) {
  // Nothing published yet: offer the Worker's own address so the client imports something that works.
  const list = routes.length ? routes : [{ ip: host, port: 443, name: 'NF default (publish routes from the app for faster ones)' }];
  const links = list.map((r) => vlessLink({ uuid, host, path }, r));
  return {
    body: base64(links.join('\n')),
    headers: {
      'content-type': 'text/plain; charset=utf-8',
      'cache-control': 'no-store',
      'profile-title': profileTitle(quota),
      'profile-update-interval': '1',
      'profile-web-page-url': `https://${host}/`
    },
    count: links.length
  };
}
