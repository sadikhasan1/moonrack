// The computer player's worker: takes a turn written out by the game and sends back the shot.
// It listens at once and loads the game while the first turn waits, so no turn is missed.
const game = import('./moonrack-ai.mjs');

onmessage = async e => {
  const [id, job] = e.data;
  let shot = null;
  try { shot = (await game).aiThink(job); } catch (x) { console.error(x); }
  postMessage([id, shot]);
};
