package app.cleanvoice;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Locale;
import java.util.Random;

public final class TestMain {
    static final String SAMPLE_DIR = System.getProperty("samples", "../fast-dpdfnet/docs/audio/");
    static int failures = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.printf(Locale.US, "%s %s %s%n", ok ? "PASS" : "FAIL", name, detail);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        // --- FFT vs naive DFT
        Random rng = new Random(42);
        float[] x = new float[320];
        for (int i = 0; i < 320; i++) x[i] = rng.nextFloat() * 2 - 1;
        float[] re = new float[161];
        float[] im = new float[161];
        Fft320.rfft320(x, re, im);
        double maxErr = 0;
        for (int k = 0; k < 161; k++) {
            double sr = 0, si = 0;
            for (int n = 0; n < 320; n++) {
                double a = -2 * Math.PI * k * n / 320.0;
                sr += x[n] * Math.cos(a);
                si += x[n] * Math.sin(a);
            }
            maxErr = Math.max(maxErr, Math.abs(sr - re[k]));
            maxErr = Math.max(maxErr, Math.abs(si - im[k]));
        }
        check("fft-vs-dft", maxErr < 1e-3, "maxErr=" + maxErr);

        float[] back = new float[320];
        Fft320.irfft320(re, im, back);
        double maxErr2 = 0;
        for (int i = 0; i < 320; i++) maxErr2 = Math.max(maxErr2, Math.abs(back[i] - x[i]));
        check("irfft-roundtrip", maxErr2 < 1e-4, "maxErr=" + maxErr2);

        // --- reflectPad indices (cross-checked against numpy in the driver script)
        float[] small = {0, 1, 2, 3, 4, 5, 6};
        float[] padded = Denoiser.reflectPad(small, 3, 4);
        StringBuilder sb = new StringBuilder();
        for (float v : padded) sb.append((int) v).append(',');
        System.out.println("REFLECT=" + sb);

        // --- WAV read + roundtrip on the bundled voices sample
        String noisyPath = SAMPLE_DIR + "scenario1_voices_1_noisy.wav";
        WavIO.Audio audio;
        try (FileInputStream in = new FileInputStream(noisyPath)) {
            audio = WavIO.read(in);
        }
        check("wav-read", audio.sampleRate == 16000 && audio.samples.length == 142400,
                "sr=" + audio.sampleRate + " n=" + audio.samples.length);
        File tmp = new File(System.getProperty("java.io.tmpdir"), "cleanvoice-roundtrip.wav");
        WavIO.write(tmp, audio.samples, 16000);
        WavIO.Audio audio2;
        try (FileInputStream in = new FileInputStream(tmp)) {
            audio2 = WavIO.read(in);
        }
        double rtErr = 0;
        for (int i = 0; i < audio.samples.length; i++) {
            rtErr = Math.max(rtErr, Math.abs(audio2.samples[i] - audio.samples[i]));
        }
        check("wav-roundtrip", rtErr < 3.5e-5, "maxErr=" + rtErr);

        // --- Stats on noisy vs repo reference-cleaned
        AudioStats.Stats noisy = AudioStats.compute(audio.samples, 16000);
        WavIO.Audio ref;
        try (FileInputStream in = new FileInputStream(
                SAMPLE_DIR + "scenario1_voices_2_upstream.wav")) {
            ref = WavIO.read(in);
        }
        AudioStats.Stats refStats = AudioStats.compute(ref.samples, 16000);
        System.out.printf(Locale.US, "STATS noisy: %s%n", AudioStats.describe(noisy).replace('\n', ' '));
        System.out.printf(Locale.US, "STATS refclean: %s%n", AudioStats.describe(refStats).replace('\n', ' '));
        check("stats-noisefloor-order", refStats.noiseFloorDb < noisy.noiseFloorDb,
                "noisyFloor=" + noisy.noiseFloorDb + " cleanFloor=" + refStats.noiseFloorDb);

