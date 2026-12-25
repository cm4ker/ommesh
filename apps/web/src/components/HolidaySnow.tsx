import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { createPortal } from "react-dom";
import { isHolidayControlsVisible, useNewYear } from "../lib/newYear.js";
import { getActiveTheme, subscribeTheme } from "../theme/store.js";

interface Flake {
  x: number;
  y: number;
  radius: number;
  speedY: number;
  driftAmp: number;
  driftFreq: number;
  phase: number;
  /** Depth bucket 0 (far), 1 (mid), 2 (near) so all flakes draw in 3 batched fills. */
  layer: 0 | 1 | 2;
}

/** 30 fps is indistinguishable for slow-drifting snow and cuts continuous GPU/battery work in half. */
const SNOW_FRAME_MS = 1000 / 30;
const LAYER_ALPHAS = [0.18, 0.28, 0.40] as const;

function useReducedMotion(): boolean {
  const [reduced, setReduced] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia("(prefers-reduced-motion: reduce)").matches
      : false,
  );
  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    const onChange = () => setReduced(mq.matches);
    onChange();
    mq.addEventListener("change", onChange);
    return () => mq.removeEventListener("change", onChange);
  }, []);
  return reduced;
}

function parseHexRgb(hex: string): [number, number, number] {
  const clean = hex.replace("#", "");
  if (clean.length === 3) {
    return [
      parseInt(clean[0]! + clean[0]!, 16),
      parseInt(clean[1]! + clean[1]!, 16),
      parseInt(clean[2]! + clean[2]!, 16),
    ];
  }
  return [
    parseInt(clean.slice(0, 2), 16) || 255,
    parseInt(clean.slice(2, 4), 16) || 255,
    parseInt(clean.slice(4, 6), 16) || 255,
  ];
}

function createFlakes(width: number, height: number): Flake[] {
  const count = Math.max(22, Math.min(44, Math.round((width * height) / 30_000)));
  const out: Flake[] = [];
  for (let i = 0; i < count; i++) {
    const depth = Math.random();
    const layer: 0 | 1 | 2 = depth < 0.38 ? 0 : depth < 0.76 ? 1 : 2;
    out.push({
      x: Math.random() * width,
      y: Math.random() * height,
      radius: 1.1 + depth * 2.0,
      speedY: 14 + depth * 26,
      driftAmp: 6 + depth * 15,
      driftFreq: 0.45 + Math.random() * 0.7,
      phase: Math.random() * Math.PI * 2,
      layer,
    });
  }
  return out;
}

/**
 * Subtle seasonal snowfall painted over the app during the New Year window
 * (December 20 through January 10). Takes no pointer input, renders at 30 fps
 * in 3 batched fill calls with zero per-frame allocations, pauses when hidden
 * or while the midnight fireworks overlay is playing, and turns off when the
 * system asks for reduced motion.
 */
export function HolidaySnow() {
  const holiday = useNewYear();
  const theme = useSyncExternalStore(subscribeTheme, getActiveTheme);
  const reducedMotion = useReducedMotion();
  const canvasRef = useRef<HTMLCanvasElement>(null);

  const visible = isHolidayControlsVisible(holiday) && holiday.snowEnabled && !reducedMotion && holiday.active === null;

  useEffect(() => {
    if (!visible) return;
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let width = window.innerWidth;
    let height = window.innerHeight;
    // Soft small snowflakes do not need >1.25x backing buffers; keeps GPU fill-rate minimal.
    let dpr = Math.min(window.devicePixelRatio || 1, 1.25);

    const resize = () => {
      width = window.innerWidth;
      height = window.innerHeight;
      dpr = Math.min(window.devicePixelRatio || 1, 1.25);
      canvas.width = Math.max(1, Math.round(width * dpr));
      canvas.height = Math.max(1, Math.round(height * dpr));
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    };
    resize();

    let flakes = createFlakes(width, height);
    const isLcd = theme.look === "lcd";
    const isDark = theme.appearance === "dark";
    const [ar, ag, ab] = parseHexRgb(theme.tokens.accent);
    const [tr, tg, tb] = parseHexRgb(theme.tokens.text);
    const rgb = isLcd
      ? `${tr} ${tg} ${tb}`
      : isDark
        ? `${Math.round(235 + (ar - 235) * 0.14)} ${Math.round(244 + (ag - 244) * 0.14)} 255`
        : `${Math.round(ar * 0.45 + tr * 0.55)} ${Math.round(ag * 0.45 + tg * 0.55)} ${Math.round(ab * 0.45 + tb * 0.55)}`;
    const alphaScale = isLcd || !isDark ? 0.72 : 1.0;
    // Pre-computed CSS colours for the 3 depth buckets (zero per-frame string allocations).
    const layerStyles = LAYER_ALPHAS.map((a) => `rgb(${rgb} / ${(a * alphaScale).toFixed(3)})`);

    let raf = 0;
    let lastDraw = performance.now();
    let elapsed = 0;

    const tick = (now: number) => {
      raf = 0;
      if (document.visibilityState !== "visible") return;
      const sinceLast = now - lastDraw;
      if (sinceLast < SNOW_FRAME_MS) {
        raf = requestAnimationFrame(tick);
        return;
      }
      const dt = Math.min(0.08, Math.max(0, sinceLast / 1000));
      lastDraw = now;
      elapsed += dt;

      for (const f of flakes) {
        f.y += f.speedY * dt;
        if (f.y > height + 8) {
          f.y = -8;
          f.x = Math.random() * width;
        }
      }

      ctx.clearRect(0, 0, width, height);

      // 3 batched passes (one per depth layer) instead of one draw call per flake.
      for (let layer = 0; layer < 3; layer++) {
        ctx.fillStyle = layerStyles[layer]!;
        ctx.beginPath();
        for (const f of flakes) {
          if (f.layer !== layer) continue;
          const drawX = f.x + Math.sin(elapsed * f.driftFreq + f.phase) * f.driftAmp;
          if (isLcd) {
            const px = Math.round(drawX / 3) * 3;
            const py = Math.round(f.y / 3) * 3;
            const size = f.radius > 2.2 ? 3 : 2;
            ctx.rect(px, py, size, size);
          } else {
            ctx.moveTo(drawX + f.radius, f.y);
            ctx.arc(drawX, f.y, f.radius, 0, Math.PI * 2);
          }
        }
        ctx.fill();
      }

      raf = requestAnimationFrame(tick);
    };

    const start = () => {
      if (raf || document.visibilityState !== "visible") return;
      lastDraw = performance.now() - SNOW_FRAME_MS;
      raf = requestAnimationFrame(tick);
    };
    const onResize = () => {
      resize();
      flakes = createFlakes(width, height);
    };
    const onVisibility = () => {
      if (document.visibilityState === "visible") start();
      else if (raf) {
        cancelAnimationFrame(raf);
        raf = 0;
      }
    };

    start();
    window.addEventListener("resize", onResize);
    document.addEventListener("visibilitychange", onVisibility);

    return () => {
      if (raf) cancelAnimationFrame(raf);
      window.removeEventListener("resize", onResize);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, [visible, theme]);

  if (!visible) return null;

  return createPortal(
    <canvas ref={canvasRef} className="holiday-snow" aria-hidden="true" />,
    document.body,
  );
}
