package app.cleanvoice;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java port of fast-dpdfnet's streaming runtime (streamer.py) for the fixed T=10
 * (100 ms) INT8 model. Runs one stream at a time in 100 ms chunks so the small
 * model stays hot in cache. Buffer layouts and constants mirror the Python code
 * exactly; short audio is pre-padded/reflection-trimmed like enhance() there.
 */
final class OnnxDenoiser implements Denoiser, AutoCloseable {
    private static final int HOP = 160;
    private static final int T = 10;
    private static final int CHUNK = T * HOP;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final float[] erbFb;     // [161, 32]
    private final float[] erbInit;   // [32]
    private final float[] specInit;  // [96]
    private final float[] vorbis = Denoiser.vorbisWindow320();

    // Per-stream recurrent state (flat, row-major; batch = 1).
    private float[] erbSt;
    private float[] specSt;
    private final float[] stftTail = new float[HOP];
    private final float[] olaTail = new float[HOP];
    private final float[] erbC0 = new float[64];
    private final float[] dfC0 = new float[384];
    private final float[] hEnc = new float[256];
    private final float[] hErb = new float[512];
    private final float[] hDf = new float[512];
    private final float[] dfConvpBuf = new float[64 * 4 * 96];
    private final float[] maskSpecBuf = new float[2 * 161 * 2];
    private final float[] coefsBuf = new float[2 * 96 * 5 * 2];
    private final float[] dfSpecBuf = new float[4 * 161 * 2];

    OnnxDenoiser(byte[] modelBytes, float[] erbFb, float[] erbInit, float[] specInit) throws Exception {
        if (erbFb.length != 161 * 32 || erbInit.length != 32 || specInit.length != 96) {
            throw new IllegalArgumentException("Bad DPDFNet metadata sizes");
        }
        this.erbFb = erbFb;
        this.erbInit = erbInit;
        this.specInit = specInit;
        this.env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        opts.setIntraOpNumThreads(2);
        opts.setInterOpNumThreads(1);
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        this.session = env.createSession(modelBytes, opts);
        // Pay graph-optimisation / first-run cost at load time, not on the user's first tap.
        resetState();
        processStep(new float[CHUNK]);
        resetState();
    }

