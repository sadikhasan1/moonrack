// Moonrack online: pairs two players and relays their game's lines between them, nothing more.
// The game itself (rules, shots, scores) runs on the two devices, exactly as when two phones play
// over Wi-Fi; this only stands in for the cable.
//
//   /ws/host?v=N         a game for a friend: the reply is "@CODE ABCD", then "@PAIRED host" when they join
//   /ws/join/ABCD?v=N    joins that game: "@PAIRED join", or "@NOROOM" if there is no such game waiting
//   /ws/random?v=N       8-ball, any pocket, with whoever else is waiting: "@WAITING", then "@PAIRED host|join"
//
// After "@PAIRED" every line is the game's own (they never start with "@"), passed to the other
// player as it is. "@GONE" says the other player has left. "@PING" is answered "@PONG".

const CODE_CHARS = 'ACDEFHJKMNPRTVWXY3479';
const MAX_LINE = 64 * 1024;

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname === '/') return new Response('Moonrack online play\n', { headers: { 'content-type': 'text/plain' } });
    if (req.headers.get('Upgrade') !== 'websocket') return new Response('A WebSocket is needed here\n', { status: 426 });
    const v = (url.searchParams.get('v') || '0').replace(/[^0-9]/g, '').slice(0, 4) || '0';
    const parts = url.pathname.split('/').filter(Boolean);
    if (parts[0] !== 'ws') return new Response('Not found\n', { status: 404 });

    if (parts[1] === 'random') {
      // one queue per version of the game, so only players who can play each other are paired
      return hub(env, 'random-v' + v).fetch(inner('random', '', v), req);
    }
    if (parts[1] === 'join' && parts[2]) {
      const code = parts[2].toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 8);
      return hub(env, 'room-' + code).fetch(inner('join', code, v), req);
    }
    if (parts[1] === 'host') {
      // a fresh code nobody is waiting on
      for (let i = 0; i < 8; i++) {
        const code = newCode();
        const r = await hub(env, 'room-' + code).fetch(inner('host', code, v), req);
        if (r.status === 101) return r;
      }
      return new Response('No free code, try again\n', { status: 503 });
    }
    return new Response('Not found\n', { status: 404 });
  },
};

function hub(env, name) { return env.HUB.get(env.HUB.idFromName(name)); }
function inner(mode, code, v) { return 'https://hub/' + mode + '?code=' + code + '&v=' + v; }
function newCode() {
  const b = new Uint8Array(4);
  crypto.getRandomValues(b);
  return Array.from(b, x => CODE_CHARS[x % CODE_CHARS.length]).join('');
}

// One room (a code), or the random queue. Sockets sleep between messages (hibernation), so a
// waiting player costs nothing. Each socket remembers its own id and its partner's in its attachment.
export class Hub {
  constructor(ctx) {
    this.ctx = ctx;
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('@PING', '@PONG'));
  }

  // a socket's tags are fixed when it is accepted, so whether it still waits is kept in its attachment
  waiting() {
    return this.ctx.getWebSockets('player').filter(w => {
      const a = w.readyState === 1 && w.deserializeAttachment();
      return a && !a.partner && !a.gone;
    });
  }

  async fetch(req, outer) {
    const url = new URL(req.url);
    const mode = url.pathname.slice(1);
    const code = url.searchParams.get('code');
    if (mode === 'host' && this.ctx.getWebSockets('player').some(w => w.readyState === 1)) {
      return new Response('taken', { status: 409 });
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const id = crypto.randomUUID();
    const wait = this.waiting()[0];

    if (mode === 'join' && !wait) {
      // no such game, or it has started: say so and hang up
      this.ctx.acceptWebSocket(server, ['done']);
      server.send('@NOROOM');
      server.close(4004, 'no such game');
      return new Response(null, { status: 101, webSocket: client });
    }
    if (wait && mode !== 'host') {
      const other = wait.deserializeAttachment();
      this.ctx.acceptWebSocket(server, ['player', id]);
      server.serializeAttachment({ id, partner: other.id });
      wait.serializeAttachment({ id: other.id, partner: id });
      wait.send('@PAIRED host');
      server.send('@PAIRED join');
      return new Response(null, { status: 101, webSocket: client });
    }
    this.ctx.acceptWebSocket(server, ['player', id]);
    server.serializeAttachment({ id, partner: null });
    server.send(mode === 'host' ? '@CODE ' + code : '@WAITING');
    return new Response(null, { status: 101, webSocket: client });
  }

  partnerOf(ws) {
    const a = ws.deserializeAttachment();
    if (!a || !a.partner) return null;
    return this.ctx.getWebSockets(a.partner).find(w => w.readyState === 1) || null;
  }

  webSocketMessage(ws, msg) {
    if (typeof msg !== 'string' || msg.length > MAX_LINE) return;
    if (msg.startsWith('@')) return;
    const p = this.partnerOf(ws);
    if (p) p.send(msg);
  }

  webSocketClose(ws) { this.leave(ws); }
  webSocketError(ws) { this.leave(ws); }

  leave(ws) {
    const p = this.partnerOf(ws);
    const a = ws.deserializeAttachment();
    if (a) ws.serializeAttachment({ id: a.id, partner: null, gone: true });
    if (p) {
      try { p.send('@GONE'); p.close(4000, 'partner left'); } catch (e) {}
    }
    try { ws.close(1000, 'bye'); } catch (e) {}
  }
}