        // --- DSP fallback denoiser: noise floor should drop, output finite
        float[] dspOut = new DspDenoiser().enhance16k(audio.samples, null);
        AudioStats.Stats dspStats = AudioStats.compute(dspOut, 16000);
        double sisnr = siSnr(dspOut, ref.samples);
        System.out.printf(Locale.US, "STATS dsp: %s SI-SNR-vs-ref=%.2f dB%n",
                AudioStats.describe(dspStats).replace('\n', ' '), sisnr);
        check("dsp-finite", dspOut.length == audio.samples.length && allFinite(dspOut), "len=" + dspOut.length);
        double noisySiSnr = siSnr(audio.samples, ref.samples);
        // Competing voices are beyond spectral gating (that is DPDFNet's job);
        // the fallback must at least not make things worse.
        check("dsp-not-worse", sisnr >= noisySiSnr - 0.5,
                "dsp=" + sisnr + " noisy=" + noisySiSnr);
        // Stationary noise (traffic) is what spectral gating is designed for.
        WavIO.Audio traffic;
        try (FileInputStream in = new FileInputStream(
                SAMPLE_DIR + "scenario2_traffic_horns_1_noisy.wav")) {
            traffic = WavIO.read(in);
        }
        float[] dspTraffic = new DspDenoiser().enhance16k(traffic.samples, null);
        AudioStats.Stats tNoisy = AudioStats.compute(traffic.samples, 16000);
        AudioStats.Stats tDsp = AudioStats.compute(dspTraffic, 16000);
        System.out.printf(Locale.US, "STATS traffic-noisy floor=%.1f dsp floor=%.1f%n",
                tNoisy.noiseFloorDb, tDsp.noiseFloorDb);
        check("dsp-traffic-noisefloor-drop", tDsp.noiseFloorDb < tNoisy.noiseFloorDb - 3.0,
                "delta=" + (tDsp.noiseFloorDb - tNoisy.noiseFloorDb));

        // --- Resampler length
        float[] rs = Resample.to16k(new float[44100], 44100);
        check("resample-len", rs.length == 16000, "len=" + rs.length);

        // --- WavReader random-access slices vs whole-file read
        try (WavIO.WavReader reader = new WavIO.WavReader(tmp)) {
            float[] slice = reader.readFrames(100000, 5000);
            double sliceErr = 0;
            for (int i = 0; i < slice.length; i++) {
                sliceErr = Math.max(sliceErr, Math.abs(slice[i] - audio.samples[100000 + i]));
            }
            check("wavreader-slice", reader.frames() == audio.samples.length && sliceErr < 3.5e-5,
                    "frames=" + reader.frames() + " maxErr=" + sliceErr);
        }

        // --- SegmentedCleaner on a 75 s looped traffic file (streamed, low memory)
        {
            int target = 75 * 16000;
            float[] looped = new float[target];
            for (int i = 0; i < target; i++) {
                looped[i] = traffic.samples[i % traffic.samples.length];
            }
            File segIn = new File(System.getProperty("java.io.tmpdir"), "cleanvoice-seg-in.wav");
            File segOut = new File(System.getProperty("java.io.tmpdir"), "cleanvoice-seg-out.wav");
            WavIO.write(segIn, looped, 16000);
            SegmentedCleaner.clean(segIn, segOut, new DspDenoiser(), true, null);
            WavIO.Audio segAudio;
            try (FileInputStream in = new FileInputStream(segOut)) {
                segAudio = WavIO.read(in);
            }
            AudioStats.Stats segStats;
            try (WavIO.WavReader reader = new WavIO.WavReader(segOut)) {
                segStats = AudioStats.computeStreaming(reader);
            }
            AudioStats.Stats loopStats = AudioStats.compute(looped, 16000);
            check("segmented-len", segAudio.samples.length == target,
                    "len=" + segAudio.samples.length);
            check("segmented-finite", allFinite(segAudio.samples), "");
            check("segmented-noisefloor-drop",
                    segStats.noiseFloorDb < loopStats.noiseFloorDb - 3.0,
                    "in=" + loopStats.noiseFloorDb + " out=" + segStats.noiseFloorDb);
        }

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        System.exit(failures == 0 ? 0 : 1);
    }

    static boolean allFinite(float[] x) {
        for (float v : x) if (!Float.isFinite(v)) return false;
        return true;
    }

    static double siSnr(float[] est, float[] ref) {
        int n = Math.min(est.length, ref.length);
        double ee = 0, rr = 0, er = 0;
        for (int i = 0; i < n; i++) { ee += (double) est[i] * est[i]; rr += (double) ref[i] * ref[i]; er += (double) est[i] * ref[i]; }
        if (ee == 0 || rr == 0) return -999;
        double alpha = er / rr;
        double sNoise = 0, sTarget = 0;
        for (int i = 0; i < n; i++) {
            double target = alpha * ref[i];
            double noise = est[i] - target;
            sTarget += target * target;
            sNoise += noise * noise;
        }
        return 10 * Math.log10(sTarget / Math.max(1e-12, sNoise));
    }
}
