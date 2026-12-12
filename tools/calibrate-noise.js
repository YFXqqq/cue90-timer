#!/usr/bin/env node
// 复算各音色“源噪声 → 滤波链 → LFO 均值”后的 RMS，求出统一响度所需的 trim。
//
// 注意：这里的 SPEC 是页面里 NOISE_SPEC 的镜像，改了后者就要同步这里，
// 再把算出的 trim 写回 NOISE_SPEC。
//
// 用法：node tools/calibrate-noise.js

const SR = 44100, DUR = 4, LEN = SR * DUR;

function genBuffer(kind) {
  const d = new Float32Array(LEN);
  let b0 = 0, b1 = 0, b2 = 0, br = 0;
  for (let i = 0; i < LEN; i++) {
    const w = Math.random() * 2 - 1;
    let v;
    if (kind === 'white') v = w * 0.30;
    else if (kind === 'brown') { br = (br + 0.02 * w) / 1.02; v = br * 3.2; }
    else {
      b0 = 0.99765 * b0 + w * 0.0990460;
      b1 = 0.96300 * b1 + w * 0.2965164;
      b2 = 0.57000 * b2 + w * 1.0526913;
      v = (b0 + b1 + b2 + w * 0.1848) * 0.11 * 0.9;
      if (kind === 'rain') {
        const t = i / SR;
        const env = 0.66 + 0.19 * Math.sin(2 * Math.PI * 0.17 * t) + 0.12 * Math.sin(2 * Math.PI * 0.41 * t + 1.3);
        v = v * env * 1.3;
      }
    }
    d[i] = Math.max(-1, Math.min(1, v));
  }
  return d;
}

// RBJ biquad；WebAudio 的 lowpass/highpass 默认 Q=1（dB 语义）→ 线性 Q=10^(1/20)
function biquad(input, type, f0, qLin) {
  const w0 = 2 * Math.PI * f0 / SR, cs = Math.cos(w0), sn = Math.sin(w0);
  const alpha = sn / (2 * qLin);
  let b0, b1, b2, a0, a1, a2;
  if (type === 'lowpass') {
    b0 = (1 - cs) / 2; b1 = 1 - cs; b2 = (1 - cs) / 2;
    a0 = 1 + alpha; a1 = -2 * cs; a2 = 1 - alpha;
  } else if (type === 'highpass') {
    b0 = (1 + cs) / 2; b1 = -(1 + cs); b2 = (1 + cs) / 2;
    a0 = 1 + alpha; a1 = -2 * cs; a2 = 1 - alpha;
  } else {
    b0 = alpha; b1 = 0; b2 = -alpha;
    a0 = 1 + alpha; a1 = -2 * cs; a2 = 1 - alpha;
  }
  const nb0 = b0 / a0, nb1 = b1 / a0, nb2 = b2 / a0, na1 = a1 / a0, na2 = a2 / a0;
  const out = new Float32Array(input.length);
  let x1 = 0, x2 = 0, y1 = 0, y2 = 0;
  for (let i = 0; i < input.length; i++) {
    const x = input[i];
    const y = nb0 * x + nb1 * x1 + nb2 * x2 - na1 * y1 - na2 * y2;
    x2 = x1; x1 = x; y2 = y1; y1 = y; out[i] = y;
  }
  return out;
}

const SPEC = {
  white: { buf: 'white', chain: [['highpass', 80], ['lowpass', 15000]], lfo: [] },
  pink:  { buf: 'pink',  chain: [['highpass', 60], ['lowpass', 11000]], lfo: [] },
  brown: { buf: 'brown', chain: [['lowpass', 1100], ['highpass', 35]], lfo: [] },
  rain:  { buf: 'rain',  chain: [['lowpass', 6800], ['highpass', 260]], lfo: [] },
  ocean: { buf: 'pink',  chain: [['lowpass', 1900], ['highpass', 90]], lfo: [0.34, 0.20] },
  cafe:  { buf: 'pink',  chain: [['lowpass', 3100], ['highpass', 330]], lfo: [0.20, 0.16, 0.14] },
  fan:   { buf: 'white', chain: [['lowpass', 720], ['highpass', 55]], lfo: [0.10] },
  fire:  { buf: 'brown', chain: [['lowpass', 2400], ['highpass', 150]], lfo: [] },
};

const TARGET = 0.175;
const cache = {};
const rows = [];
for (const k of Object.keys(SPEC)) {
  const sp = SPEC[k];
  if (!cache[sp.buf]) cache[sp.buf] = genBuffer(sp.buf);
  let d = cache[sp.buf];
  for (const [t, f] of sp.chain) d = biquad(d, t, f, 1.122);
  let sum = 0;
  for (let i = 0; i < d.length; i++) sum += d[i] * d[i];
  const rms = Math.sqrt(sum / d.length);
  const lfoGain = Math.sqrt(1 + sp.lfo.reduce((a, x) => a + x * x / 2, 0));
  const eff = rms * lfoGain;
  rows.push({ k, rms, lfoGain, eff, trim: TARGET / eff });
}
console.log('音色    滤波后RMS  LFO系数  有效RMS   推荐trim');
for (const r of rows) {
  console.log(r.k.padEnd(7),
    r.rms.toFixed(3).padStart(7),
    r.lfoGain.toFixed(3).padStart(8),
    r.eff.toFixed(3).padStart(8),
    r.trim.toFixed(2).padStart(9));
}
