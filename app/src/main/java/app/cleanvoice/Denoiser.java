package app.cleanvoice;

/** A 16 kHz mono denoiser. Implementations must not mutate the input array. */
interface Denoiser {
    interface Progress {
        void onProgress(float fraction);
    }

    float[] enhance16k(float[] mono16k, Progress progress) throws Exception;

    static float[] vorbisWindow320() {
        float[] w = new float[320];
        for (int i = 0; i < 320; i++) {
            double s = Math.sin(Math.PI * (i + 0.5) / 320.0);
            w[i] = (float) Math.sin(0.5 * Math.PI * s * s);
        }
        return w;
    }

    /** numpy.pad(mode="reflect") equivalent: mirror without repeating the edge sample. */
    static float[] reflectPad(float[] x, int left, int right) {
        if (x.length == 0) return new float[left + right];
        float[] out = new float[left + x.length + right];
        for (int i = 0; i < out.length; i++) {
            out[i] = x[reflectIndex(i - left, x.length)];
        }
        return out;
    }

    static int reflectIndex(int i, int n) {
        if (n <= 1) return 0;
        int period = 2 * (n - 1);
        int m = ((i % period) + period) % period;
        return m < n ? m : period - m;
    }
}
