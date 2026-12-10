package app.cleanvoice;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;

public final class OnnxTestMain {
    public static void main(String[] args) throws Exception {
        String assets = System.getProperty("assets", "app/src/main/assets/");
        if (!assets.endsWith("/")) assets += "/";
        byte[] model = Files.readAllBytes(Paths.get(assets + "model_int8.onnx"));
        float[][] meta;
        try (InputStream in = new FileInputStream(assets + "dpdfnet_meta.bin")) {
            meta = OnnxDenoiser.loadMeta(in);
        }
        long t0 = System.currentTimeMillis();
        OnnxDenoiser denoiser = new OnnxDenoiser(model, meta[0], meta[1], meta[2]);
        System.out.println("model load+warmup ms=" + (System.currentTimeMillis() - t0));

        test(denoiser, "voices",
                System.getProperty("samples", "../fast-dpdfnet/docs/audio/") + "scenario1_voices_1_noisy.wav",
                System.getProperty("samples", "../fast-dpdfnet/docs/audio/") + "scenario1_voices_4_fast_int8.wav",
                System.getProperty("pyref"),
                System.getProperty("java.io.tmpdir") + "/java_int8_voices.wav");
        test(denoiser, "traffic",
                System.getProperty("samples", "../fast-dpdfnet/docs/audio/") + "scenario2_traffic_horns_1_noisy.wav",
                System.getProperty("samples", "../fast-dpdfnet/docs/audio/") + "scenario2_traffic_horns_4_fast_int8.wav",
                null,
                System.getProperty("java.io.tmpdir") + "/java_int8_traffic.wav");
        denoiser.close();
    }

    static void test(OnnxDenoiser d, String name, String noisyPath, String repoRefPath,
                     String pyRefPath, String outPath) throws Exception {
        WavIO.Audio noisyAudio;
        try (FileInputStream in = new FileInputStream(noisyPath)) {
            noisyAudio = WavIO.read(in);
        }
        long t0 = System.currentTimeMillis();
        float[] out = d.enhance16k(noisyAudio.samples, null);
        long ms = System.currentTimeMillis() - t0;
        WavIO.write(new java.io.File(outPath), out, 16000);
        AudioStats.Stats inStats = AudioStats.compute(noisyAudio.samples, 16000);
        AudioStats.Stats outStats = AudioStats.compute(out, 16000);
        System.out.printf(Locale.US,
                "%s: %d ms for %.1f s (%.1fx RT) | noise floor %.1f -> %.1f dB | peak %.1f dB%n",
                name, ms, noisyAudio.samples.length / 16000.0,
                (noisyAudio.samples.length / 16000.0) / (ms / 1000.0),
                inStats.noiseFloorDb, outStats.noiseFloorDb, outStats.peakDb);
        if (repoRefPath != null) {
            WavIO.Audio ref;
            try (FileInputStream in = new FileInputStream(repoRefPath)) {
                ref = WavIO.read(in);
            }
            System.out.printf(Locale.US, "  SNR vs repo INT8 ref (lag0): %.2f dB%n", snr(out, ref.samples));
        }
        if (pyRefPath != null) {
            WavIO.Audio ref;
            try (FileInputStream in = new FileInputStream(pyRefPath)) {
                ref = WavIO.read(in);
            }
            double maxDiff = 0;
            for (int i = 0; i < Math.min(out.length, ref.samples.length); i++) {
                maxDiff = Math.max(maxDiff, Math.abs(out[i] - ref.samples[i]));
            }
            System.out.printf(Locale.US, "  vs Python streamer same model: SNR %.2f dB, maxdiff %.5f%n",
                    snr(out, ref.samples), maxDiff);
            boolean ok = snr(out, ref.samples) > 35 && outStats.noiseFloorDb < inStats.noiseFloorDb - 10;
            System.out.println(ok ? "PASS onnx-java-" + name : "FAIL onnx-java-" + name);
            if (!ok) System.exit(1);
        }
    }

    static double snr(float[] est, float[] ref) {
        int n = Math.min(est.length, ref.length);
        double num = 0, den = 0;
        for (int i = 0; i < n; i++) {
            num += (double) ref[i] * ref[i];
            double d = est[i] - ref[i];
            den += d * d;
        }
        return 10 * Math.log10(num / Math.max(1e-12, den));
    }
}
