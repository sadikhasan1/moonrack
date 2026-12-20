// The computer player thinks in a worker of its own, so the page keeps moving while it does.
// moonAi(job, done): done gets the shot, or null when there is no worker, and the page thinks itself.
window.moonAi = (() => {
  let worker = null, broken = false, next = 0;
  const waiting = new Map();
  function fail() {
    broken = true;
    for (const done of waiting.values()) done(null);
    waiting.clear();
  }
  function get() {
    if (worker || broken) return worker;
    try {
      worker = new Worker(new URL('ai-worker.js', location.href), { type: 'module' });
      worker.onmessage = e => {
        const [id, shot] = e.data;
        const done = waiting.get(id);
        waiting.delete(id);
        if (done) done(shot);
      };
      worker.onerror = e => { e.preventDefault(); worker = null; fail(); };
    } catch (e) { fail(); }
    return worker;
  }
  return (job, done) => {
    const w = get();
    if (!w) { done(null); return; }
    const id = ++next;
    waiting.set(id, done);
    w.postMessage([id, job]);
  };
})();
