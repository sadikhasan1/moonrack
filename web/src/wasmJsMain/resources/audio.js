// The game's sounds in the browser: a small stand-in for Android's SoundPool and MediaPlayer,
// used by Sfx.kt. Clips are fetched and decoded once; the browser starts audio after the first tap.
window.moonAudio = (() => {
  let ctx = null;
  const bufs = {};
  const streams = {};
  let next = 1;
  const want = [];

  function context() {
    if (!ctx) {
      ctx = new (window.AudioContext || window.webkitAudioContext)();
      for (const n of want) load(n);
    }
    return ctx;
  }

  function load(name) {
    if (!ctx) { want.push(name); return; }
    if (bufs[name] !== undefined) return;
    bufs[name] = null;
    fetch('sounds/' + name + '.ogg').then(r => r.arrayBuffer()).then(a => ctx.decodeAudioData(a))
      .then(b => { bufs[name] = b; }).catch(() => {});
  }

  function start(name, l, r, loop, rate, offset) {
    const b = bufs[name];
    if (!ctx || !b) return 0;
    const src = ctx.createBufferSource();
    src.buffer = b;
    src.loop = loop;
    src.playbackRate.value = rate;
    const g = ctx.createGain();
    g.gain.value = Math.max(l, r);
    let out = g;
    if (ctx.createStereoPanner) {
      const p = ctx.createStereoPanner();
      p.pan.value = l + r > 0 ? (r - l) / (l + r) : 0;
      g.connect(p);
      out = p;
    }
    out.connect(ctx.destination);
    src.connect(g);
    src.start(0, offset || 0);
    const id = next++;
    streams[id] = { src, g, vol: g.gain.value };
    src.onended = () => { if (!loop) delete streams[id]; };
    return id;
  }

  let intro = null;

  return {
    load,
    unlock() { const c = context(); if (c.state === 'suspended') c.resume(); },
    play(name, l, r, loop, rate) { return start(name, l, r, loop, rate, 0); },
    pause(id) { const s = streams[id]; if (s) s.g.gain.value = 0; },
    resume(id) { const s = streams[id]; if (s) s.g.gain.value = s.vol; },

    // the one long recording that plays through once, and can be paused
    introNew(name, vol) { intro = { name, vol, at: 0, began: -1, id: 0 }; },
    introStart() {
      if (!intro || intro.began >= 0 || !bufs[intro.name]) return;
      intro.id = start(intro.name, intro.vol, intro.vol, false, 1, intro.at);
      if (intro.id) intro.began = ctx.currentTime - intro.at;
    },
    introPause() {
      if (!intro || intro.began < 0) return;
      intro.at = ctx.currentTime - intro.began;
      const s = streams[intro.id];
      if (s) { try { s.src.stop(); } catch (e) {} }
      intro.began = -1;
    },
    introPlaying() { return !!intro && intro.began >= 0; },
    introPos() { return !intro ? 0 : 1000 * (intro.began >= 0 ? ctx.currentTime - intro.began : intro.at); },
    introDur() { const b = intro && bufs[intro.name]; return b ? 1000 * b.duration : 1e9; },
    introDone() { return !!intro && !!bufs[intro.name] && this.introPos() >= this.introDur(); },
    introRelease() { this.introPause(); intro = null; },
  };
})();
