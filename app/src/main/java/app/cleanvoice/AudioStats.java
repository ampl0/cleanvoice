package app.cleanvoice;

import java.util.Arrays;
import java.util.Locale;

/** Simple, honest audio measurements shown to the user. Pure Java. */
final class AudioStats {
    private AudioStats() {}

    static final class Stats {
        double durationSec;
        double peakDb;
        double rmsDb;
        double noiseFloorDb;
        double snrDb;      // active level above the estimated noise floor
        double silencePct; // share of 200 ms windows below -50 dBFS
    }

    static Stats compute(float[] x, int sampleRate) {
        Stats s = new Stats();
        if (x == null || x.length == 0 || sampleRate <= 0) {
            s.peakDb = -120; s.rmsDb = -120; s.noiseFloorDb = -120;
            return s;
        }
        s.durationSec = (double) x.length / sampleRate;
        double peak = 0;
        double sumSq = 0;
        for (float v : x) {
            double a = Math.abs(v);
            if (a > peak) peak = a;
            sumSq += (double) v * v;
        }
        s.peakDb = db(peak);
        s.rmsDb = db(Math.sqrt(sumSq / x.length));

        int win = Math.max(1, sampleRate / 5); // 200 ms
        int nWin = Math.max(1, x.length / win);
        double[] winDb = new double[nWin];
        int silence = 0;
        for (int w = 0; w < nWin; w++) {
            int from = w * win;
            int to = Math.min(x.length, from + win);
            double ss = 0;
            for (int i = from; i < to; i++) ss += (double) x[i] * x[i];
            winDb[w] = db(Math.sqrt(ss / Math.max(1, to - from)));
            if (winDb[w] < -50.0) silence++;
        }
        double[] sorted = winDb.clone();
        Arrays.sort(sorted);
        s.noiseFloorDb = sorted[(int) (0.10 * (sorted.length - 1))];
        s.silencePct = 100.0 * silence / nWin;

        double activeSum = 0;
        int activeN = 0;
        for (double d : winDb) {
            if (d > s.noiseFloorDb + 12.0) {
                activeSum += Math.pow(10.0, d / 10.0); // mean-square domain
                activeN++;
            }
        }
        double activeDb = activeN > 0 ? 10.0 * Math.log10(activeSum / activeN) : s.rmsDb;
        s.snrDb = activeDb - s.noiseFloorDb;
        return s;
    }

    static double db(double linear) {
        if (linear <= 0) return -120.0;
        double v = 20.0 * Math.log10(linear);
        return Math.max(-120.0, v);
    }

    static String fmtDuration(double sec) {
        if (sec < 60) return String.format(Locale.US, "%.1f s", sec);
        int m = (int) (sec / 60);
        double rest = sec - m * 60;
        return String.format(Locale.US, "%d min %.0f s", m, rest);
    }

    static String describe(Stats s) {
        return String.format(Locale.US,
                "Duration %.1f s · Peak %.1f dB · Level %.1f dB\n"
                        + "Noise floor %.1f dB · Voice above noise ~%.1f dB · Silence %.0f%%",
                s.durationSec, s.peakDb, s.rmsDb, s.noiseFloorDb, s.snrDb, s.silencePct);
    }
}
