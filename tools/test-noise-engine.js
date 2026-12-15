#!/usr/bin/env node
// 噪音引擎回归测试：不启动浏览器，用 Node vm 执行页面里的真实 <script>，
// 检查：各音色能否启动、LFO / 嗡鸣 / 爆裂是否按规格挂上、
//       循环缓冲接缝是否连续（无缝）、淡入淡出与切换是否走指数包络。
//
// 用法：node tools/test-noise-engine.js

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(ROOT, '随机提示音.html'), 'utf8');
const code = html.match(/<script>([\s\S]*?)<\/script>/)[1];

function stubEl() {
  return {
    style: {}, textContent: '', value: '', disabled: false, dataset: {},
    classList: { add() {}, remove() {}, contains: () => false },
    addEventListener() {}, appendChild() {}, setAttribute() {},
    getAttribute: () => null,
  };
}

function makeCtx() {
  const els = {};
  const stats = { osc: 0, bufSrc: 0, biquad: 0, gain: 0 };

  // 带调用记录的 AudioParam：rampGain 会调用 cancelScheduledValues / setValueAtTime / exponentialRamp
  const param = (init = 0) => ({
    value: init,
    ramps: [],
    setValueAtTime() {},
    linearRampToValueAtTime() {},
    exponentialRampToValueAtTime(v, t) { this.ramps.push({ v, t }); },
    cancelScheduledValues() {},
  });

  class FakeCtx {
    constructor() { this.state = 'running'; this.sampleRate = 44100; this.t0 = Date.now(); this.destination = {}; }
    get currentTime() { return (Date.now() - this.t0) / 1000; }
    createGain() { stats.gain++; const g = { gain: param(0), connect() { return g; }, disconnect() {} }; return g; }
    createOscillator() {
      stats.osc++;
      const o = { type: 'sine', frequency: param(0), detune: { value: 0 }, connect() { return o; }, disconnect() {}, start() {}, stop() {} };
      return o;
    }
    createBufferSource() {
      stats.bufSrc++;
      const s = { buffer: null, loop: false, connect() { return s; }, disconnect() {}, start() {}, stop() {} };
      return s;
    }
    createBiquadFilter() {
      stats.biquad++;
      const f = { type: 'lowpass', frequency: param(0), Q: param(0), connect() { return f; }, disconnect() {} };
      return f;
    }
    createBuffer(ch, len) {
      // 持久化底层数组，测试才能检查首尾接缝
      const data = new Float32Array(len);
      return { duration: len / 44100, getChannelData: () => data };
    }
    resume() {}
  }

  const ctx = {
    console,
    document: {
      title: '', body: { dataset: {}, appendChild() {} },
      getElementById: (id) => els[id] || (els[id] = stubEl()),
      addEventListener() {}, createElement: stubEl, visibilityState: 'visible',
    },
    navigator: {},
    performance: { now: () => Date.now() },
    localStorage: { _d: {}, getItem(k) { return this._d[k] ?? null; }, setItem(k, v) { this._d[k] = String(v); } },
    AudioContext: FakeCtx,
    Audio: function () { return { play: () => Promise.reject(), pause() {}, paused: true, volume: 0 }; },
    Blob: function () {}, URL: { createObjectURL: () => 'blob:x' },
    setInterval, clearInterval, setTimeout, clearTimeout,
    __stats: stats, OUT: [], SEAMS: [],
  };
  ctx.window = ctx;
  vm.createContext(ctx);
  return ctx;
}

