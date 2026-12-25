package com.videochopper.app;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/**
 * Noise reduction for raw float32 stereo 44.1 kHz audio: learns the steady background noise from the
 * quietest moments at every pitch and takes it out (spectral gate). Port of the desktop version.
 */
public final class Denoiser {
    private Denoiser() {}

    public interface Progress { void update(double percent); }

    static final int N_FFT = 4096, HOP = N_FFT / 4, BINS = N_FFT / 2 + 1;
    static final double PCT = 10;
    static final int CHUNK = Engine.SR * 20, CTX = 2 * N_FFT;

    // ------------------------------------------------------------------ FFT
    private static final double[] COS = new double[N_FFT / 2], SIN = new double[N_FFT / 2];
    private static final int[] REV = new int[N_FFT];
    private static final double[] WIN = new double[N_FFT];

    static {
        for (int i = 0; i < N_FFT / 2; i++) {
            COS[i] = Math.cos(2 * Math.PI * i / N_FFT);
            SIN[i] = Math.sin(2 * Math.PI * i / N_FFT);
        }
        int bits = Integer.numberOfTrailingZeros(N_FFT);
        for (int i = 0; i < N_FFT; i++) REV[i] = Integer.reverse(i) >>> (32 - bits);
        for (int i = 0; i < N_FFT; i++) WIN[i] = Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / N_FFT));
    }

    /** In-place complex FFT of length N_FFT. */
    private static void fft(double[] re, double[] im, boolean inverse) {
        for (int i = 0; i < N_FFT; i++) {
            int j = REV[i];
            if (j > i) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int size = 2; size <= N_FFT; size <<= 1) {
            int half = size >> 1, step = N_FFT / size;
            for (int start = 0; start < N_FFT; start += size) {
                for (int k = 0, idx = 0; k < half; k++, idx += step) {
                    double wr = COS[idx], wi = inverse ? SIN[idx] : -SIN[idx];
                    int a = start + k, b = a + half;
                    double xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                }
            }
        }
    }

    // ----------------------------------------------------------------- STFT
    /** Spectrum of every frame: re[frame][bin], im[frame][bin]. Signal is padded like the desktop version. */
    private static final class Spec {
        float[][] re, im;
        int frames;
        int paddedLength;
    }

    private static Spec stft(float[] x) {
        int padded = N_FFT + x.length + 2 * N_FFT;
        Spec s = new Spec();
        s.paddedLength = padded;
        s.frames = 1 + (padded - N_FFT) / HOP;
        s.re = new float[s.frames][BINS];
        s.im = new float[s.frames][BINS];
        double[] r = new double[N_FFT], i = new double[N_FFT];
        for (int f = 0; f < s.frames; f++) {
            int off = f * HOP - N_FFT;  // position in x of this frame's first sample
            for (int n = 0; n < N_FFT; n++) {
                int p = off + n;
                r[n] = (p >= 0 && p < x.length) ? x[p] * WIN[n] : 0;
                i[n] = 0;
            }
            fft(r, i, false);
            for (int b = 0; b < BINS; b++) { s.re[f][b] = (float) r[b]; s.im[f][b] = (float) i[b]; }
        }
        return s;
    }

    private static double percentile(float[] sorted, double pct) {
        double idx = (sorted.length - 1) * pct / 100.0;
        int lo = (int) Math.floor(idx), hi = (int) Math.ceil(idx);
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo);
    }

    /** Low percentile of the loudness at each pitch over time = the steady noise. */
    private static double[] chunkProfile(float[] x) {
        Spec s = stft(x);
        double[] prof = new double[BINS];
        float[] col = new float[s.frames];
        for (int b = 0; b < BINS; b++) {
            for (int f = 0; f < s.frames; f++) col[f] = (float) Math.hypot(s.re[f][b], s.im[f][b]);
            Arrays.sort(col);
            prof[b] = percentile(col, PCT);
        }
        return prof;
    }

    private static float[] cleanBlock(float[] x, double[] profile, double scale, double floor, int smooth) {
        Spec s = stft(x);
        int F = s.frames;
        float[][] gain = new float[F][BINS];
        for (int f = 0; f < F; f++)
            for (int b = 0; b < BINS; b++) {
                double mag = Math.hypot(s.re[f][b], s.im[f][b]);
                gain[f][b] = (float) Math.max(1.0 - scale * profile[b] / (mag + 1e-12), floor);
            }
        double[] out = new double[s.paddedLength], norm = new double[s.paddedLength];
        double[] r = new double[N_FFT], im = new double[N_FFT];
        float[] row = new float[BINS];
        int half = smooth / 2;
        for (int f = 0; f < F; f++) {
            // smooth over time (edge frames repeated), then over pitch (wrapping), as on the desktop
            for (int b = 0; b < BINS; b++) {
                double sum = 0;
                for (int k = -half; k <= half; k++) sum += gain[Math.max(0, Math.min(F - 1, f + k))][b];
                row[b] = (float) (sum / smooth);
            }
            for (int b = 0; b < BINS; b++) {
                double g = (row[(b - 1 + BINS) % BINS] + row[b] + row[(b + 1) % BINS]) / 3.0;
                r[b] = s.re[f][b] * g; im[b] = s.im[f][b] * g;
            }
            for (int b = BINS; b < N_FFT; b++) { r[b] = r[N_FFT - b]; im[b] = -im[N_FFT - b]; }
            fft(r, im, true);
            int off = f * HOP;
            for (int n = 0; n < N_FFT; n++) {
                double v = r[n] / N_FFT * WIN[n];
                out[off + n] += v;
                norm[off + n] += WIN[n] * WIN[n];
            }
        }
        float[] y = new float[x.length];
        for (int n = 0; n < y.length; n++) {
            double d = norm[N_FFT + n];
            if (d < 1e-8) d = 1;
            y[n] = (float) (out[N_FFT + n] / d);
        }
        return y;
    }

    // ------------------------------------------------------------------ I/O
    private static float[][] readChunk(FileChannel ch, long lo, long hi) throws IOException {
        int n = (int) (hi - lo);
        ByteBuffer bb = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN);
        ch.position(lo * 8);
        while (bb.hasRemaining()) if (ch.read(bb) < 0) break;
        bb.flip();
        float[][] c = new float[2][n];
        for (int i = 0; i < n && bb.remaining() >= 8; i++) { c[0][i] = bb.getFloat(); c[1][i] = bb.getFloat(); }
        return c;
    }

    /**
     * Clean `in` (raw float32 little-endian, 2 channels, 44.1 kHz) into `out`.
     * scale/floor/smooth come from Engine.noiseParams().
     */
    public static void process(File in, File out, double scale, double floor, int smooth, Progress cb) throws IOException {
        long n = in.length() / 8;
        if (n < Engine.SR / 2) throw new IOException("The audio is too short for noise reduction.");
        int chunks = (int) ((n + CHUNK - 1) / CHUNK);
        try (RandomAccessFile raf = new RandomAccessFile(in, "r");
             FileChannel ch = raf.getChannel();
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 20)) {

            // pass 1: learn the noise (median over chunks of each chunk's quiet-level profile)
            double[][][] profiles = new double[chunks][2][];
            for (int i = 0; i < chunks; i++) {
                long a = (long) i * CHUNK, lo = Math.max(0, a - CTX), hi = Math.min(n, a + CHUNK + CTX);
                float[][] x = readChunk(ch, lo, hi);
                for (int c = 0; c < 2; c++) profiles[i][c] = chunkProfile(x[c]);
                if (cb != null) cb.update(15.0 * (i + 1) / chunks);
            }
            double[][] profile = new double[2][BINS];
            double[] vals = new double[chunks];
            for (int c = 0; c < 2; c++)
                for (int b = 0; b < BINS; b++) {
                    for (int i = 0; i < chunks; i++) vals[i] = profiles[i][c][b];
                    double[] sorted = vals.clone();
                    Arrays.sort(sorted);
                    profile[c][b] = chunks % 2 == 1 ? sorted[chunks / 2] : (sorted[chunks / 2 - 1] + sorted[chunks / 2]) / 2;
                }

            // pass 2: remove it, chunk by chunk
            for (int i = 0; i < chunks; i++) {
                long a = (long) i * CHUNK, lo = Math.max(0, a - CTX), hi = Math.min(n, a + CHUNK + CTX);
                long end = Math.min(n, a + CHUNK);
                float[][] x = readChunk(ch, lo, hi);
                float[][] y = new float[2][];
                for (int c = 0; c < 2; c++) y[c] = cleanBlock(x[c], profile[c], scale, floor, smooth);
                int count = (int) (end - a), skipN = (int) (a - lo);
                ByteBuffer bb = ByteBuffer.allocate(count * 8).order(ByteOrder.LITTLE_ENDIAN);
                for (int k = 0; k < count; k++) {
                    bb.putFloat(Math.max(-1f, Math.min(1f, y[0][skipN + k])));
                    bb.putFloat(Math.max(-1f, Math.min(1f, y[1][skipN + k])));
                }
                os.write(bb.array(), 0, bb.position());
                if (cb != null) cb.update(15.0 + 85.0 * (i + 1) / chunks);
            }
        }
    }
}
