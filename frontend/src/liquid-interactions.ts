import {
  createSpring,
  prefersReducedMotion,
  type LiquidSpring,
} from "./liquid-spring";
import { isLiquidGlassPreset } from "./theme-presets";

const INTERACTIVE_SELECTOR = [
  ".primary",
  ".secondary",
  ".sidebar .nav-item",
  ".sidebar .icon-button",
  ".global-mini-player .icon-button",
  ".global-mini-track",
  ".theme-swatch-card",
  ".appearance-mode-card",
  ".appearance-theme-card",
  ".library-tabs:not(.library-tabs-vertical) button",
  ".collection-tabs button",
  ".filter-group button",
  ".library-modes button",
  ".plugin-archive-chip",
  ".preload-preset-chip",
  ".theme-mode-group button",
  ".theme-density-switch button",
  ".np-tool-btn",
  ".daily-filter-btn",
  ".theme-toggle-pill",
  ".theme-picker-more",
  ".theme-glass-preset-btn",
].join(", ");

const WIDE_CARD_SELECTOR =
  ".appearance-mode-card, .appearance-theme-card, .global-mini-track, .theme-swatch-card";

const PRESS_STIFFNESS = 417.6;
const PRESS_DAMPING = 29.2;
const RELEASE_STIFFNESS = 230;
const RELEASE_DAMPING = 23.7;

function isLiquidActive(): boolean {
  if (typeof document === "undefined") return false;
  return isLiquidGlassPreset(document.documentElement.dataset.preset || "");
}

function isDisabledTarget(el: HTMLElement): boolean {
  if (el.getAttribute("aria-disabled") === "true") return true;
  if ("disabled" in el && Boolean((el as HTMLButtonElement).disabled)) {
    return true;
  }
  return false;
}

function matchInteractiveTarget(
  rawTarget: EventTarget | null,
): HTMLElement | null {
  if (!(rawTarget instanceof Element)) return null;
  const matched = rawTarget.closest<HTMLElement>(INTERACTIVE_SELECTOR);
  if (!matched || isDisabledTarget(matched)) return null;
  // Never scale floating dock container or toast root (preserves translateX(-50%) centering).
  if (matched.classList.contains("player-dock") || matched.id === "toast") {
    return null;
  }
  return matched;
}

function writePointerOrigin(el: HTMLElement, clientX: number, clientY: number) {
  const rect = el.getBoundingClientRect();
  const x = Math.max(0, Math.min(rect.width, clientX - rect.left));
  const y = Math.max(0, Math.min(rect.height, clientY - rect.top));
  el.style.setProperty("--lg-x", `${x.toFixed(1)}px`);
  el.style.setProperty("--lg-y", `${y.toFixed(1)}px`);
}

function computePressScale(el: HTMLElement, pointerType: string): number {
  if (pointerType === "touch") return 1.04;
  if (el.matches(WIDE_CARD_SELECTOR)) return 1.014;
  return 1.028;
}

