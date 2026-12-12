#!/usr/bin/env node
// 噪音引擎回归测试：不启动浏览器，用 Node vm 执行页面里的真实 <script>，
// 逐个音色启动引擎，检查是否抛错、LFO / 嗡鸣 / 爆裂是否按规格挂上。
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
  const stats = { osc: 0, bufSrc: 0, biquad: 0, gain: 0, kinds: [] };

  const param = () => ({
    value: 0,
    setValueAtTime() {}, linearRampToValueAtTime() {},
    exponentialRampToValueAtTime() {}, cancelScheduledValues() {},
  });

  class FakeCtx {
    constructor() { this.state = 'running'; this.sampleRate = 44100; this.t0 = Date.now(); this.destination = {}; }
    get currentTime() { return (Date.now() - this.t0) / 1000; }
    createGain() { stats.gain++; return { gain: param(), connect() { return this; }, disconnect() {} }; }
    createOscillator() {
      stats.osc++;
      return { type: 'sine', frequency: param(), detune: { value: 0 }, connect() { return this; }, disconnect() {}, start() {}, stop() {} };
    }
    createBufferSource() {
      stats.bufSrc++;
      return { buffer: null, loop: false, connect() { return this; }, disconnect() {}, start() {}, stop() {} };
    }
    createBiquadFilter() {
      stats.biquad++;
      return { type: 'lowpass', frequency: param(), Q: param(), connect() { return this; }, disconnect() {} };
    }
    createBuffer(ch, len) { return { duration: len / 44100, getChannelData: () => new Float32Array(len) }; }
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
    __stats: stats, OUT: [],
  };
  ctx.window = ctx;
  vm.createContext(ctx);
  return ctx;
}

const tail = `
;(function(){
  CFG.keepalive = false;
  CFG.noiseVol = 0.35;
  const kinds = Object.keys(NOISE_SPEC);
  kinds.forEach(k => {
    const rec = { k: k };
    try{
      CFG.noise = k;
      startNoise();
      rec.ok = !!nSrc;
      rec.lfo = nLfos.length;
      rec.hum = !!nHum;
      rec.level = +noiseLevel().toFixed(3);
      rec.nodes = __stats.osc + '/' + __stats.bufSrc + '/' + __stats.biquad;
      stopNoise(0.05);
    }catch(e){
      rec.ok = false; rec.err = e.message;
    }
    OUT.push(rec);
  });
  // 篝火爆裂 + 音量联动
  try{
    CFG.noise = 'fire'; startNoise();
    for(let i=0;i<5;i++) fireCrackle();
    CFG.noiseVol = 0.8;
    setLfoLevel();
    OUT.push({ k: 'firework', ok: !!nSrc, lfo: nLfos.length, level: +noiseLevel().toFixed(3) });
    stopNoise(0.05);
  }catch(e){ OUT.push({ k: 'firework', ok: false, err: e.message }); }

  // 运行中切换音色
  try{
    CFG.noise = 'ocean'; startNoise();
    CFG.noise = 'cafe'; startNoise();
    OUT.push({ k: 'switch', ok: nKind === 'cafe', lfo: nLfos.length });
    stopNoise(0.05);
  }catch(e){ OUT.push({ k: 'switch', ok: false, err: e.message }); }
})();
`;

const ctx = makeCtx();
try {
  vm.runInContext(code + '\n' + tail, ctx, { timeout: 8000 });
} catch (e) {
  console.log('总体异常:', e.message);
}

const rows = ctx.OUT;
console.log('音色      启动  LFO  嗡鸣  增益   累计节点(osc/buf/biquad)');
for (const r of rows) {
  if (r.k === 'switch') {
    console.log('运行中切换 ocean→cafe :', r.ok ? 'OK' : '失败', r.err || '');
    continue;
  }
  if (r.k === 'firework') {
    console.log('篝火爆裂5次+音量0.8 :', r.ok ? 'OK' : '失败', 'level=' + r.level, r.err || '');
    continue;
  }
  console.log(
    String(r.k).padEnd(9),
    (r.ok ? 'OK' : 'FAIL').padEnd(4),
    String(r.lfo || 0).padStart(3),
    String(r.hum ? 'Y' : '-').padStart(4),
    String(r.level || '').padStart(6),
    '  ' + (r.nodes || '') + (r.err ? '  错误: ' + r.err : '')
  );
}
setTimeout(() => process.exit(0), 300);
