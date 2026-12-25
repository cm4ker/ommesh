/**
 * Soft procedural Web Audio synthesizer for New Year fireworks.
 *
 * Respects Ommesh's Do not disturb schedule and notification sound preferences:
 * if quiet mode is on or all notification sounds are set to None, fireworks
 * start muted and play nothing unless the reader explicitly unmutes them.
 */

import { getNoticePrefs } from "./noticePrefs.js";
import { quietAt } from "./quiet.js";

export type BurstSoundKind = "normal" | "grand" | "mesh";

/** Whether celebratory sound is allowed right now under the user's quiet & sound settings. */
export function fireworksSoundAllowedNow(now = Date.now()): boolean {
  const prefs = getNoticePrefs();
  if (quietAt(prefs.quiet, now)) return false;
  const s = prefs.sounds;
  const anySound = s.direct !== "none" || s.chats !== "none" || s.nodes !== "none" || s.apps !== "none";
  return anySound;
}

export interface FireworksAudio {
  unlock: () => void;
  playLaunch: () => void;
  playBurst: (kind?: BurstSoundKind) => void;
  dispose: () => void;
}

/** Creates a gentle, self-contained firework synthesizer with zero external audio files. */
export function createFireworksAudio(): FireworksAudio {
  let ctx: AudioContext | null = null;
  let noiseBuffer: AudioBuffer | null = null;
  let disposed = false;

  const ensureContext = (): AudioContext | null => {
    if (disposed || typeof window === "undefined") return null;
    if (ctx) return ctx;
    const AudioCtx = window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtx) return null;
    try {
      ctx = new AudioCtx();
      // One shared 1-second white-noise buffer reused for every launch & bloom.
      const length = ctx.sampleRate;
      const buf = ctx.createBuffer(1, length, ctx.sampleRate);
      const data = buf.getChannelData(0);
      for (let i = 0; i < length; i++) {
        data[i] = Math.random() * 2 - 1;
      }
      noiseBuffer = buf;
      return ctx;
    } catch {
      return null;
    }
  };

  const unlock = (): void => {
    const ac = ensureContext();
    if (ac && ac.state === "suspended") {
      void ac.resume().catch(() => undefined);
    }
  };

  const playLaunch = (): void => {
    const ac = ensureContext();
    if (!ac || ac.state !== "running" || !noiseBuffer) return;
    const now = ac.currentTime;

    const src = ac.createBufferSource();
    src.buffer = noiseBuffer;
    const filter = ac.createBiquadFilter();
    filter.type = "bandpass";
    filter.Q.value = 5.5;
    filter.frequency.setValueAtTime(520, now);
    filter.frequency.exponentialRampToValueAtTime(1450, now + 0.32);

    const gain = ac.createGain();
    gain.gain.setValueAtTime(0.0001, now);
    gain.gain.linearRampToValueAtTime(0.022, now + 0.08);
    gain.gain.exponentialRampToValueAtTime(0.0001, now + 0.34);

    src.connect(filter);
    filter.connect(gain);
    gain.connect(ac.destination);
    src.start(now);
    src.stop(now + 0.36);
  };

  const playBurst = (kind: BurstSoundKind = "normal"): void => {
    const ac = ensureContext();
    if (!ac || ac.state !== "running" || !noiseBuffer) return;
    const now = ac.currentTime;
    const grand = kind === "grand";

    // 1. Soft warm low thump (no harsh clipping).
    const thump = ac.createOscillator();
    const thumpGain = ac.createGain();
    thump.type = "sine";
    thump.frequency.setValueAtTime(grand ? 128 : 108, now);
    thump.frequency.exponentialRampToValueAtTime(38, now + (grand ? 0.32 : 0.24));
    thumpGain.gain.setValueAtTime(0.0001, now);
    thumpGain.gain.linearRampToValueAtTime(grand ? 0.11 : 0.075, now + 0.012);
    thumpGain.gain.exponentialRampToValueAtTime(0.0001, now + (grand ? 0.34 : 0.26));
    thump.connect(thumpGain);
    thumpGain.connect(ac.destination);
    thump.start(now);
    thump.stop(now + 0.36);

    // 2. Soft airy bloom (low-pass sweeping noise).
    const bloom = ac.createBufferSource();
    bloom.buffer = noiseBuffer;
    const lp = ac.createBiquadFilter();
    lp.type = "bandpass";
    lp.Q.value = 0.85;
    lp.frequency.setValueAtTime(grand ? 1400 : 1050, now);
    lp.frequency.exponentialRampToValueAtTime(280, now + (grand ? 0.52 : 0.38));

    const bloomGain = ac.createGain();
    bloomGain.gain.setValueAtTime(0.0001, now);
    bloomGain.gain.linearRampToValueAtTime(grand ? 0.075 : 0.052, now + 0.018);
    bloomGain.gain.exponentialRampToValueAtTime(0.0001, now + (grand ? 0.54 : 0.40));
    bloom.connect(lp);
    lp.connect(bloomGain);
    bloomGain.connect(ac.destination);
    bloom.start(now);
    bloom.stop(now + 0.56);

    // 3. Delicate crystalline sparkle droplets (pentatonic overtones).
    const sparkles = kind === "mesh" ? [880, 1318.5, 1760] : grand ? [1568, 2093, 2637, 3136] : [1760, 2349, 2794];
    sparkles.forEach((freq, idx) => {
      const startAt = now + (kind === "mesh" ? idx * 0.055 : 0.05 + idx * 0.048 + Math.random() * 0.04);
      const osc = ac.createOscillator();
      const g = ac.createGain();
      osc.type = "triangle";
      osc.frequency.setValueAtTime(freq * (0.98 + Math.random() * 0.04), startAt);
      g.gain.setValueAtTime(0.0001, startAt);
      g.gain.linearRampToValueAtTime(kind === "mesh" ? 0.022 : 0.014, startAt + 0.01);
      g.gain.exponentialRampToValueAtTime(0.0001, startAt + 0.24);
      osc.connect(g);
      g.connect(ac.destination);
      osc.start(startAt);
      osc.stop(startAt + 0.26);
    });
  };

  const dispose = (): void => {
    disposed = true;
    if (ctx) {
      void ctx.close().catch(() => undefined);
      ctx = null;
    }
    noiseBuffer = null;
  };

  return { unlock, playLaunch, playBurst, dispose };
}