    /** Meta bundle layout (little-endian float32): erbFb[161*32], erbInit[32], specInit[96]. */
    static float[][] loadMeta(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) bos.write(buf, 0, n);
        }
        ByteBuffer bb = ByteBuffer.wrap(bos.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        int total = 161 * 32 + 32 + 96;
        if (bb.remaining() < total * 4) throw new IllegalArgumentException("Meta bundle too small");
        float[] erbFb = new float[161 * 32];
        float[] erbInit = new float[32];
        float[] specInit = new float[96];
        bb.asFloatBuffer().get(erbFb, 0, erbFb.length);
        bb.position(erbFb.length * 4);
        bb.asFloatBuffer().get(erbInit, 0, erbInit.length);
        bb.position((erbFb.length + erbInit.length) * 4);
        bb.asFloatBuffer().get(specInit, 0, specInit.length);
        return new float[][]{erbFb, erbInit, specInit};
    }

    private void resetState() {
        erbSt = erbInit.clone();
        specSt = specInit.clone();
        java.util.Arrays.fill(stftTail, 0f);
        java.util.Arrays.fill(olaTail, 0f);
        java.util.Arrays.fill(erbC0, 0f);
        java.util.Arrays.fill(dfC0, 0f);
        java.util.Arrays.fill(hEnc, 0f);
        java.util.Arrays.fill(hErb, 0f);
        java.util.Arrays.fill(hDf, 0f);
        java.util.Arrays.fill(dfConvpBuf, 0f);
        java.util.Arrays.fill(maskSpecBuf, 0f);
        java.util.Arrays.fill(coefsBuf, 0f);
        java.util.Arrays.fill(dfSpecBuf, 0f);
    }

    @Override
    public synchronized float[] enhance16k(float[] x, Progress progress) throws Exception {
        if (x.length == 0) return new float[0];
        resetState();
        float[] padded = Denoiser.reflectPad(x, HOP, 480 + CHUNK);
        int nFrames = ((padded.length - HOP) / CHUNK) * T;
        int streamLen = nFrames * HOP;
        System.arraycopy(padded, 0, stftTail, 0, HOP);
        float[] clean = new float[streamLen];
        float[] chunk = new float[CHUNK];
        for (int pos = 0, done = 0; pos < streamLen; pos += CHUNK, done += CHUNK) {
            System.arraycopy(padded, HOP + pos, chunk, 0, CHUNK);
            float[] out = processStep(chunk);
            System.arraycopy(out, 0, clean, pos, CHUNK);
            if (progress != null) {
                progress.onProgress((float) (done + CHUNK) / streamLen);
            }
        }
        float[] result = new float[x.length];
        System.arraycopy(clean, 2 * HOP, result, 0, x.length);
        return result;
    }

    private float[] processStep(float[] pcm) throws Exception {
        // --- STFT framing: [stftTail | pcm], 320-sample Vorbis-windowed frames, hop 160.
        float[] buf = new float[HOP + CHUNK];
        System.arraycopy(stftTail, 0, buf, 0, HOP);
        System.arraycopy(pcm, 0, buf, HOP, CHUNK);
        System.arraycopy(pcm, CHUNK - HOP, stftTail, 0, HOP);

        float[] specScaled = new float[T * 161 * 2];
        float[] pwr = new float[T * 161];
        float[] frame = new float[320];
        float[] re = new float[161];
        float[] im = new float[161];
        for (int t = 0; t < T; t++) {
            for (int i = 0; i < 320; i++) {
                frame[i] = buf[t * HOP + i] * vorbis[i];
            }
            Fft320.rfft320(frame, re, im);
            for (int f = 0; f < 161; f++) {
                float sr = re[f] * 0.003125f;
                float si = im[f] * 0.003125f;
                specScaled[(t * 161 + f) * 2] = sr;
                specScaled[(t * 161 + f) * 2 + 1] = si;
                pwr[t * 161 + f] = sr * sr + si * si;
            }
        }

        // --- ERB features + running normalisation (mirrors streamer.py constants).
        float[] erbFeat = new float[T * 32];
        float[] specFeat = new float[2 * T * 96];
        final float a = 0.9800000190734863f;
        final float oneMinusA = 0.019999999552965164f;
        float[] erbRaw = new float[32];
        for (int t = 0; t < T; t++) {
            java.util.Arrays.fill(erbRaw, 0f);
            for (int f = 0; f < 161; f++) {
                float p = pwr[t * 161 + f];
                if (p == 0f) continue;
                int base = f * 32;
                for (int b = 0; b < 32; b++) erbRaw[b] += p * erbFb[base + b];
            }
            for (int b = 0; b < 32; b++) {
                erbRaw[b] = (float) (Math.log(erbRaw[b] + 1e-10) * (10.0 / 2.3025851249694824));
                erbSt[b] = erbSt[b] * a + erbRaw[b] * oneMinusA;
                erbFeat[t * 32 + b] = (erbRaw[b] - erbSt[b]) * 0.025f;
            }
            for (int f = 0; f < 96; f++) {
                specSt[f] = specSt[f] * a + (float) Math.sqrt(pwr[t * 161 + f]) * oneMinusA;
                float div = (float) (1.0 / Math.sqrt(specSt[f] + 1e-12));
                specFeat[f + t * 96] = specScaled[(t * 161 + f) * 2] * div;
                specFeat[T * 96 + f + t * 96] = specScaled[(t * 161 + f) * 2 + 1] * div;
            }
        }

        // --- Single batched ONNX pass for this 100 ms chunk.
        Map<String, OnnxTensor> feeds = new LinkedHashMap<>();
        List<OnnxTensor> owned = new ArrayList<>();
        float[] specE;
        try {
            addFeed(feeds, owned, "erb_feat", erbFeat, new long[]{1, 1, T, 32});
            addFeed(feeds, owned, "spec_feat", specFeat, new long[]{1, 2, T, 96});
            addFeed(feeds, owned, "spec_scaled", specScaled, new long[]{1, T, 161, 2});
            addFeed(feeds, owned, "erb_c0_buf", erbC0, new long[]{1, 1, 2, 32});
            addFeed(feeds, owned, "df_c0_buf", dfC0, new long[]{1, 2, 2, 96});
            addFeed(feeds, owned, "h_enc", hEnc, new long[]{1, 1, 256});
            addFeed(feeds, owned, "h_erb", hErb, new long[]{2, 1, 256});
            addFeed(feeds, owned, "h_df", hDf, new long[]{2, 1, 256});
            addFeed(feeds, owned, "df_convp_buf", dfConvpBuf, new long[]{1, 64, 4, 96});
            addFeed(feeds, owned, "mask_spec_buf", maskSpecBuf, new long[]{1, 2, 161, 2});
            addFeed(feeds, owned, "coefs_buf", coefsBuf, new long[]{1, 2, 96, 5, 2});
            addFeed(feeds, owned, "df_spec_buf", dfSpecBuf, new long[]{1, 4, 161, 2});

            specE = new float[T * 161 * 2];
            try (OrtSession.Result res = session.run(feeds)) {
                copyOut(res, 0, specE);
                copyOut(res, 1, erbC0);
                copyOut(res, 2, dfC0);
                copyOut(res, 3, hEnc);
                copyOut(res, 4, hErb);
                copyOut(res, 5, hDf);
                copyOut(res, 6, dfConvpBuf);
                copyOut(res, 7, maskSpecBuf);
                copyOut(res, 8, coefsBuf);
                copyOut(res, 9, dfSpecBuf);
            }
        } finally {
            for (OnnxTensor t : owned) {
                try { t.close(); } catch (Exception ignored) {}
            }
        }

        // --- ISTFT + overlap-add with the carried tail.
        float[] out = new float[CHUNK + HOP];
        System.arraycopy(olaTail, 0, out, 0, HOP);
        float[] td = new float[320];
        float[] sre = new float[161];
        float[] sim = new float[161];
        for (int t = 0; t < T; t++) {
            for (int f = 0; f < 161; f++) {
                sre[f] = specE[(t * 161 + f) * 2];
                sim[f] = specE[(t * 161 + f) * 2 + 1];
            }
            Fft320.irfft320(sre, sim, td);
            for (int i = 0; i < 320; i++) {
                out[t * HOP + i] += td[i] * vorbis[i];
            }
        }
        System.arraycopy(out, CHUNK, olaTail, 0, HOP);
        float[] result = new float[CHUNK];
        System.arraycopy(out, 0, result, 0, CHUNK);
        return result;
    }

    private void addFeed(Map<String, OnnxTensor> feeds, List<OnnxTensor> owned,
                         String name, float[] data, long[] shape) throws Exception {
        OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape);
        feeds.put(name, tensor);
        owned.add(tensor);
    }

    private static void copyOut(OrtSession.Result res, int index, float[] dst) throws Exception {
        OnnxTensor tensor = (OnnxTensor) res.get(index);
        FloatBuffer fb = tensor.getFloatBuffer();
        fb.rewind();
        if (fb.remaining() < dst.length) {
            throw new IllegalStateException("Output " + index + " too small: " + fb.remaining());
        }
        fb.get(dst, 0, dst.length);
    }

    @Override
    public void close() throws Exception {
        session.close();
    }
}
