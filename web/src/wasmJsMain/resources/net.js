// The page's WebSockets for playing online, used by Online.kt. A ping now and then keeps the
// connection open through home routers and phone networks that drop quiet ones.
window.moonWs = (() => {
  const all = {};
  let next = 1;
  return {
    open(url, line, gone) {
      const id = next++;
      let ws;
      try { ws = new WebSocket(url); } catch (e) { setTimeout(() => gone(0), 0); return id; }
      const ping = setInterval(() => { if (ws.readyState === 1) ws.send('@PING'); }, 25000);
      ws.onmessage = e => { if (typeof e.data === 'string' && e.data !== '@PONG') line(e.data); };
      ws.onclose = e => { clearInterval(ping); delete all[id]; gone(e.code); };
      all[id] = ws;
      return id;
    },
    send(id, s) { const ws = all[id]; if (ws && ws.readyState === 1) ws.send(s); },
    close(id) { const ws = all[id]; if (ws) { try { ws.close(1000); } catch (e) {} } },
  };
})();
