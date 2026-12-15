<p align="center">
  <img src="docs/icon.png" width="120" alt="Moonrack icon">
</p>

<h1 align="center">Moonrack</h1>

<p align="center">
  <b>Offline 8-ball pool for Android.</b><br>
  A quiet room, a good table, and 63 opponents waiting for a game.<br>
  No accounts. No ads. No coins. No internet.
</p>

<p align="center">
  <a href="../../releases/latest"><b>Download the latest APK</b></a>
</p>

<p align="center">
  <img src="docs/table.png" alt="A frame in progress">
</p>

## Why Moonrack

Most phone pool games want you online, logged in and spending. Moonrack is the opposite: you
open it and you are at the table. It asks for no permissions, never touches the network, and
the whole game is under 1 MB.

What it spends its effort on instead is the pool itself: balls that roll, skid, bank and
curve the way they should, opponents who each play in their own way, and a room that reacts
when someone plays a good shot.

## The table

- **Real cue-ball control.** Top, back and side spin, set on a large cue-ball dial. Raise the
  butt of the cue to bend the ball round a blocker, or raise it further and hit firmly to jump
  clean over one.
- **Drag to aim, slide to shoot.** Aim by dragging on the table, trim it with the fine-aim
  wheel, then pull the power bar and let go. The aiming guide shortens on thin cuts, so hard
  shots stay hard.
- **Physics you can trust.** The simulation runs 240 steps a second and is fully
  deterministic: the same shot always gives the same result.
- **A room with people in it.** Applause for a long pot, a multi-cushion escape or a safety
  that leaves nothing on; a groan for the one that rattles in the jaws. Or switch the crowd
  off and hear only the balls.

<p align="center">
  <img src="docs/curve.png" alt="A curve shot with the cue raised">
</p>

Keep one finger on the power bar and use another to trim the aim, the spin or the cue's angle,
and watch the path change before you let go.

<p align="center">
  <img src="docs/adjust.png" alt="Changing spin and cue angle while the power is held">
</p>

## Opponents

<p align="center">
  <img src="docs/opponents.png" alt="The opponent list">
</p>

- **63 computer players, rated 40 to 99**, from someone who has just picked up a cue to
  players who run the table from the break.
- **Each plays differently.** Their own pace, power and caution, plus specialities: banks,
  combinations, power breaks, safety play, precision, quick shooting and curve shots.
- **You can see them think.** When the computer shoots, the corner of the screen shows the
  spin and cue angle it has chosen.
- **They are not machines.** Their pace and spin are never quite perfect, and now and then a
  hard shot does not come off.
- **A record against every one of them**, and you can rename any player you like.
- **A face for everyone.** Each player has a pixel portrait, and Players 1 and 2 choose their
  own: skin, hair, face shape, facial hair, glasses and background.

### Make your own players

<p align="center">
  <img src="docs/new-player.png" alt="Making a new player">
</p>

Tap **+ New** in the opponent list. Set a name and nickname, the rating, power, pace, flair and
caution, the perks they play by, a badge colour, a face and a cue. The card shows the player as
you build them. Once saved, a player plays like any other computer opponent and stays as made:
created players can't be edited or deleted. You can make up to 12.

## Ways to play

| Mode | What it is |
|---|---|
| **Play vs Computer** | Pick an opponent and a match length. |
| **2 Players** | Pass and play on one phone. |
| **Computer vs Computer** | Choose two players and watch them settle it. |
| **Practice** | The table to yourself, no clock and no opponent. |

Set it up how you like it:

- **Match:** single frame, best of 3, 5 or 7, or first to win two in a row.
- **Break:** decided by coin toss or by a lag to the head cushion; alternate breaks or winner breaks.
- **Shot clock:** off, 20, 30 or 45 seconds.
- **Call the 8-ball pocket:** on or off.
- **Cloth:** six colours, and a table speed slider from slow and grippy to fast and slick.

<p align="center">
  <img src="docs/settings.png" alt="The settings screen">
</p>

## Replays

- **Watch any shot again**, from the aim to the last ball stopping, with the spin, cue angle
  and power that were used.
- **Replay the whole game** when the frame ends.
- **Keep the good ones.** Save up to 20 games and 20 single shots to watch later.

## The cue workshop

<p align="center">
  <img src="docs/cues.png" alt="The cue workshop">
</p>

Seven ready-made cues, or build your own. Spread points across **Force**, **Aim**, **Spin**
and **Time**, within a 26-point budget or with no limit at all, then choose the shaft, butt,
wrap, accent colour and inlay.

## Install

1. Download the APK from the [latest release](../../releases/latest).
2. Open it on your phone. Android will ask you to allow installs from your browser or file
   manager; allow it once.

Needs Android 8.0 or newer. Plays in landscape.

<p align="center">
  <img src="docs/home.png" alt="The home screen">
</p>

## Build it yourself

```
./gradlew :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`. To run the tests:
`./gradlew :app:testDebugUnitTest`.

Moonrack is plain Kotlin drawn on a single custom view, with no third-party libraries, so
the project builds with nothing but the Android SDK.

## Licence and credits

What changed in each version is in the [changelog](CHANGELOG.md).

The code is licensed under the [Apache License 2.0](LICENSE).

The table sounds are from [pooltool](https://github.com/ekiefl/pooltool) and the audience
recordings are by Quistard, klankbeeld and v_hazard and from Wikimedia Commons, each under
its own licence. The full list is in [NOTICE](NOTICE) and on the Credits screen in Settings.

The computer players are fictional. Where a name resembles that of a real person it is
parody; no real player is involved with or endorses this game.
