import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { createPortal } from "react-dom";
import { t } from "../i18n/index.js";
import { useBackLayer } from "../lib/back.js";
import { haptic } from "../lib/haptic.js";
import { dismissNewYear, useNewYear } from "../lib/newYear.js";
import { createFireworksAudio, fireworksSoundAllowedNow, type BurstSoundKind, type FireworksAudio } from "../lib/newYearAudio.js";
import { canHover, isCapacitor } from "../lib/platform.js";
import { getActiveTheme, subscribeTheme } from "../theme/store.js";
import type { Theme } from "../theme/themes.js";
import { Button } from "../ui/Button.js";
import { CloseIcon, SoundIcon, SoundOffIcon } from "./Icons.js";

type BurstStyle = "peony" | "willow" | "mesh" | "crackle";

const MAX_TRAIL = 10;

interface Rocket {
  x: number;
  y: number;
  startX: number;
  startY: number;
  targetX: number;
  targetY: number;
  arcBend: number;
  color: string;
  secondary: string;
  style: BurstStyle;
  grand: boolean;
  interactive: boolean;
  trailX: Float32Array;
  trailY: Float32Array;
  trailHead: number;
  trailCount: number;
  elapsed: number;
  duration: number;
}

interface Spark {
  x: number;
  y: number;
  vx: number;
  vy: number;
  /** Fixed-size circular trail buffers: zero per-frame object/array allocations. */
  trailX: Float32Array;
  trailY: Float32Array;
  trailCap: number;
  trailHead: number;
  trailCount: number;
  color: string;
  size: number;
  age: number;
  life: number;
  drag: number;
  gravity: number;
  twinkle: boolean;
  phase: number;
  glitter: boolean;
}

interface PulseRing {
  x: number;
  y: number;
  radius: number;
  maxRadius: number;
  color: string;
  age: number;
  life: number;
  width: number;
  meshGlyph: boolean;
  accentColor: string;
}

interface FlashHalo {
  x: number;
  y: number;
  radius: number;
  color: string;
  age: number;
  life: number;
}

const DEFAULT_DURATION_S = 14.0;
const FADE_OUT_S = 0.7;
const REDUCED_DURATION_S = 10.5;
const MAX_SPARKS = 440;

/** Curated festive colour pairings that stay luminous over both dark and twilight-dimmed light themes. */
function shellPalettes(theme: Theme): [string, string][] {
  if (theme.look === "lcd") {
    return [[theme.tokens.text, theme.tokens.borderStrong]];
  }
  return [
    ["#ffd166", "#ff9f43"],
    ["#ff6b9d", "#ffd166"],
    ["#64dfdf", theme.tokens.accent],
    ["#c77dff", "#ff85a1"],
    [theme.tokens.accent, theme.tokens.success],
    ["#ffbe0b", "#fb5607"],
    ["#80ed99", "#56cfe1"],
  ];
}

function pick<T>(arr: readonly T[]): T {
  return arr[Math.floor(Math.random() * arr.length)]!;
}

/** Browser user-activation check so cold preview loads never trigger Chrome autoplay/vibrate warnings. */
function hasBrowserActivation(): boolean {
  if (isCapacitor()) return true;
  if (typeof navigator === "undefined") return false;
  const ua = (navigator as Navigator & { userActivation?: { hasBeenActive: boolean } }).userActivation;
  return ua ? ua.hasBeenActive : true;
}

/** Picks a burst target in the upper/side sky so fireworks frame the greeting card cleanly. */
function pickSkyTarget(w: number, h: number, lane?: "left" | "center" | "right"): { x: number; y: number } {
  if (lane === "left") {
    return { x: w * (0.14 + Math.random() * 0.21), y: h * (0.16 + Math.random() * 0.28) };
  }
  if (lane === "right") {
    return { x: w * (0.65 + Math.random() * 0.21), y: h * (0.16 + Math.random() * 0.28) };
  }
  if (lane === "center") {
    return { x: w * (0.37 + Math.random() * 0.26), y: h * (0.13 + Math.random() * 0.14) };
  }
  const x = w * (0.13 + Math.random() * 0.74);
  const nearCenter = Math.abs(x - w * 0.5) < Math.min(230, w * 0.27);
  const y = nearCenter ? h * (0.12 + Math.random() * 0.15) : h * (0.15 + Math.random() * 0.35);
  return { x, y };
}

