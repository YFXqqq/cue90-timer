package com.cue90.timer;

/**
 * 现场合成提示音的 16bit PCM WAV，不依赖任何音频素材。
 * 音色与网页版一一对应，保证手机和电脑听起来是同一个东西。
 */
final class ToneFactory {

    private static final int SR = 32000;

    static byte[] build(String kind) {
        switch (kind) {
            case "chime":   return wav(chime(),   0.20);
            case "end":     return wav(chime(),   0.20);
            case "drop":    return wav(drop(),    0.20);
            case "wood":    return wav(wood(),    0.20);
            case "marimba": return wav(marimba(), 0.20);
            case "tick":    return wav(tick(),    0.07);
            case "resume":  return wav(resume(),  0.13);
            default:        return wav(bell(),    0.20);
        }
    }

    private static float[] blank(double sec) {
        return new float[(int) (SR * sec)];
    }

    /** 指数衰减正弦，带 3ms 淡入避免爆音 */
    private static void tone(float[] b, double freq, double start, double dur, double amp, double decay) {
        int i0 = (int) (start * SR);
        int n = (int) (dur * SR);
        for (int i = 0; i < n; i++) {
            int k = i0 + i;
            if (k < 0) continue;
            if (k >= b.length) break;
            double t = i / (double) SR;
            double env = Math.exp(-decay * t);
            if (t < 0.003) env *= t / 0.003;
            b[k] += (float) (Math.sin(2 * Math.PI * freq * t) * amp * env);
        }
    }

    /** 频率滑音（水滴） */
    private static void sweep(float[] b, double f0, double f1, double start, double dur, double amp, double decay) {
        int i0 = (int) (start * SR);
        int n = (int) (dur * SR);
        double phase = 0;
        for (int i = 0; i < n; i++) {
            int k = i0 + i;
            if (k < 0) continue;
            if (k >= b.length) break;
            double t = i / (double) SR;
            double f = f0 * Math.pow(f1 / f0, t / dur);
            phase += 2 * Math.PI * f / SR;
            double env = Math.exp(-decay * t);
            if (t < 0.003) env *= t / 0.003;
            b[k] += (float) (Math.sin(phase) * amp * env);
        }
    }

    /** 噪声脉冲（木鱼的敲击瞬间） */
    private static void burst(float[] b, double start, double dur, double amp, double decay) {
        int i0 = (int) (start * SR);
        int n = (int) (dur * SR);
        double prev = 0;
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < n; i++) {
            int k = i0 + i;
            if (k < 0) continue;
            if (k >= b.length) break;
            double t = i / (double) SR;
            double white = rnd.nextDouble() * 2 - 1;
            // 一阶差分近似高通，听起来更"木头"
            double hp = white - prev * 0.85;
            prev = white;
            double env = Math.exp(-decay * t);
            if (t < 0.002) env *= t / 0.002;
            b[k] += (float) (hp * amp * env);
        }
    }

    private static float[] bell() {
        float[] b = blank(1.7);
        tone(b, 880,  0, 1.65, 0.30, 2.2);
        tone(b, 1320, 0, 1.10, 0.13, 3.0);
        tone(b, 2640, 0, 0.45, 0.05, 5.0);
        return b;
    }

    private static float[] chime() {
        float[] b = blank(1.8);
        tone(b, 659.25, 0.00, 1.20, 0.22, 2.6);
        tone(b, 987.77, 0.13, 1.30, 0.17, 2.4);
        tone(b, 1318.5, 0.26, 1.45, 0.11, 2.2);
        return b;
    }

    private static float[] drop() {
        float[] b = blank(0.6);
        sweep(b, 1500, 480, 0.00, 0.30, 0.30, 6.0);
        sweep(b, 750,  300, 0.05, 0.22, 0.10, 8.0);
        return b;
    }

    private static float[] wood() {
        float[] b = blank(0.55);
        burst(b, 0.00, 0.08, 0.20, 30.0);
        tone(b, 190, 0.00, 0.22, 0.40, 12.0);
        tone(b, 380, 0.00, 0.10, 0.09, 26.0);
        return b;
    }

    private static float[] marimba() {
        float[] b = blank(0.9);
        tone(b, 523.25, 0.00, 0.55, 0.28, 5.0);
        tone(b, 1046.5, 0.00, 0.30, 0.09, 9.0);
        return b;
    }

    /** 倒数滴答：又短又轻，只用来数三拍 */
    private static float[] tick() {
        float[] b = blank(0.09);
        tone(b, 1567.98, 0.00, 0.05, 1.0, 55.0);
        return b;
    }

    /** 睁眼信号：两声上行，和提示音明显不同 */
    private static float[] resume() {
        float[] b = blank(0.85);
        tone(b, 783.99, 0.00, 0.34, 0.55, 5.0);
        tone(b, 1174.7, 0.11, 0.60, 0.45, 4.0);
        return b;
    }

    private static byte[] wav(float[] pcm, double targetRms) {
        // 响度归一：先按 RMS 拉到目标，再保证峰值不削波（木鱼这种瞬态会吃一点响度，但不会爆音）
        double sum = 0;
        float peak = 0f;
        for (float v : pcm) {
            sum += v * v;
            float a = Math.abs(v);
            if (a > peak) peak = a;
        }
        double rms = Math.sqrt(sum / pcm.length);
        double gain = (rms > 1e-6) ? (targetRms / rms) : 1.0;
        if (peak > 1e-6 && peak * gain > 0.95) gain = 0.95 / peak;
        if (gain > 8) gain = 8;

        int n = pcm.length;
        int dataLen = n * 2;
        byte[] out = new byte[44 + dataLen];
        int p = 0;
        p = put(out, p, "RIFF");
        p = putInt(out, p, 36 + dataLen);
        p = put(out, p, "WAVE");
        p = put(out, p, "fmt ");
        p = putInt(out, p, 16);
        p = putShort(out, p, 1);          // PCM
        p = putShort(out, p, 1);          // mono
        p = putInt(out, p, SR);
        p = putInt(out, p, SR * 2);       // byte rate
        p = putShort(out, p, 2);          // block align
        p = putShort(out, p, 16);         // bits
        p = put(out, p, "data");
        p = putInt(out, p, dataLen);
        for (int i = 0; i < n; i++) {
            double v = pcm[i] * gain;
            if (v > 1.0) v = 1.0;
            if (v < -1.0) v = -1.0;
            int s = (int) (v * 32000);
            out[p++] = (byte) (s & 0xFF);
            out[p++] = (byte) ((s >> 8) & 0xFF);
        }
        return out;
    }

    private static int put(byte[] b, int p, String s) {
        for (int i = 0; i < s.length(); i++) b[p++] = (byte) s.charAt(i);
        return p;
    }

    private static int putInt(byte[] b, int p, int v) {
        b[p++] = (byte) (v & 0xFF);
        b[p++] = (byte) ((v >> 8) & 0xFF);
        b[p++] = (byte) ((v >> 16) & 0xFF);
        b[p++] = (byte) ((v >> 24) & 0xFF);
        return p;
    }

    private static int putShort(byte[] b, int p, int v) {
        b[p++] = (byte) (v & 0xFF);
        b[p++] = (byte) ((v >> 8) & 0xFF);
        return p;
    }
}
