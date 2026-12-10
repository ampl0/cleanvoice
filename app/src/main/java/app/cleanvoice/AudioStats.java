package app.cleanvoice;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
        if (x == null || x.length == 0 || sampleRate <= 0) {
            Stats s = new Stats();
            s.peakDb = -120; s.rmsDb = -120; s.noiseFloorDb = -120;
            return s;
        }
        double peak = 0;
        double sumSq = 0;
        for (float v : x) {
            double a = Math.abs(v);
            if (a > peak) peak = a;
            sumSq += (double) v * v;
        }
        int win = Math.max(1, sampleRate / 5); // 200 ms
        int nWin = Math.max(1, x.length / win);
        double[] winDb = new double[nWin];
        for (int w = 0; w < nWin; w++) {
            int from = w * win;
            int to = Math.min(x.length, from + win);
            double ss = 0;
            for (int i = from; i < to; i++) ss += (double) x[i] * x[i];
            winDb[w] = db(Math.sqrt(ss / Math.max(1, to - from)));
        }
        return finish(peak, sumSq, x.length, winDb, sampleRate);
    }

    /** Same statistics computed by streaming windows from disk — no full decode. */
    static Stats computeStreaming(WavIO.WavReader reader) throws IOException {
        int sr = reader.sampleRate();
        int win = Math.max(1, sr / 5);
        double peak = 0;
        double sumSq = 0;
        long total = 0;
        List<Double> winDbList = new ArrayList<>();
        float[] buf;
        long pos = 0;
        while ((buf = reader.readFrames(pos, win)).length > 0) {
            double ss = 0;
            for (float v : buf) {
                double a = Math.abs(v);
                if (a > peak) peak = a;
                ss += (double) v * v;
            }
            sumSq += ss;
            total += buf.length;
            winDbList.add(db(Math.sqrt(ss / buf.length)));
            pos += buf.length;
            if (buf.length < win) break;
        }
        if (total == 0) {
            Stats s = new Stats();
            s.peakDb = -120; s.rmsDb = -120; s.noiseFloorDb = -120;
            return s;
        }
        double[] winDb = new double[winDbList.size()];
        for (int i = 0; i < winDb.length; i++) winDb[i] = winDbList.get(i);
        return finish(peak, sumSq, total, winDb, sr);
    }

    private static Stats finish(double peak, double sumSq, long n, double[] winDb, int sampleRate) {
        Stats s = new Stats();
        s.durationSec = (double) n / sampleRate;
        s.peakDb = db(peak);
        s.rmsDb = db(Math.sqrt(sumSq / Math.max(1, n)));
        int silence = 0;
        for (double d : winDb) if (d < -50.0) silence++;
        double[] sorted = winDb.clone();
        Arrays.sort(sorted);
        s.noiseFloorDb = sorted[(int) (0.10 * (sorted.length - 1))];
        s.silencePct = 100.0 * silence / Math.max(1, winDb.length);
        double activeSum = 0;
        int activeN = 0;
        for (double d : winDb) {
            if (d > s.noiseFloorDb + 12.0) {
                activeSum += Math.pow(10.0, d / 10.0);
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
