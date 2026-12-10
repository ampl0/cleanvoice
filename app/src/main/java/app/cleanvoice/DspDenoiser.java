package app.cleanvoice;

import java.util.Arrays;

/**
 * Lightweight spectral-gating fallback used only if the ONNX runtime/model cannot
 * load on a device (e.g. an exotic ABI). It estimates a per-frequency noise profile
 * from the quietest frames and attenuates bins dominated by that profile.
 */
final class DspDenoiser implements Denoiser {

    @Override
    public float[] enhance16k(float[] x, Progress progress) {
        int n = x.length;
        if (n == 0) return new float[0];
        float[] padded = Denoiser.reflectPad(x, 160, 160);
        int frames = Math.max(1, (padded.length - 320) / 160 + 1);
        float[] win = new float[320];
        for (int i = 0; i < 320; i++) {
            win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / 319.0));
        }
        float[] mags = new float[frames * 161];
        float[][] specs = new float[frames][];
        float[] frame = new float[320];
        float[] re = new float[161];
        float[] im = new float[161];
        for (int f = 0; f < frames; f++) {
            for (int i = 0; i < 320; i++) frame[i] = padded[f * 160 + i] * win[i];
            Fft320.rfft320(frame, re, im);
            specs[f] = new float[322];
            for (int b = 0; b < 161; b++) {
                specs[f][b * 2] = re[b];
                specs[f][b * 2 + 1] = im[b];
                mags[f * 161 + b] = (float) Math.sqrt(re[b] * re[b] + im[b] * im[b]);
            }
        }
        // Noise profile: 15th-percentile magnitude per bin across the file.
        float[] noise = new float[161];
        float[] column = new float[frames];
        for (int b = 0; b < 161; b++) {
            for (int f = 0; f < frames; f++) column[f] = mags[f * 161 + b];
            float[] sorted = column.clone();
            Arrays.sort(sorted);
            noise[b] = sorted[Math.max(0, (int) (0.15 * (frames - 1)))];
        }
        // Wiener-style gains with 1.5x noise over-subtraction, smoothed over
        // time and frequency (±1 frame/bin) to avoid musical-noise artefacts.
        float[] gains = new float[frames * 161];
        for (int f = 0; f < frames; f++) {
            for (int b = 0; b < 161; b++) {
                float mag = mags[f * 161 + b];
                float ratio = mag > 1e-9f ? (1.5f * noise[b]) / mag : 1f;
                double g = Math.max(0.05, 1.0 - 2.5 * ratio * ratio);
                gains[f * 161 + b] = (float) Math.min(1.0, g);
            }
        }
        float[] smooth = new float[gains.length];
        for (int f = 0; f < frames; f++) {
            for (int b = 0; b < 161; b++) {
                float sum = 0;
                int cnt = 0;
                for (int df = -1; df <= 1; df++) {
                    int ff = f + df;
                    if (ff < 0 || ff >= frames) continue;
                    for (int db = -1; db <= 1; db++) {
                        int bb = b + db;
                        if (bb < 0 || bb >= 161) continue;
                        sum += gains[ff * 161 + bb];
                        cnt++;
                    }
                }
                smooth[f * 161 + b] = sum / cnt;
            }
        }
        float[] out = new float[padded.length];
        float[] env = new float[padded.length];
        float[] td = new float[320];
        float[] ore = new float[161];
        float[] oim = new float[161];
        for (int f = 0; f < frames; f++) {
            float[] spec = specs[f];
            for (int b = 0; b < 161; b++) {
                float gain = smooth[f * 161 + b];
                ore[b] = spec[b * 2] * gain;
                oim[b] = spec[b * 2 + 1] * gain;
            }
            Fft320.irfft320(ore, oim, td);
            for (int i = 0; i < 320; i++) {
                int pos = f * 160 + i;
                out[pos] += td[i] * win[i];
                env[pos] += win[i] * win[i];
            }
            if (progress != null && (f & 31) == 0) {
                progress.onProgress(frames <= 1 ? 1f : (float) f / frames);
            }
        }
        float[] result = new float[n];
        for (int i = 0; i < n; i++) {
            int pos = i + 160;
            result[i] = env[pos] > 1e-4f ? out[pos] / env[pos] : 0f;
        }
        if (progress != null) progress.onProgress(1f);
        return result;
    }
}
