package app.cleanvoice;

/**
 * 320-point FFT (320 = 2^6 * 5) via recursive Cooley-Tukey factorisation.
 * Pure Java, no Android imports, so it can be unit-tested on the host JVM.
 * Twiddles are looked up in a shared 320-entry table (every recursion length
 * divides 320, so every angle is a multiple of 2*pi/320).
 */
final class Fft320 {
    private Fft320() {}

    private static final float[] COS = new float[320];
    private static final float[] SIN = new float[320];

    static {
        for (int i = 0; i < 320; i++) {
            double a = -2.0 * Math.PI * i / 320.0;
            COS[i] = (float) Math.cos(a);
            SIN[i] = (float) Math.sin(a);
        }
    }

    /** Real input of length 320 -> first 161 complex bins. */
    static void rfft320(float[] x, float[] re161, float[] im161) {
        float[] re = new float[320];
        float[] im = new float[320];
        float[] outRe = new float[320];
        float[] outIm = new float[320];
        System.arraycopy(x, 0, re, 0, 320);
        fftRec(re, im, 320, outRe, outIm);
        System.arraycopy(outRe, 0, re161, 0, 161);
        System.arraycopy(outIm, 0, im161, 0, 161);
    }

    /** 161 complex bins -> real output of length 320 (Hermitian completion + inverse FFT). */
    static void irfft320(float[] re161, float[] im161, float[] x) {
        float[] re = new float[320];
        float[] im = new float[320];
        float[] fRe = new float[320];
        float[] fIm = new float[320];
        float[] outRe = new float[320];
        float[] outIm = new float[320];
        for (int i = 0; i < 161; i++) {
            re[i] = re161[i];
            im[i] = -im161[i]; // conjugate first: ifft(X) = conj(fft(conj(X))) / N
        }
        for (int i = 1; i < 160; i++) {
            re[320 - i] = re161[i];
            im[320 - i] = im161[i]; // conj of mirrored bin, with the sign flip above already applied
        }
        fftRec(re, im, 320, fRe, fIm);
        for (int i = 0; i < 320; i++) {
            x[i] = fRe[i] / 320.0f;
        }
    }

    private static void fftRec(float[] re, float[] im, int n, float[] outRe, float[] outIm) {
        if (n == 1) {
            outRe[0] = re[0];
            outIm[0] = im[0];
            return;
        }
        int p = (n % 2 == 0) ? 2 : 5;
        int m = n / p;
        float[][] subRe = new float[p][];
        float[][] subIm = new float[p][];
        float[][] subOutRe = new float[p][];
        float[][] subOutIm = new float[p][];
        for (int q = 0; q < p; q++) {
            subRe[q] = new float[m];
            subIm[q] = new float[m];
            subOutRe[q] = new float[m];
            subOutIm[q] = new float[m];
            for (int i = 0; i < m; i++) {
                subRe[q][i] = re[q + i * p];
                subIm[q][i] = im[q + i * p];
            }
            fftRec(subRe[q], subIm[q], m, subOutRe[q], subOutIm[q]);
        }
        int scale = 320 / n;
        for (int k = 0; k < n; k++) {
            int km = k % m;
            float sumRe = 0f;
            float sumIm = 0f;
            for (int q = 0; q < p; q++) {
                int idx = (q * k * scale) % 320;
                float twRe = COS[idx];
                float twIm = SIN[idx];
                float a = subOutRe[q][km];
                float b = subOutIm[q][km];
                sumRe += a * twRe - b * twIm;
                sumIm += a * twIm + b * twRe;
            }
            outRe[k] = sumRe;
            outIm[k] = sumIm;
        }
    }
}
