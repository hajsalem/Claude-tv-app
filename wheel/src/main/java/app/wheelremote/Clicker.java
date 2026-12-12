package app.wheelremote;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Random;

/**
 * Wheel click and button sounds plus haptics. The sounds are synthesised here (a short
 * filtered tick and a softer "thock"), written once to the cache as WAV files and played
 * through SoundPool, which is low-latency and doesn't take audio focus away from the
 * music that's playing.
 */
final class Clicker {
    private static final int RATE = 44100;
    private static final float[] VOLUMES = {0.25f, 0.55f, 1.0f};

    private final SoundPool pool;
    private final Vibrator vibrator;
    private int tickId, pressId;

    boolean sound = true;
    boolean haptics = true;
    float volume = VOLUMES[1];

    Clicker(Context ctx) {
        pool = new SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        try {
            File dir = ctx.getCacheDir();
            tickId = pool.load(writeWav(new File(dir, "tick-v1.wav"), tickSamples()).getPath(), 1);
            pressId = pool.load(writeWav(new File(dir, "press-v1.wav"), pressSamples()).getPath(), 1);
        } catch (IOException ignored) {
            // No sound, haptics still work.
        }
    }

    void setVolumeLevel(int level) {
        volume = VOLUMES[Math.max(0, Math.min(VOLUMES.length - 1, level))];
    }

    void tick() {
        if (sound && tickId != 0) pool.play(tickId, volume, volume, 1, 0, 1f);
        if (haptics) vibrate(false);
    }

    void press() {
        if (sound && pressId != 0) pool.play(pressId, volume * 0.8f, volume * 0.8f, 1, 0, 1f);
        if (haptics) vibrate(true);
    }

    void release() {
        pool.release();
    }

    private void vibrate(boolean strong) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                vibrator.vibrate(VibrationEffect.createPredefined(
                        strong ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_TICK));
            } else {
                int amp = vibrator.hasAmplitudeControl() ? (strong ? 160 : 70)
                        : VibrationEffect.DEFAULT_AMPLITUDE;
                vibrator.vibrate(VibrationEffect.createOneShot(strong ? 12 : 5, amp));
            }
        } catch (RuntimeException ignored) {
        }
    }

    // --- sound synthesis -------------------------------------------------------------

    /** ~6 ms bright tick: a fast-decaying 2.6 kHz ping with a tiny noise transient. */
    private static short[] tickSamples() {
        int n = (int) (RATE * 0.006);
        short[] out = new short[n];
        Random rnd = new Random(7);
        for (int i = 0; i < n; i++) {
            double t = (double) i / RATE;
            double ping = Math.sin(2 * Math.PI * 2600 * t) * Math.exp(-t / 0.0010);
            double noise = (rnd.nextDouble() * 2 - 1) * Math.exp(-t / 0.00035);
            out[i] = clip(0.55 * ping + 0.45 * noise);
        }
        fadeOut(out, 24);
        return out;
    }

    /** ~20 ms softer, lower click for the buttons. */
    private static short[] pressSamples() {
        int n = (int) (RATE * 0.020);
        short[] out = new short[n];
        Random rnd = new Random(11);
        for (int i = 0; i < n; i++) {
            double t = (double) i / RATE;
            double env = Math.exp(-t / 0.0035);
            double body = 0.65 * Math.sin(2 * Math.PI * 950 * t) + 0.25 * Math.sin(2 * Math.PI * 1900 * t);
            double noise = (rnd.nextDouble() * 2 - 1) * Math.exp(-t / 0.0006);
            out[i] = clip(0.8 * body * env + 0.35 * noise);
        }
        fadeOut(out, 64);
        return out;
    }

    private static short clip(double v) {
        v = Math.max(-1, Math.min(1, v)) * 0.85;
        return (short) Math.round(v * 32767);
    }

    private static void fadeOut(short[] s, int len) {
        for (int i = 0; i < len && i < s.length; i++) {
            int idx = s.length - 1 - i;
            s[idx] = (short) (s[idx] * i / len);
        }
    }

    private static File writeWav(File f, short[] samples) throws IOException {
        int dataLen = samples.length * 2;
        byte[] b = new byte[44 + dataLen];
        putStr(b, 0, "RIFF");
        putInt(b, 4, 36 + dataLen);
        putStr(b, 8, "WAVE");
        putStr(b, 12, "fmt ");
        putInt(b, 16, 16);
        putShort(b, 20, 1);            // PCM
        putShort(b, 22, 1);            // mono
        putInt(b, 24, RATE);
        putInt(b, 28, RATE * 2);       // byte rate
        putShort(b, 32, 2);            // block align
        putShort(b, 34, 16);           // bits per sample
        putStr(b, 36, "data");
        putInt(b, 40, dataLen);
        for (int i = 0; i < samples.length; i++) putShort(b, 44 + i * 2, samples[i]);
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(b);
        }
        return f;
    }

    private static void putStr(byte[] b, int off, String s) {
        for (int i = 0; i < 4; i++) b[off + i] = (byte) s.charAt(i);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static void putShort(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }
}
