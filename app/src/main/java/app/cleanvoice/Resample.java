package app.cleanvoice;

/** Sample-rate conversion to 16 kHz with Catmull-Rom cubic interpolation. Pure Java. */
final class Resample {
    private Resample() {}

    static float[] to16k(float[] x, int sampleRate) {
        if (sampleRate == 16000 || x.length == 0) return x;
        int outLen = (int) Math.round((double) x.length * 16000.0 / sampleRate);
        float[] out = new float[outLen];
        double ratio = (double) sampleRate / 16000.0;
        for (int i = 0; i < outLen; i++) {
            double pos = i * ratio;
            int idx = (int) Math.floor(pos);
            double frac = pos - idx;
            out[i] = (float) cubic(x, idx - 1, x, idx, x, idx + 1, x, idx + 2, frac);
        }
        return out;
    }

    private static double cubic(float[] a, int ia, float[] b, int ib, float[] c, int ic, float[] d, int id, double t) {
        double p0 = at(a, ia), p1 = at(b, ib), p2 = at(c, ic), p3 = at(d, id);
        double t2 = t * t, t3 = t2 * t;
        return 0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2
                + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
    }

    private static double at(float[] x, int i) {
        if (i < 0) return x[0];
        if (i >= x.length) return x[x.length - 1];
        return x[i];
    }
}