export function installLiquidInteractions(): () => void {
  if (typeof document === "undefined") return () => {};

  const springs = new WeakMap<HTMLElement, LiquidSpring>();
  const pressedSet = new Set<HTMLElement>();
  let pressedEl: HTMLElement | null = null;
  let hoveredEl: HTMLElement | null = null;

  const clearElementAttrs = (el: HTMLElement) => {
    el.style.removeProperty("--lg-press-scale");
    el.removeAttribute("data-lg-pressed");
    if (hoveredEl !== el) {
      el.style.removeProperty("--lg-x");
      el.style.removeProperty("--lg-y");
    }
  };

  const getOrCreateSpring = (el: HTMLElement): LiquidSpring => {
    const existing = springs.get(el);
    if (existing) return existing;

    const spring = createSpring(
      1,
      PRESS_STIFFNESS,
      PRESS_DAMPING,
      (val, vel) => {
        if (!el.isConnected) {
          spring.stop();
          pressedSet.delete(el);
          return;
        }
        if (!pressedSet.has(el) && Math.abs(val - 1) <= 1e-4 && vel === 0) {
          clearElementAttrs(el);
          return;
        }
        el.style.setProperty("--lg-press-scale", val.toFixed(4));
      },
    );
    springs.set(el, spring);
    return spring;
  };

  const releasePressed = (instant = false) => {
    if (!pressedEl) return;
    const el = pressedEl;
    pressedEl = null;
    pressedSet.delete(el);
    el.removeAttribute("data-lg-pressed");

    const spring = springs.get(el);
    if (!spring) {
      clearElementAttrs(el);
      return;
    }
    spring.tune(RELEASE_STIFFNESS, RELEASE_DAMPING);
    spring.set(1, instant);
  };

  const clearHover = (el: HTMLElement | null) => {
    if (!el) return;
    if (!pressedSet.has(el)) {
      el.style.removeProperty("--lg-x");
      el.style.removeProperty("--lg-y");
    }
  };

  const onPointerDown = (event: PointerEvent) => {
    if (!isLiquidActive()) return;
    if (event.pointerType === "mouse" && event.button !== 0) return;

    const target = matchInteractiveTarget(event.target);
    if (!target) return;

    if (pressedEl && pressedEl !== target) {
      releasePressed();
    }

    pressedEl = target;
    pressedSet.add(target);
    writePointerOrigin(target, event.clientX, event.clientY);
    target.setAttribute("data-lg-pressed", "");

    if (prefersReducedMotion()) return;

    const spring = getOrCreateSpring(target);
    spring.tune(PRESS_STIFFNESS, PRESS_DAMPING);
    spring.set(computePressScale(target, event.pointerType));
  };

  const onPointerMove = (event: PointerEvent) => {
    if (!isLiquidActive()) return;

    if (pressedEl) {
      writePointerOrigin(pressedEl, event.clientX, event.clientY);
      return;
    }

    if (event.pointerType === "touch") return;

    const nextHover = matchInteractiveTarget(event.target);
    if (hoveredEl && hoveredEl !== nextHover) {
      const prevHover = hoveredEl;
      hoveredEl = null;
      clearHover(prevHover);
    }
    if (nextHover) {
      hoveredEl = nextHover;
      writePointerOrigin(nextHover, event.clientX, event.clientY);
    }
  };

  const onPointerUp = () => {
    if (!pressedEl) return;
    releasePressed();
  };

  const onPointerCancel = () => {
    if (!pressedEl) return;
    releasePressed();
  };

  const onPointerOut = (event: PointerEvent) => {
    if (
      hoveredEl &&
      event.target instanceof Node &&
      hoveredEl.contains(event.target) &&
      (!(event.relatedTarget instanceof Node) ||
        !hoveredEl.contains(event.relatedTarget))
    ) {
      const prev = hoveredEl;
      hoveredEl = null;
      clearHover(prev);
    }

    if (
      pressedEl &&
      event.target instanceof Node &&
      pressedEl.contains(event.target) &&
      (!(event.relatedTarget instanceof Node) ||
        !pressedEl.contains(event.relatedTarget))
    ) {
      releasePressed();
    }
  };

  const onWindowBlur = () => {
    const prevHover = hoveredEl;
    hoveredEl = null;
    clearHover(prevHover);
    releasePressed(true);
  };

  const onVisibilityChange = () => {
    if (document.hidden) {
      onWindowBlur();
    }
  };

  document.addEventListener("pointerdown", onPointerDown, { passive: true });
  document.addEventListener("pointermove", onPointerMove, { passive: true });
  document.addEventListener("pointerup", onPointerUp, { passive: true });
  document.addEventListener("pointercancel", onPointerCancel, {
    passive: true,
  });
  document.addEventListener("pointerout", onPointerOut, { passive: true });
  window.addEventListener("blur", onWindowBlur, { passive: true });
  document.addEventListener("visibilitychange", onVisibilityChange, {
    passive: true,
  });

  return () => {
    onWindowBlur();
    document.removeEventListener("pointerdown", onPointerDown);
    document.removeEventListener("pointermove", onPointerMove);
    document.removeEventListener("pointerup", onPointerUp);
    document.removeEventListener("pointercancel", onPointerCancel);
    document.removeEventListener("pointerout", onPointerOut);
    window.removeEventListener("blur", onWindowBlur);
    document.removeEventListener("visibilitychange", onVisibilityChange);
  };
}
