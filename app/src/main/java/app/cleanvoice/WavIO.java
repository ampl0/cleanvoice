package app.cleanvoice;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Minimal RIFF/WAV reader+writer (PCM 8/16/24/32-bit and float32, mono or downmixed). Pure Java. */
final class WavIO {
    private WavIO() {}

    static final class Audio {
        final float[] samples; // mono, nominal range [-1, 1]
        final int sampleRate;
        final int channels;

        Audio(float[] samples, int sampleRate, int channels) {
            this.samples = samples;
            this.sampleRate = sampleRate;
            this.channels = channels;
        }
    }

    static Audio read(InputStream in) throws IOException {
        byte[] all = readAll(in);
        if (all.length < 44 || !"RIFF".equals(str(all, 0, 4)) || !"WAVE".equals(str(all, 8, 4))) {
            throw new IOException("Not a WAV file");
        }
        int fmt = -1;
        int channels = 0;
        int sampleRate = 0;
        int bits = 0;
        byte[] data = null;
        int pos = 12;
        while (pos + 8 <= all.length) {
            String id = str(all, pos, 4);
            long size = u32(all, pos + 4);
            int start = pos + 8;
            if (start > all.length) break;
            int end = (int) Math.min(all.length, start + size);
            if ("fmt ".equals(id) && size >= 16) {
                fmt = u16(all, start);
                if (fmt == 0xFFFE && size >= 40) {
                    fmt = u16(all, start + 24); // WAVE_FORMAT_EXTENSIBLE sub-format tag
                }
                channels = u16(all, start + 2);
                sampleRate = (int) u32(all, start + 4);
                bits = u16(all, start + 14);
            } else if ("data".equals(id)) {
                data = Arrays.copyOfRange(all, start, end);
                break;
            }
            pos = start + (int) size + (int) (size & 1);
        }
        if (data == null || sampleRate <= 0 || channels <= 0) {
            throw new IOException("WAV is missing audio data or format");
        }
        int bytesPerSample = Math.max(1, bits / 8);
        int frameBytes = bytesPerSample * channels;
        int frames = Math.max(0, data.length / frameBytes);
        float[] mono = new float[frames];
        boolean isFloat = fmt == 3;
        for (int f = 0; f < frames; f++) {
            double sum = 0;
            for (int c = 0; c < channels; c++) {
                int off = f * frameBytes + c * bytesPerSample;
                sum += decodeSample(data, off, bits, isFloat);
            }
            mono[f] = (float) (sum / channels);
        }
        return new Audio(mono, sampleRate, channels);
    }

    private static double decodeSample(byte[] d, int off, int bits, boolean isFloat) {
        if (isFloat) {
            if (bits == 32) {
                return ByteBuffer.wrap(d, off, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
            }
            return 0;
        }
        switch (bits) {
            case 8:
                return ((d[off] & 0xFF) - 128) / 128.0;
            case 16: {
                int v = (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
                if (v >= 32768) v -= 65536;
                return v / 32768.0;
            }
            case 24: {
                int v = (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8) | ((d[off + 2] & 0xFF) << 16);
                if (v >= 8388608) v -= 16777216;
                return v / 8388608.0;
            }
            case 32: {
                long v = u32(d, off);
                if (v >= 2147483648L) v -= 4294967296L;
                return v / 2147483648.0;
            }
            default:
                return 0;
        }
    }

    static void write(File file, float[] mono, int sampleRate) throws IOException {
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
            write(out, mono, sampleRate);
        }
    }

    static void write(OutputStream out, float[] mono, int sampleRate) throws IOException {
        int dataBytes = mono.length * 2;
        ByteArrayOutputStream header = new ByteArrayOutputStream(44);
        putStr(header, "RIFF");
        putU32(header, 36 + dataBytes);
        putStr(header, "WAVE");
        putStr(header, "fmt ");
        putU32(header, 16);
        putU16(header, 1); // PCM
        putU16(header, 1); // mono
        putU32(header, sampleRate);
        putU32(header, sampleRate * 2);
        putU16(header, 2);
        putU16(header, 16);
        putStr(header, "data");
        putU32(header, dataBytes);
        out.write(header.toByteArray());
        byte[] chunk = new byte[8192];
        int i = 0;
        while (i < mono.length) {
            int n = Math.min(chunk.length / 2, mono.length - i);
            ByteBuffer bb = ByteBuffer.wrap(chunk, 0, n * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int j = 0; j < n; j++) {
                float v = Math.max(-1f, Math.min(0.99997f, mono[i + j]));
                bb.putShort((short) Math.round(v * 32767f));
            }
            out.write(chunk, 0, n * 2);
            i += n;
        }
        out.flush();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        InputStream src = in instanceof BufferedInputStream ? in : new BufferedInputStream(in);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = src.read(buf)) >= 0) {
            if (n > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String str(byte[] b, int off, int len) {
        return new String(b, off, len, StandardCharsets.US_ASCII);
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static void putStr(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        out.write(b, 0, b.length);
    }

    private static void putU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void putU32(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >> 8) & 0xFF));
        out.write((int) ((v >> 16) & 0xFF));
        out.write((int) ((v >> 24) & 0xFF));
    }
}
