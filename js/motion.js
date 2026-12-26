/** DirectDrop — M3 Expressive Interruptible Spring Engine (mass = 1) */
export const SPRINGS = Object.freeze({
  spatialFast: Object.freeze({ stiffness: 800, dampingRatio: 0.6 }),
  spatialDefault: Object.freeze({ stiffness: 380, dampingRatio: 0.8 }),
  spatialSlow: Object.freeze({ stiffness: 200, dampingRatio: 0.8 }),
  effectsFast: Object.freeze({ stiffness: 3800, dampingRatio: 1.0 }),
  effectsDefault: Object.freeze({ stiffness: 1600, dampingRatio: 1.0 }),
  effectsSlow: Object.freeze({ stiffness: 800, dampingRatio: 1.0 }),
});

const reducedMotionQuery = window.matchMedia('(prefers-reduced-motion: reduce)');
export const prefersReducedMotion = () => reducedMotionQuery.matches;
export const dampingCoefficient = (stiffness, dampingRatio) => 2 * dampingRatio * Math.sqrt(stiffness);

export class InterruptibleSpring {
  constructor(initialValue = 0, token = SPRINGS.spatialDefault, onUpdate = null) {
    this.value = initialValue;
    this.target = initialValue;
    this.velocity = 0;
    this.token = token;
    this.onUpdate = onUpdate;
    this._raf = null;
    this._lastTs = 0;
  }
  setTarget(nextTarget, token = this.token) {
    this.target = nextTarget;
    this.token = token;
    if (prefersReducedMotion()) {
      this.stop();
      this.value = nextTarget;
      this.velocity = 0;
      this.onUpdate?.(this.value, true);
      return;
    }
    if (!this._raf) {
      this._lastTs = performance.now();
      this._raf = requestAnimationFrame(this._step);
    }
  }
  stop() {
    if (this._raf) { cancelAnimationFrame(this._raf); this._raf = null; }
  }
  _step = (now) => {
    const dt = Math.min((now - this._lastTs) / 1000, 0.032);
    this._lastTs = now;
    const { stiffness, dampingRatio } = this.token;
    const c = dampingCoefficient(stiffness, dampingRatio);
    const deriv = (x, v) => [v, stiffness * (this.target - x) - c * v];
    const [k1x, k1v] = deriv(this.value, this.velocity);
    const [k2x, k2v] = deriv(this.value + 0.5 * dt * k1x, this.velocity + 0.5 * dt * k1v);
    const [k3x, k3v] = deriv(this.value + 0.5 * dt * k2x, this.velocity + 0.5 * dt * k2v);
    const [k4x, k4v] = deriv(this.value + dt * k3x, this.velocity + dt * k3v);
    this.value += (dt / 6) * (k1x + 2 * k2x + 2 * k3x + k4x);
    this.velocity += (dt / 6) * (k1v + 2 * k2v + 2 * k3v + k4v);
    if (Math.abs(this.target - this.value) < 0.001 && Math.abs(this.velocity) < 0.01) {
      this.value = this.target;
      this.velocity = 0;
      this._raf = null;
      this.onUpdate?.(this.value, true);
      return;
    }
    this.onUpdate?.(this.value, false);
    this._raf = requestAnimationFrame(this._step);
  };
}

export function springReveal(el, open, token = SPRINGS.spatialFast, onSettled = null) {
  if (!el) return;
  el._onSettled = onSettled;
  if (!el._spring) {
    const startVal = open ? 0 : 1;
    el._spring = new InterruptibleSpring(startVal, token, (val, done) => {
      const clamped = Math.max(0, Math.min(1, val));
      el.style.opacity = String(clamped);
      const scale = 0.94 + 0.06 * val;
      const ty = (1 - val) * 8;
      el.style.transform = `translateY(${ty.toFixed(2)}px) scale(${scale.toFixed(4)})`;
      if (done) {
        const isClosed = el._spring.target === 0;
        if (isClosed) {
          el.classList.add('hidden');
        } else {
          el.style.opacity = '';
          el.style.transform = '';
        }
        el._onSettled?.(!isClosed);
      }
    });
  }
  if (open) {
    if (el.classList.contains('hidden')) {
      el.style.opacity = '0';
      el.style.transform = 'translateY(8px) scale(0.94)';
      el.classList.remove('hidden');
    }
    el._spring.setTarget(1, token);
  } else {
    el._spring.setTarget(0, token);
  }
}
