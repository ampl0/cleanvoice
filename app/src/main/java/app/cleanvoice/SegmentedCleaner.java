package app.cleanvoice;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Memory-safe file-to-file cleaning for long recordings: the input WAV is
 * read segment by segment (30 s core + 1 s context on each side), cleaned,
 * and streamed to the output WAV — the whole file is never held in memory.
 * The 1 s context is far larger than the model's 30 ms lookahead, so joins
 * are inaudible. Short files keep using the whole-array path (exact parity
 * with the Python streamer); this path is for files over ~60 s.
 */
final class SegmentedCleaner {
    private SegmentedCleaner() {}

    static final class Cancelled extends RuntimeException {
        Cancelled() { super("Cancelled"); }
    }

    interface Progress {
        void onProgress(float fraction);
    }

    private static final long CORE = 30L * 16000;
    private static final long CTX = 16000;

    static long framesOf(File wav) throws IOException {
        try (WavIO.WavReader reader = new WavIO.WavReader(wav)) {
            return reader.frames();
        }
    }

    static double peakOf(File wav) throws IOException {
        try (WavIO.WavReader reader = new WavIO.WavReader(wav)) {
            double peak = 0;
            float[] buf;
            long pos = 0;
            while ((buf = reader.readFrames(pos, 80000)).length > 0) {
                for (float v : buf) peak = Math.max(peak, Math.abs(v));
                pos += buf.length;
                if (buf.length < 80000) break;
            }
            return peak;
        }
    }

    static void clean(File inWav, File outWav, Denoiser denoiser,
                      boolean autoLevel, Progress progress) throws Exception {
        try (WavIO.WavReader reader = new WavIO.WavReader(inWav)) {
            if (reader.sampleRate() != 16000) {
                throw new IOException("Segmented cleaning needs 16 kHz WAV, got "
                        + reader.sampleRate() + " Hz");
            }
            long total = reader.frames();
            float gain = 1f;
            if (autoLevel) {
                double peak = 0;
                float[] buf;
                long pos = 0;
                while ((buf = reader.readFrames(pos, 80000)).length > 0) {
                    for (float v : buf) peak = Math.max(peak, Math.abs(v));
                    pos += buf.length;
                    if (buf.length < 80000) break;
                }
                if (peak > 0.01) gain = (float) (0.89 / peak);
            }
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outWav))) {
                WavIO.writeHeader(out, total, 16000);
                for (long start = 0; start < total; start += CORE) {
                    long segStart = Math.max(0, start - CTX);
                    long segEnd = Math.min(total, start + CORE + CTX);
                    int segLen = (int) (segEnd - segStart);
                    float[] seg = reader.readFrames(segStart, segLen);
                    final long segStartF = segStart;
                    final long startF = start;
                    final long totalF = total;
                    float[] cleaned = denoiser.enhance16k(seg, frac -> {
                        long done = startF + Math.round(frac * seg.length) - (startF - segStartF);
                        float overall = totalF == 0 ? 1f
                                : Math.max(0f, Math.min(1f, (float) done / totalF));
                        if (progress != null) progress.onProgress(overall);
                    });
                    int offset = (int) (start - segStart);
                    int coreLen = (int) Math.min(CORE, total - start);
                    float[] slice = Arrays.copyOfRange(cleaned, offset, offset + coreLen);
                    if (gain != 1f) {
                        for (int i = 0; i < slice.length; i++) slice[i] *= gain;
                    }
                    WavIO.writeSamples(out, slice);
                    if (progress != null) {
                        progress.onProgress((float) (start + coreLen) / Math.max(1, total));
                    }
                }
                out.flush();
            }
        }
    }
}
