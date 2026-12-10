package com.cue90.timer;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;

/** 全局唯一的 SoundPool，Activity 试听和 Service 定时播放共用 */
final class TonePlayer {

    private static SoundPool pool;
    private static final HashMap<String, Integer> ids = new HashMap<>();
    private static final String[] KINDS = {"bell", "chime", "drop", "wood", "marimba", "end", "tick", "resume"};

    static synchronized void preload(Context ctx) {
        if (pool != null) return;
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        pool = new SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build();
        for (String k : KINDS) {
            try {
                File f = new File(ctx.getCacheDir(), "cue_" + k + ".wav");
                if (!f.exists() || f.length() < 1000) {
                    try (FileOutputStream o = new FileOutputStream(f)) {
                        o.write(ToneFactory.build(k));
                    }
                }
                ids.put(k, pool.load(f.getAbsolutePath(), 1));
            } catch (Exception ignored) {
            }
        }
    }

    static synchronized void play(String kind, float vol) {
        if (pool == null) return;
        Integer id = ids.get(kind);
        if (id == null) id = ids.get("bell");
        if (id == null) return;
        if (vol < 0f) vol = 0f;
        if (vol > 1f) vol = 1f;
        pool.play(id, vol, vol, 1, 0, 1f);
    }

    static synchronized void release() {
        if (pool != null) {
            pool.release();
            pool = null;
            ids.clear();
        }
    }
}