/**
 * Full-screen New Year celebration overlay: live batched Canvas fireworks with
 * comet trails, Ommesh's mesh-hop starbursts, interactive tap-to-burst rockets,
 * soft procedural sound (muted automatically in Do not disturb), light haptics,
 * and a calm reduced-motion starlight fallback.
 */
export function NewYearOverlay() {
  const holiday = useNewYear();
  const active = holiday.active;
  if (!active) return null;
  return <NewYearStage key={active.id} year={active.year} />;
}

function NewYearStage({ year }: { year: number }) {
  const theme = useSyncExternalStore(subscribeTheme, getActiveTheme);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [closing, setClosing] = useState(false);
  const closingRef = useRef(false);
  const [reducedMotion] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia("(prefers-reduced-motion: reduce)").matches
      : false,
  );
  const [soundOn, setSoundOn] = useState(() => fireworksSoundAllowedNow());
  const soundOnRef = useRef(soundOn);
  soundOnRef.current = soundOn;

  const audioRef = useRef<FireworksAudio | null>(null);
  const lastHapticRef = useRef(0);
  const launchAtRef = useRef<((x: number, y: number, interactive?: boolean) => void) | null>(null);

  const beginClose = useCallback(() => {
    if (closingRef.current) return;
    closingRef.current = true;
    setClosing(true);
    window.setTimeout(() => {
      dismissNewYear();
    }, FADE_OUT_S * 1000);
  }, []);

  useBackLayer(true, beginClose);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        beginClose();
      }
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [beginClose]);

  useEffect(() => {
    const audio = createFireworksAudio();
    audioRef.current = audio;
    if (soundOnRef.current && hasBrowserActivation()) {
      audio.unlock();
    }
    return () => {
      audio.dispose();
      audioRef.current = null;
    };
  }, []);

  const triggerHaptic = useCallback(
    (force = false) => {
      if (reducedMotion || !hasBrowserActivation()) return;
      if (!force && !fireworksSoundAllowedNow()) return;
      const now = performance.now();
      if (!force && now - lastHapticRef.current < 380) return;
      lastHapticRef.current = now;
      haptic();
    },
    [reducedMotion],
  );

  // Reduced motion: calm starlight backdrop and gentle auto-close without rapid flashes.
  useEffect(() => {
    if (!reducedMotion) return;
    const timer = window.setTimeout(beginClose, REDUCED_DURATION_S * 1000);
    return () => window.clearTimeout(timer);
  }, [reducedMotion, beginClose]);

  useEffect(() => {
    if (reducedMotion) return;
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let width = window.innerWidth;
    let height = window.innerHeight;
    let dpr = Math.min(window.devicePixelRatio || 1, 1.5);

    const resize = () => {
      width = window.innerWidth;
      height = window.innerHeight;
      dpr = Math.min(window.devicePixelRatio || 1, 1.5);
      canvas.width = Math.max(1, Math.round(width * dpr));
      canvas.height = Math.max(1, Math.round(height * dpr));
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    };
    resize();

    const palettes = shellPalettes(theme);
    const isLcd = theme.look === "lcd";
    const rockets: Rocket[] = [];
    const sparks: Spark[] = [];
    const rings: PulseRing[] = [];
    const halos: FlashHalo[] = [];
    // Reusable colour-grouping map so all sparks render in ~30 batched draw calls instead of ~4,000.
    const byColor = new Map<string, Spark[]>();

    const stars = Array.from({ length: 38 }, () => ({
      x: Math.random(),
      y: Math.random() * 0.8,
      r: 0.8 + Math.random() * 1.4,
      phase: Math.random() * Math.PI * 2,
      speed: 1.4 + Math.random() * 2.2,
    }));

    let elapsed = 0;
    let autoEndAt = DEFAULT_DURATION_S;
    let nextVolleyAt = 1.55;
    let finaleDone = false;
    let openingStage = 0;

    const emitBurst = (x: number, y: number, style: BurstStyle, primary: string, secondary: string, grand: boolean, interactive = false) => {
      const compact = Math.min(width, height) < 560;
      const scale = (compact ? 0.78 : 1.05) * (grand ? 1.22 : 1.0);
      const count = style === "willow" ? (grand ? 64 : 48) : style === "mesh" ? (grand ? 56 : 44) : grand ? 72 : 54;

      if (!isLcd) {
        halos.push({
          x,
          y,
          radius: (grand ? 128 : 94) * scale,
          color: primary,
          age: 0,
          life: 0.42,
        });
      }

      if (style === "mesh") {
        rings.push({
          x,
          y,
          radius: 8,
          maxRadius: (grand ? 156 : 118) * scale,
          color: theme.tokens.success,
          age: 0,
          life: 1.02,
          width: 2.6,
          meshGlyph: true,
          accentColor: theme.tokens.accent,
        });
        rings.push({
          x,
          y,
          radius: 5,
          maxRadius: (grand ? 114 : 84) * scale,
          color: theme.tokens.accent,
          age: -0.09,
          life: 0.84,
          width: 1.8,
          meshGlyph: false,
          accentColor: theme.tokens.accent,
        });
      } else if (style === "crackle") {
        rings.push({
          x,
          y,
          radius: 6,
          maxRadius: 72 * scale,
          color: secondary,
          age: 0,
          life: 0.52,
          width: 1.6,
          meshGlyph: false,
          accentColor: primary,
        });
      }

      if (sparks.length + count > MAX_SPARKS) {
        sparks.splice(0, Math.min(sparks.length, sparks.length + count - MAX_SPARKS));
      }

      const trailCap = style === "willow" ? MAX_TRAIL : 7;
      for (let i = 0; i < count; i++) {
        const ratio = i / count;
        const angle =
          style === "mesh"
            ? ratio * Math.PI * 2 + (i % 2 === 0 ? 0 : 0.06)
            : ratio * Math.PI * 2 + (Math.random() - 0.5) * 0.22;
        const shellFactor =
          style === "crackle"
            ? i % 3 === 0
              ? 0.56
              : 0.92 + Math.random() * 0.22
            : style === "mesh"
              ? i % 2 === 0
                ? 1.06
                : 0.68
              : 0.42 + Math.random() * 0.72;
        const baseSpeed = style === "willow" ? 195 : 265;
        const speed = baseSpeed * scale * shellFactor;
        const color = isLcd ? (i % 3 === 0 ? secondary : primary) : i % 4 === 0 ? secondary : i % 9 === 0 ? "#fff6dc" : primary;
        const trailX = new Float32Array(trailCap);
        const trailY = new Float32Array(trailCap);
        trailX[0] = x;
        trailY[0] = y;
        sparks.push({
          x,
          y,
          vx: Math.cos(angle) * speed,
          vy: Math.sin(angle) * speed,
          trailX,
          trailY,
          trailCap,
          trailHead: 1 % trailCap,
          trailCount: 1,
          color,
          size: (style === "willow" ? 2.4 : 2.7) + Math.random() * 1.4,
          age: 0,
          life: (style === "willow" ? 1.8 : 1.25) + Math.random() * 0.55,
          drag: style === "willow" ? 0.964 : 0.952,
          gravity: style === "willow" ? 128 : 96,
          twinkle: style === "crackle" || style === "willow" || Math.random() < 0.48,
          phase: Math.random() * Math.PI * 2,
          glitter: style === "crackle" && i % 5 === 0,
        });
      }

      if (soundOnRef.current) {
        const soundKind: BurstSoundKind = style === "mesh" ? "mesh" : grand ? "grand" : "normal";
        audioRef.current?.playBurst(soundKind);
      }
      triggerHaptic(interactive);
    };

    const launchRocket = (
      targetX: number,
      targetY: number,
      opts?: { style?: BurstStyle; grand?: boolean; primary?: string; secondary?: string; interactive?: boolean; duration?: number },
    ) => {
      const style: BurstStyle = opts?.style ?? pick(["peony", "willow", "mesh", "crackle"]);
      const pair = style === "mesh" ? [theme.tokens.accent, theme.tokens.success] : pick(palettes);
      const primary = isLcd ? theme.tokens.text : (opts?.primary ?? pair[0]!);
      const secondary = isLcd ? theme.tokens.borderStrong : (opts?.secondary ?? pair[1]!);
      const startX = Math.max(width * 0.08, Math.min(width * 0.92, targetX + (Math.random() - 0.5) * Math.min(150, width * 0.22)));
      const startY = height + 12;
      const duration = opts?.duration ?? (opts?.interactive ? 0.36 : 0.44 + Math.random() * 0.16);

      rockets.push({
        x: startX,
        y: startY,
        startX,
        startY,
        targetX,
        targetY,
        arcBend: (Math.random() - 0.5) * 48,
        color: primary,
        secondary,
        style,
        grand: Boolean(opts?.grand),
        interactive: Boolean(opts?.interactive),
        trailX: new Float32Array(MAX_TRAIL),
        trailY: new Float32Array(MAX_TRAIL),
        trailHead: 0,
        trailCount: 0,
        elapsed: 0,
        duration,
      });

      if (soundOnRef.current) {
        audioRef.current?.playLaunch();
      }
    };

    launchAtRef.current = (x: number, y: number, interactive = true) => {
      const clampedX = Math.max(24, Math.min(width - 24, x));
      const clampedY = Math.max(24, Math.min(height * 0.82, y));
      launchRocket(clampedX, clampedY, { interactive, grand: Math.random() < 0.42 });
      if (interactive && !closingRef.current) {
        autoEndAt = Math.max(autoEndAt, elapsed + 4.8);
      }
    };

    let raf = 0;
    let last = performance.now();

    const tick = (now: number) => {
      const dt = Math.min(0.05, Math.max(0.001, (now - last) / 1000));
      last = now;
      elapsed += dt;

      if (!closingRef.current) {
        if (openingStage === 0 && elapsed >= 0.02) {
          openingStage = 1;
          const p = pickSkyTarget(width, height, "left");
          launchRocket(p.x, p.y, { style: "peony", grand: true, primary: "#ffd166", secondary: "#ff6b9d", duration: 0.36 });
        }
        if (openingStage === 1 && elapsed >= 0.18) {
          openingStage = 2;
          const p = pickSkyTarget(width, height, "right");
          launchRocket(p.x, p.y, { style: "willow", grand: true, primary: "#ffbe0b", secondary: "#fff2cc", duration: 0.36 });
        }
        if (openingStage === 2 && elapsed >= 0.4) {
          openingStage = 3;
          const p = pickSkyTarget(width, height, "center");
          launchRocket(p.x, p.y, { style: "mesh", grand: true, primary: theme.tokens.accent, secondary: theme.tokens.success, duration: 0.36 });
        }

        if (elapsed >= nextVolleyAt && elapsed < 7.6) {
          nextVolleyAt = elapsed + 0.88 + Math.random() * 0.44;
          const p = pickSkyTarget(width, height);
          launchRocket(p.x, p.y);
          if (Math.random() < 0.4) {
            const p2 = pickSkyTarget(width, height, p.x < width * 0.5 ? "right" : "left");
            launchRocket(p2.x, p2.y);
          }
        }

        if (!finaleDone && elapsed >= 8.0) {
          finaleDone = true;
          const left = pickSkyTarget(width, height, "left");
          const center = pickSkyTarget(width, height, "center");
          const right = pickSkyTarget(width, height, "right");
          launchRocket(left.x, left.y, { style: "willow", grand: true, primary: "#ffd166", secondary: "#ff9f43" });
          launchRocket(center.x, center.y, { style: "mesh", grand: true, primary: theme.tokens.accent, secondary: theme.tokens.success });
          launchRocket(right.x, right.y, { style: "crackle", grand: true, primary: "#ff6b9d", secondary: "#64dfdf" });
        }

        if (elapsed >= autoEndAt) {
          beginClose();
        }
      }

      ctx.clearRect(0, 0, width, height);

      // 1. Twinkling sky starlight batched into 2 alpha passes (2 fill calls instead of 38).
      const skyFade = Math.min(1, elapsed / 0.5);
      ctx.fillStyle = isLcd ? theme.tokens.text : "#fff6dc";
      for (let tier = 0; tier < 2; tier++) {
        ctx.globalAlpha = (tier === 0 ? 0.32 : 0.68) * skyFade * (isLcd ? 0.65 : 1);
        ctx.beginPath();
        for (const s of stars) {
          const bright = Math.sin(elapsed * s.speed + s.phase) >= 0 ? 1 : 0;
          if (bright !== tier) continue;
          const sx = s.x * width;
          const sy = s.y * height;
          if (isLcd) {
            ctx.rect(Math.round(sx / 3) * 3, Math.round(sy / 3) * 3, 2, 2);
          } else {
            ctx.moveTo(sx + s.r, sy);
            ctx.arc(sx, sy, s.r, 0, Math.PI * 2);
          }
        }
        ctx.fill();
      }

      // 2. Soft radial burst flash halos.
      for (let i = halos.length - 1; i >= 0; i--) {
        const h = halos[i]!;
        h.age += dt;
        if (h.age >= h.life) {
          halos.splice(i, 1);
          continue;
        }
        const k = 1 - h.age / h.life;
        const r = h.radius * (0.42 + 0.58 * (1 - k));
        const grad = ctx.createRadialGradient(h.x, h.y, 0, h.x, h.y, r);
        grad.addColorStop(0, h.color);
        grad.addColorStop(1, "transparent");
        ctx.globalAlpha = 0.34 * k * k;
        ctx.fillStyle = grad;
        ctx.beginPath();
        ctx.arc(h.x, h.y, r, 0, Math.PI * 2);
        ctx.fill();
      }

      // 3. Expanding Ommesh RF sonar rings & glowing 3-node hop emblem.
      for (let i = rings.length - 1; i >= 0; i--) {
        const ring = rings[i]!;
        ring.age += dt;
        if (ring.age < 0) continue;
        if (ring.age >= ring.life) {
          rings.splice(i, 1);
          continue;
        }
        const p = ring.age / ring.life;
        const ease = 1 - Math.pow(1 - p, 3);
        const rad = ring.radius + (ring.maxRadius - ring.radius) * ease;
        ctx.globalAlpha = (1 - p) * (isLcd ? 0.78 : 0.72);
        ctx.strokeStyle = isLcd ? theme.tokens.text : ring.color;
        ctx.lineWidth = Math.max(1, ring.width * (1 - p * 0.45));
        ctx.beginPath();
        ctx.arc(ring.x, ring.y, rad, 0, Math.PI * 2);
        ctx.stroke();

        if (ring.meshGlyph && p < 0.72) {
          const glyphAlpha = (1 - p / 0.72) * 0.85;
          const span = 18 + 14 * ease;
          const lx = ring.x - span;
          const ly = ring.y + span * 0.55;
          const ax = ring.x;
          const ay = ring.y - span * 0.55;
          const rx = ring.x + span;
          const ry = ring.y + span * 0.55;
          ctx.globalAlpha = glyphAlpha;
          ctx.strokeStyle = isLcd ? theme.tokens.text : ring.accentColor;
          ctx.lineWidth = 2.2;
          ctx.lineCap = "round";
          ctx.lineJoin = "round";
          ctx.beginPath();
          ctx.moveTo(lx, ly);
          ctx.lineTo(ax, ay);
          ctx.lineTo(rx, ry);
          ctx.stroke();
          ctx.fillStyle = isLcd ? theme.tokens.text : ring.accentColor;
          ctx.beginPath();
          ctx.arc(lx, ly, 3.2, 0, Math.PI * 2);
          ctx.moveTo(rx + 3.2, ry);
          ctx.arc(rx, ry, 3.2, 0, Math.PI * 2);
          ctx.fill();
          ctx.fillStyle = isLcd ? theme.tokens.text : ring.color;
          ctx.beginPath();
          ctx.arc(ax, ay, 3.8, 0, Math.PI * 2);
          ctx.fill();
        }
      }

      // 4. Rising rockets with 2-stage comet tails.
      ctx.lineCap = "round";
      for (let i = rockets.length - 1; i >= 0; i--) {
        const r = rockets[i]!;
        r.elapsed += dt;
        const p = Math.min(1, r.elapsed / r.duration);
        const ease = 1 - Math.pow(1 - p, 2.2);
        r.x = r.startX + (r.targetX - r.startX) * ease + Math.sin(p * Math.PI) * r.arcBend;
        r.y = r.startY + (r.targetY - r.startY) * ease;
        r.trailX[r.trailHead] = r.x;
        r.trailY[r.trailHead] = r.y;
        r.trailHead = (r.trailHead + 1) % MAX_TRAIL;
        if (r.trailCount < MAX_TRAIL) r.trailCount++;

        if (r.trailCount >= 2) {
          const oldest = (r.trailHead - r.trailCount + MAX_TRAIL) % MAX_TRAIL;
          const mid = (oldest + (r.trailCount >> 1)) % MAX_TRAIL;
          ctx.strokeStyle = isLcd ? theme.tokens.text : r.color;
          ctx.globalAlpha = 0.38;
          ctx.lineWidth = isLcd ? 1.5 : 1.6;
          ctx.beginPath();
          ctx.moveTo(r.trailX[oldest]!, r.trailY[oldest]!);
          ctx.lineTo(r.trailX[mid]!, r.trailY[mid]!);
          ctx.stroke();

          ctx.globalAlpha = 0.85;
          ctx.lineWidth = isLcd ? 2 : 2.6;
          ctx.beginPath();
          ctx.moveTo(r.trailX[mid]!, r.trailY[mid]!);
          ctx.lineTo(r.x, r.y);
          ctx.stroke();
        }
        ctx.globalAlpha = 0.98;
        ctx.fillStyle = isLcd ? theme.tokens.text : "#fffaf0";
        if (isLcd) {
          ctx.fillRect(Math.round(r.x / 3) * 3, Math.round(r.y / 3) * 3, 3, 3);
        } else {
          ctx.beginPath();
          ctx.arc(r.x, r.y, 2.8, 0, Math.PI * 2);
          ctx.fill();
        }

        if (p >= 1) {
          rockets.splice(i, 1);
          emitBurst(r.targetX, r.targetY, r.style, r.color, r.secondary, r.grand, r.interactive);
        }
      }

      // 5. Update sparks & bucket by colour so 440 sparks draw in ~30 batched canvas calls.
      for (const bucket of byColor.values()) bucket.length = 0;
      const dampScale = dt * 60;
      for (let i = sparks.length - 1; i >= 0; i--) {
        const s = sparks[i]!;
        s.age += dt;
        if (s.age >= s.life) {
          sparks.splice(i, 1);
          continue;
        }
        const damp = Math.pow(s.drag, dampScale);
        s.vx *= damp;
        s.vy = s.vy * damp + s.gravity * dt;
        s.x += s.vx * dt;
        s.y += s.vy * dt;
        s.trailX[s.trailHead] = s.x;
        s.trailY[s.trailHead] = s.y;
        s.trailHead = (s.trailHead + 1) % s.trailCap;
        if (s.trailCount < s.trailCap) s.trailCount++;

        let bucket = byColor.get(s.color);
        if (!bucket) {
          bucket = [];
          byColor.set(s.color, bucket);
        }
        bucket.push(s);
      }

      const prevComp = ctx.globalCompositeOperation;
      if (!isLcd) ctx.globalCompositeOperation = "lighter";
      ctx.lineCap = "round";

      if (isLcd) {
        for (const [color, bucket] of byColor) {
          if (bucket.length === 0) continue;
          ctx.fillStyle = color;
          // Two alpha passes for crisp monochrome pixel trails.
          for (let tier = 0; tier < 2; tier++) {
            ctx.globalAlpha = tier === 0 ? 0.42 : 0.88;
            ctx.beginPath();
            for (const s of bucket) {
              const p = s.age / s.life;
              const bright = p < 0.55 ? 1 : 0;
              if (bright !== tier) continue;
              const oldest = (s.trailHead - s.trailCount + s.trailCap) % s.trailCap;
              const mid = (oldest + (s.trailCount >> 1)) % s.trailCap;
              const sz = tier === 1 ? 3 : 2;
              ctx.rect(Math.round(s.x / 3) * 3, Math.round(s.y / 3) * 3, sz, sz);
              if (s.trailCount >= 3) {
                ctx.rect(Math.round(s.trailX[mid]! / 3) * 3, Math.round(s.trailY[mid]! / 3) * 3, 2, 2);
              }
            }
            ctx.fill();
          }
        }
      } else {
        // Batched colour-bucketed comet tails (outer dim tail + bright inner streak + tips).
        for (const [color, bucket] of byColor) {
          if (bucket.length === 0) continue;
          ctx.strokeStyle = color;
          ctx.fillStyle = color;

          // Two opacity tiers (bright vs fading) keep smooth fade-out in only 2×2 stroke calls per colour.
          for (let tier = 0; tier < 2; tier++) {
            const tierAlpha = tier === 0 ? 0.36 : 0.88;
            // Outer thinner tail: oldest -> mid
            ctx.globalAlpha = tierAlpha * 0.42;
            ctx.lineWidth = tier === 0 ? 1.2 : 1.7;
            ctx.beginPath();
            let hasTail = false;
            for (const s of bucket) {
              if (s.trailCount < 3) continue;
              const p = s.age / s.life;
              let a = 1 - p * p;
              if (s.twinkle && p > 0.42) a *= 0.4 + 0.6 * Math.abs(Math.sin(s.age * 24 + s.phase));
              if ((a >= 0.45 ? 1 : 0) !== tier) continue;
              const oldest = (s.trailHead - s.trailCount + s.trailCap) % s.trailCap;
              const mid = (oldest + (s.trailCount >> 1)) % s.trailCap;
              ctx.moveTo(s.trailX[oldest]!, s.trailY[oldest]!);
              ctx.lineTo(s.trailX[mid]!, s.trailY[mid]!);
              hasTail = true;
            }
            if (hasTail) ctx.stroke();

            // Inner bright streak: mid -> tip
            ctx.globalAlpha = tierAlpha;
            ctx.lineWidth = tier === 0 ? 1.8 : 2.6;
            ctx.beginPath();
            let hasInner = false;
            for (const s of bucket) {
              if (s.trailCount < 2) continue;
              const p = s.age / s.life;
              let a = 1 - p * p;
              if (s.twinkle && p > 0.42) a *= 0.4 + 0.6 * Math.abs(Math.sin(s.age * 24 + s.phase));
              if ((a >= 0.45 ? 1 : 0) !== tier) continue;
              const oldest = (s.trailHead - s.trailCount + s.trailCap) % s.trailCap;
              const mid = (oldest + (s.trailCount >> 1)) % s.trailCap;
              ctx.moveTo(s.trailX[mid]!, s.trailY[mid]!);
              ctx.lineTo(s.x, s.y);
              hasInner = true;
            }
            if (hasInner) ctx.stroke();
          }

          // Coloured tip dots in one batched fill.
          ctx.globalAlpha = 0.85;
          ctx.beginPath();
          let hasTip = false;
          for (const s of bucket) {
            const p = s.age / s.life;
            if (p < 0.32 || s.glitter) continue;
            const r = Math.max(1.0, s.size * 0.55 * (1 - p * 0.38));
            ctx.moveTo(s.x + r, s.y);
            ctx.arc(s.x, s.y, r, 0, Math.PI * 2);
            hasTip = true;
          }
          if (hasTip) ctx.fill();
        }

        // One shared white-hot core tip pass across all freshly burst / glittering sparks.
        ctx.fillStyle = "#fffdf5";
        ctx.globalAlpha = 0.94;
        ctx.beginPath();
        let hasHot = false;
        for (const s of sparks) {
          const p = s.age / s.life;
          if (p >= 0.32 && !s.glitter) continue;
          const r = Math.max(1.2, s.size * 0.62 * (1 - p * 0.3));
          ctx.moveTo(s.x + r, s.y);
          ctx.arc(s.x, s.y, r, 0, Math.PI * 2);
          hasHot = true;
        }
        if (hasHot) ctx.fill();
      }

      ctx.globalCompositeOperation = prevComp;
      ctx.globalAlpha = 1;

      raf = requestAnimationFrame(tick);
    };

    raf = requestAnimationFrame(tick);
    window.addEventListener("resize", resize);
    return () => {
      cancelAnimationFrame(raf);
      window.removeEventListener("resize", resize);
      launchAtRef.current = null;
    };
  }, [reducedMotion, theme, beginClose, triggerHaptic]);

  const handleBackdropPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest(".newyear-card")) return;
    if (soundOnRef.current) audioRef.current?.unlock();
    if (reducedMotion) {
      beginClose();
      return;
    }
    launchAtRef.current?.(e.clientX, e.clientY, true);
  };

  const toggleSound = () => {
    const next = !soundOn;
    setSoundOn(next);
    if (next) audioRef.current?.unlock();
  };

  return createPortal(
    <div
      className={["newyear-layer", closing ? "closing" : "", reducedMotion ? "reduced" : ""].filter(Boolean).join(" ")}
      role="dialog"
      aria-modal="true"
      aria-label={t("app.newYear.title", { year })}
      onPointerDown={handleBackdropPointerDown}
    >
      {!reducedMotion ? <canvas ref={canvasRef} className="newyear-canvas" aria-hidden="true" /> : null}
      <div className="newyear-card">
        <button
          type="button"
          className="newyear-close"
          aria-label={t("common.close")}
          onClick={beginClose}
        >
          <CloseIcon size={16} />
        </button>
        <div className="newyear-emblem" aria-hidden="true">
          <img src="./icon.svg" alt="" width={36} height={36} />
          <span className="newyear-year-pill">{year}</span>
        </div>
        <h2 className="newyear-title">{t("app.newYear.title", { year })}</h2>
        <p className="newyear-wish">{t("app.newYear.wish")}</p>
        {!reducedMotion ? (
          <p className="newyear-hint">{t(canHover() ? "app.newYear.tapHintMouse" : "app.newYear.tapHint")}</p>
        ) : null}
        <div className="newyear-actions">
          {!reducedMotion ? (
            <button
              type="button"
              className="newyear-sound"
              aria-label={t(soundOn ? "app.newYear.soundOn" : "app.newYear.soundOff")}
              title={t(soundOn ? "app.newYear.soundOn" : "app.newYear.soundOff")}
              onClick={toggleSound}
            >
              {soundOn ? <SoundIcon size={16} /> : <SoundOffIcon size={16} />}
            </button>
          ) : null}
          <Button variant="primary" onClick={beginClose}>
            {t("app.newYear.continue")}
          </Button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