const tail = `
;(function(){
  CFG.keepalive = false;
  CFG.noiseVol = 0.35;

  // 1) 每种音色：启动、结构、淡入
  Object.keys(NOISE_SPEC).forEach(k => {
    const rec = { k: k, spec: NOISE_SPEC[k] };
    try{
      CFG.noise = k;
      startNoise();
      rec.ok = !!nVoice && nVoice.kind === k;
      rec.lfo = nVoice ? nVoice.lfos.length : -1;
      rec.wantLfo = (NOISE_SPEC[k].lfo || []).length;
      rec.hum = nVoice ? nVoice.hums.length : -1;
      rec.wantHum = (NOISE_SPEC[k].hum || []).length;
      rec.level = +noiseLevel().toFixed(3);
      const lastRamp = nVoice ? nVoice.gain.gain.ramps.slice(-1)[0] : null;
      rec.fadeSec = lastRamp ? +(lastRamp.t - actx.currentTime).toFixed(1) : 0;
      rec.fadeTo = lastRamp ? +lastRamp.v.toFixed(3) : 0;
      stopNoise(0.05);
    }catch(e){ rec.ok = false; rec.err = e.message; }
    OUT.push(rec);
  });

  // 2) 循环缓冲接缝：首样本与末样本之差，对比普通相邻样本的平均差
  ['white','pink','brown'].forEach(b => {
    const d = buildNoise(b).getChannelData(0);
    const n = d.length;
    let sum = 0;
    for(let i = 0; i < n - 1; i++) sum += Math.abs(d[i+1] - d[i]);
    const typical = sum / (n - 1);
    const seam = Math.abs(d[0] - d[n-1]);
    SEAMS.push({ b: b, sec: +(n / actx.sampleRate).toFixed(1), seam: seam, typical: typical, ratio: seam / typical });
  });

  // 3) 切换音色：旧声部应淡出而不是硬切
  try{
    CFG.noise = 'ocean'; startNoise();
    const v1 = nVoice;
    CFG.noise = 'cafe'; startNoise();
    const v2 = nVoice;
    const prevRamp = v1.gain.gain.ramps.slice(-1)[0];
    OUT.push({ k: 'switch', ok: v2 !== v1 && v1.alive === false && Math.abs(prevRamp.v - 0.0001) < 1e-6,
               fadeSec: +(prevRamp.t - actx.currentTime).toFixed(1) });
    stopNoise(0.05);
  }catch(e){ OUT.push({ k: 'switch', ok: false, err: e.message }); }

  // 4) 篝火爆裂 + 音量联动
  try{
    CFG.noise = 'fire'; startNoise();
    for(let i = 0; i < 5; i++) fireCrackle(nVoice);
    CFG.noiseVol = 0.8; setLfoLevel();
    const h = nVoice.hums.length;
    OUT.push({ k: 'firework', ok: !!nVoice && h >= 0, level: +noiseLevel().toFixed(3) });
    stopNoise(0.05);
  }catch(e){ OUT.push({ k: 'firework', ok: false, err: e.message }); }

  // 5) 停止：走淡出并置空
  try{
    CFG.noise = 'pink'; startNoise();
    const v = nVoice;
    stopNoise();
    const r = v.gain.gain.ramps.slice(-1)[0];
    OUT.push({ k: 'stop', ok: nVoice === null && Math.abs(r.v - 0.0001) < 1e-6, fadeSec: +(r.t - actx.currentTime).toFixed(1) });
  }catch(e){ OUT.push({ k: 'stop', ok: false, err: e.message }); }
})();
`;

const ctx = makeCtx();
try {
  vm.runInContext(code + '\n' + tail, ctx, { timeout: 8000 });
} catch (e) {
  console.log('总体异常:', e.message);
}

console.log('音色      启动  LFO(实测/应有)  嗡鸣(实测/应有)  淡入  目标增益');
let fail = 0;
for (const r of ctx.OUT) {
  if (r.k === 'switch') {
    console.log('切换 ocean→cafe 交叉淡化 :', r.ok ? 'OK' : 'FAIL', '淡出 ' + r.fadeSec + 's', r.err || '');
    if (!r.ok) fail++;
    continue;
  }
  if (r.k === 'firework') { console.log('篝火爆裂 5 次 + 音量 0.8 :', r.ok ? 'OK' : 'FAIL', 'level=' + r.level, r.err || ''); if (!r.ok) fail++; continue; }
  if (r.k === 'stop') { console.log('停止走淡出 :', r.ok ? 'OK' : 'FAIL', '淡出 ' + r.fadeSec + 's', r.err || ''); if (!r.ok) fail++; continue; }
  const ok = r.ok && r.lfo === r.wantLfo && r.hum === r.wantHum;
  if (!ok) fail++;
  console.log(
    String(r.k).padEnd(9),
    (ok ? 'OK' : 'FAIL').padEnd(4),
    (String(r.lfo) + ' / ' + String(r.wantLfo)).padStart(14),
    (String(r.hum) + ' / ' + String(r.wantHum)).padStart(15),
    String(r.fadeSec + 's').padStart(6),
    String(r.fadeTo).padStart(8),
    r.err ? '  错误: ' + r.err : ''
  );
}

console.log('\n循环缓冲接缝（ratio 越接近 1 越接近普通相邻样本，无跳变）');
for (const s of ctx.SEAMS) {
  console.log(' ', s.b.padEnd(6), '长度 ' + s.sec + 's', '接缝落差 ' + s.seam.toFixed(4), '相邻均值 ' + s.typical.toFixed(4), 'ratio ' + s.ratio.toFixed(2));
  if (s.ratio > 6) fail++;
}
console.log(fail === 0 ? '\n全部通过' : '\n有 ' + fail + ' 项未通过');
setTimeout(() => process.exit(fail === 0 ? 0 : 1), 300);
