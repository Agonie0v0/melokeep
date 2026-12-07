import test from "node:test";
import assert from "node:assert/strict";
import { createSpring, prefersReducedMotion } from "../src/liquid-spring.ts";

function withMockEnvironment(fn) {
  const prevWindow = globalThis.window;
  const prevDocument = globalThis.document;
  const prevRAF = globalThis.requestAnimationFrame;
  const prevCancel = globalThis.cancelAnimationFrame;

  let nextId = 1;
  const queue = new Map();
  let reducedMotion = false;

  globalThis.window = {
    matchMedia: (query) => ({
      matches: query === "(prefers-reduced-motion: reduce)" && reducedMotion,
      media: query,
    }),
  };
  globalThis.document = { hidden: false };
  globalThis.requestAnimationFrame = (cb) => {
    const id = nextId++;
    queue.set(id, cb);
    return id;
  };
  globalThis.cancelAnimationFrame = (id) => {
    queue.delete(id);
  };

  const stepFrames = (count, stepMs = 16) => {
    let time = 16;
    for (let i = 0; i < count && queue.size > 0; i += 1) {
      const batch = Array.from(queue.entries());
      queue.clear();
      for (const [, cb] of batch) {
        cb(time);
      }
      time += stepMs;
    }
  };

  try {
    return fn({
      setReducedMotion: (value) => {
        reducedMotion = value;
      },
      setHidden: (value) => {
        globalThis.document.hidden = value;
      },
      pendingFrameCount: () => queue.size,
      stepFrames,
    });
  } finally {
    globalThis.window = prevWindow;
    globalThis.document = prevDocument;
    globalThis.requestAnimationFrame = prevRAF;
    globalThis.cancelAnimationFrame = prevCancel;
  }
}

test("underdamped spring overshoots, converges to target, and idles RAF cleanly", () => {
  withMockEnvironment(({ pendingFrameCount, stepFrames }) => {
    const samples = [];
    const spring = createSpring(1, 417.6, 29.2, (val, vel) => {
      samples.push({ val, vel });
    });

    spring.set(1.04);
    assert.equal(pendingFrameCount(), 1);
    stepFrames(120, 16);

    assert.equal(pendingFrameCount(), 0);
    assert.equal(spring.getValue(), 1.04);
    assert.equal(spring.getVelocity(), 0);
    assert.ok(samples.some((s) => s.val > 1.04));
    assert.deepEqual(samples.at(-1), { val: 1.04, vel: 0 });
  });
});

test("critically damped and overdamped springs converge cleanly without overshoot", () => {
  withMockEnvironment(({ pendingFrameCount, stepFrames }) => {
    const critSamples = [];
    const crit = createSpring(0, 1024, 64, (val) => critSamples.push(val));
    crit.set(240);
    stepFrames(100, 16);
    assert.equal(pendingFrameCount(), 0);
    assert.equal(crit.getValue(), 240);
    assert.ok(critSamples.every((v) => v <= 240.01));

    const overSamples = [];
    const over = createSpring(0, 100, 40, (val) => overSamples.push(val));
    over.set(120);
    stepFrames(400, 16);
    assert.equal(pendingFrameCount(), 0);
    assert.equal(over.getValue(), 120);
    assert.ok(overSamples.every((v) => v <= 120.001));
  });
});

test("instant flag, reduced-motion, and hidden document snap synchronously without RAF", () => {
  withMockEnvironment(({ setReducedMotion, setHidden, pendingFrameCount }) => {
    const painted = [];
    const spring = createSpring(10, 1024, 58.9, (val, vel) =>
      painted.push({ val, vel }),
    );

    spring.set(90, true);
    assert.equal(pendingFrameCount(), 0);
    assert.equal(spring.getValue(), 90);
    assert.deepEqual(painted.at(-1), { val: 90, vel: 0 });

    setReducedMotion(true);
    assert.equal(prefersReducedMotion(), true);
    spring.set(180);
    assert.equal(pendingFrameCount(), 0);
    assert.equal(spring.getValue(), 180);
    assert.deepEqual(painted.at(-1), { val: 180, vel: 0 });

    setReducedMotion(false);
    setHidden(true);
    spring.set(260);
    assert.equal(pendingFrameCount(), 0);
    assert.equal(spring.getValue(), 260);
    assert.deepEqual(painted.at(-1), { val: 260, vel: 0 });
  });
});

test("stop halts motion and concurrent springs share one RAF loop until all settle", () => {
  withMockEnvironment(({ pendingFrameCount, stepFrames }) => {
    let aPaints = 0;
    let bPaints = 0;
    const springA = createSpring(0, 1024, 58.9, () => {
      aPaints += 1;
    });
    const springB = createSpring(50, 230, 23.7, () => {
      bPaints += 1;
    });

    springA.set(200);
    springB.set(180);
    assert.equal(pendingFrameCount(), 1);

    stepFrames(3, 16);
    assert.equal(pendingFrameCount(), 1);
    assert.ok(aPaints >= 3);
    assert.ok(bPaints >= 3);

    springA.stop();
    assert.equal(springA.getVelocity(), 0);
    const frozenA = springA.getValue();
    assert.equal(pendingFrameCount(), 1);

    stepFrames(120, 16);
    assert.equal(springA.getValue(), frozenA);
    assert.equal(springB.getValue(), 180);
    assert.equal(pendingFrameCount(), 0);

    springB.tune(417.6, 29.2);
    springB.paint();
    assert.ok(bPaints > 1);
  });
});
