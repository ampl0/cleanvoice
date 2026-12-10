package app.cleanvoice;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;

/** Decodes common compressed audio (m4a/mp3/aac/ogg…) to mono float PCM via MediaCodec. */
final class AudioDecoder {
    private AudioDecoder() {}

    private static final int MAX_SECONDS = 30 * 60;

    static WavIO.Audio decode(Context context, Uri uri) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        try {
            extractor.setDataSource(context, uri, null);
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0 || format == null) {
                throw new IOException("No audio track found in that file");
            }
            int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = Math.max(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
            String mime = format.getString(MediaFormat.KEY_MIME);
            extractor.selectTrack(track);
            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(format, null, null, 0);
            decoder.start();

            List<float[]> chunks = new ArrayList<>();
            long totalFrames = 0;
            long maxFrames = (long) sampleRate * MAX_SECONDS;
            boolean inputDone = false;
            boolean outputDone = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int idleRounds = 0;
            while (!outputDone) {
                if (!inputDone) {
                    int inIdx = decoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = decoder.getInputBuffer(inIdx);
                        int size = extractor.readSampleData(inBuf, 0);
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIdx = decoder.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = decoder.getOutputFormat();
                    if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = Math.max(1, outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        maxFrames = (long) sampleRate * MAX_SECONDS;
                    }
                } else if (outIdx >= 0) {
                    ByteBuffer outBuf = decoder.getOutputBuffer(outIdx);
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        ShortBuffer shorts = outBuf.order(ByteOrder.nativeOrder()).asShortBuffer();
                        int frames = shorts.remaining() / channels;
                        float[] mono = new float[frames];
                        for (int fr = 0; fr < frames; fr++) {
                            int sum = 0;
                            for (int c = 0; c < channels; c++) {
                                sum += shorts.get(fr * channels + c);
                            }
                            mono[fr] = (sum / (float) channels) / 32768f;
                        }
                        chunks.add(mono);
                        totalFrames += frames;
                        if (totalFrames > maxFrames) {
                            throw new IOException("Audio is longer than 30 minutes; please trim it first");
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false);
                    idleRounds = 0;
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (++idleRounds > 200) throw new IOException("Decoding stalled; please try a WAV file");
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputDone = true;
                }
            }
            float[] all = new float[(int) totalFrames];
            int pos = 0;
            for (float[] ch : chunks) {
                System.arraycopy(ch, 0, all, pos, ch.length);
                pos += ch.length;
            }
            if (all.length == 0) throw new IOException("That file produced no audio");
            return new WavIO.Audio(all, sampleRate, channels);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            IOException wrapped = new IOException("Could not decode that file (" + e.getMessage()
                    + "). WAV files always work.");
            wrapped.initCause(e);
            throw wrapped;
        } finally {
            try { extractor.release(); } catch (Exception ignored) {}
            if (decoder != null) {
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
            }
        }
    }
}
