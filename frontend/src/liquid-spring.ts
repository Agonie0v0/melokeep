export type SpringPaintCallback = (value: number, velocity: number) => void;

export interface LiquidSpring {
  set: (target: number, instant?: boolean, velocity?: number) => void;
  tune: (stiffness: number, damping: number) => void;
  paint: () => void;
  stop: () => void;
  getValue: () => number;
  getVelocity: () => number;
}

interface SpringRunner {
  step: (dt: number) => boolean;
  snapToTarget: () => void;
}

const EPS_VALUE = 1e-4;
const EPS_VELOCITY = 1e-3;
const CRIT_EPS = 1e-4;

const moving = new Set<SpringRunner>();
let rafId: number | null = null;
let lastTimestamp: number | null = null;

export function prefersReducedMotion(): boolean {
  try {
    return (
      typeof globalThis.window?.matchMedia === "function" &&
      globalThis.window.matchMedia("(prefers-reduced-motion: reduce)").matches
    );
  } catch {
    return false;
  }
}

function isDocumentHidden(): boolean {
  try {
    return typeof document !== "undefined" && Boolean(document.hidden);
  } catch {
    return false;
  }
}

function scheduleTick() {
  if (rafId !== null || moving.size === 0) return;
  if (typeof globalThis.requestAnimationFrame !== "function") {
    for (const runner of Array.from(moving)) {
      runner.snapToTarget();
    }
    moving.clear();
    lastTimestamp = null;
    return;
  }
  rafId = globalThis.requestAnimationFrame(tick);
}

function stopLoopIfIdle() {
  if (moving.size > 0) return;
  if (rafId !== null && typeof globalThis.cancelAnimationFrame === "function") {
    globalThis.cancelAnimationFrame(rafId);
  }
  rafId = null;
  lastTimestamp = null;
}

function tick(time: number) {
  rafId = null;
  if (moving.size === 0) {
    lastTimestamp = null;
    return;
  }

  if (isDocumentHidden() || prefersReducedMotion()) {
    for (const runner of Array.from(moving)) {
      runner.snapToTarget();
    }
    moving.clear();
    lastTimestamp = null;
    return;
  }

  const prev = lastTimestamp === null ? time - 1000 / 60 : lastTimestamp;
  lastTimestamp = time;
  const dt = Math.min(0.1, Math.max(0, (time - prev) / 1000));

  for (const runner of Array.from(moving)) {
    const active = runner.step(dt);
    if (!active) {
      moving.delete(runner);
    }
  }

  if (moving.size > 0) {
    scheduleTick();
  } else {
    lastTimestamp = null;
  }
}

function advanceAnalytical(
  displacement: number,
  velocity: number,
  stiffness: number,
  damping: number,
  dt: number,
): [number, number] {
  if (dt <= 0) return [displacement, velocity];
  const omega0 = Math.sqrt(stiffness);
  const zeta = damping / (2 * omega0);

  if (Math.abs(zeta - 1) < CRIT_EPS) {
    const exp = Math.exp(-omega0 * dt);
    const c1 = displacement;
    const c2 = velocity + omega0 * displacement;
    const nextX = exp * (c1 + c2 * dt);
    const nextV = exp * (velocity - omega0 * c2 * dt);
    return [nextX, nextV];
  }

  if (zeta < 1) {
    const omegaD = omega0 * Math.sqrt(1 - zeta * zeta);
    const exp = Math.exp(-zeta * omega0 * dt);
    const a = displacement;
    const b = (velocity + zeta * omega0 * displacement) / omegaD;
    const cos = Math.cos(omegaD * dt);
    const sin = Math.sin(omegaD * dt);
    const nextX = exp * (a * cos + b * sin);
    const nextV =
      exp *
      ((b * omegaD - a * zeta * omega0) * cos -
        (a * omegaD + b * zeta * omega0) * sin);
    return [nextX, nextV];
  }

  const root = Math.sqrt(zeta * zeta - 1);
  const r1 = -omega0 * (zeta - root);
  const r2 = -omega0 * (zeta + root);
  const denom = r2 - r1;
  const c2 = (velocity - r1 * displacement) / denom;
  const c1 = displacement - c2;
  const e1 = Math.exp(r1 * dt);
  const e2 = Math.exp(r2 * dt);
  const nextX = c1 * e1 + c2 * e2;
  const nextV = c1 * r1 * e1 + c2 * r2 * e2;
  return [nextX, nextV];
}

export function createSpring(
  initialValue: number,
  initialStiffness: number,
  initialDamping: number,
  onPaint: SpringPaintCallback,
): LiquidSpring {
  let value = initialValue;
  let target = initialValue;
  let velocity = 0;
  let stiffness = initialStiffness;
  let damping = Math.max(0, initialDamping);

  const settleAt = (nextValue: number) => {
    value = nextValue;
    target = nextValue;
    velocity = 0;
    moving.delete(runner);
    stopLoopIfIdle();
    onPaint(value, 0);
  };

  const runner: SpringRunner = {
    step(dt: number) {
      if (stiffness <= 0) {
        value = target;
        velocity = 0;
        onPaint(value, 0);
        return false;
      }

      const [nextDisp, nextVel] = advanceAnalytical(
        value - target,
        velocity,
        stiffness,
        damping,
        dt,
      );

      if (Math.abs(nextDisp) < EPS_VALUE && Math.abs(nextVel) < EPS_VELOCITY) {
        value = target;
        velocity = 0;
        onPaint(value, 0);
        return false;
      }

      value = target + nextDisp;
      velocity = nextVel;
      onPaint(value, velocity);
      return true;
    },
    snapToTarget() {
      value = target;
      velocity = 0;
      onPaint(value, 0);
    },
  };

  return {
    set(nextTarget: number, instant?: boolean, nextVelocity?: number) {
      target = nextTarget;
      if (nextVelocity !== undefined) {
        velocity = nextVelocity;
      }

      if (
        instant ||
        stiffness <= 0 ||
        isDocumentHidden() ||
        prefersReducedMotion()
      ) {
        settleAt(nextTarget);
        return;
      }

      if (
        Math.abs(value - target) < EPS_VALUE &&
        Math.abs(velocity) < EPS_VELOCITY
      ) {
        settleAt(nextTarget);
        return;
      }

      moving.add(runner);
      scheduleTick();
    },

    tune(nextStiffness: number, nextDamping: number) {
      stiffness = nextStiffness;
      damping = Math.max(0, nextDamping);
    },

    paint() {
      onPaint(value, velocity);
    },

    stop() {
      velocity = 0;
      target = value;
      moving.delete(runner);
      stopLoopIfIdle();
    },

    getValue() {
      return value;
    },

    getVelocity() {
      return velocity;
    },
  };
}
