package app.cleanvoice;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * CleanVoice: one screen, five numbered steps.
 * 1) try a bundled noisy sample, 2) pick files or record, 3) tap Clean,
 * 4) listen before/after, 5) save or share. Everything runs on-device.
 */
public final class MainActivity extends Activity {
    private static final int REQ_PICK = 1001;
    private static final int REQ_RECORD = 1002;

    private static final class Item {
        String label;
        String origInfo;
        float[] samples16k;
        float[] cleaned;
        File cleanedFile;
        AudioStats.Stats cleanedStats;
        double cleanSeconds;
        boolean usedAi;
    }

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private TextView modelStatus;
    private TextView sourceText;
    private TextView queueText;
    private TextView progressText;
    private TextView statsText;
    private TextView resultText;
    private ProgressBar progressBar;
    private WaveformView waveform;
    private Button btnClean;
    private Button btnPlayOrig;
    private Button btnPlayClean;
    private Button btnStopPlay;
    private Button btnSave;
    private Button btnShare;
    private Button btnRecord;
    private Switch switchAi;
    private Switch switchAutoLevel;

    private volatile OnnxDenoiser ai;
    private volatile String aiError;
    private double aiModelMb;

    private final List<Item> items = new ArrayList<>();
    private Item current;
    private MediaPlayer player;

    private AudioRecord recorder;
    private Thread recordThread;
    private volatile boolean recording;
    private ByteArrayOutputStream recordBytes;
    private long recordStartMs;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        modelStatus = findViewById(R.id.modelStatus);
        sourceText = findViewById(R.id.sourceText);
        queueText = findViewById(R.id.queueText);
        progressText = findViewById(R.id.progressText);
        statsText = findViewById(R.id.statsText);
        resultText = findViewById(R.id.resultText);
        progressBar = findViewById(R.id.progressBar);
        waveform = findViewById(R.id.waveform);
        btnClean = findViewById(R.id.btnClean);
        btnPlayOrig = findViewById(R.id.btnPlayOrig);
        btnPlayClean = findViewById(R.id.btnPlayClean);
        btnStopPlay = findViewById(R.id.btnStopPlay);
        btnSave = findViewById(R.id.btnSave);
        btnShare = findViewById(R.id.btnShare);
        btnRecord = findViewById(R.id.btnRecord);
        switchAi = findViewById(R.id.switchAi);
        switchAutoLevel = findViewById(R.id.switchAutoLevel);

        SharedPreferences prefs = getSharedPreferences("cleanvoice_prefs", MODE_PRIVATE);
        switchAi.setChecked(prefs.getBoolean("switch_ai", true));
        switchAutoLevel.setChecked(prefs.getBoolean("switch_auto_level", true));
        switchAi.setOnCheckedChangeListener((v, checked) -> {
            prefs.edit().putBoolean("switch_ai", checked).apply();
            refreshModeText();
        });
        switchAutoLevel.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean("switch_auto_level", checked).apply());

        findViewById(R.id.btnSampleVoices).setOnClickListener(v ->
                loadSample("sample_voices.wav", "Voices in a café (sample)"));
        findViewById(R.id.btnSampleTraffic).setOnClickListener(v ->
                loadSample("sample_traffic.wav", "Traffic and horns (sample)"));
        findViewById(R.id.btnPick).setOnClickListener(v -> pickAudio());
        btnRecord.setOnClickListener(v -> onRecordPressed());
        btnClean.setOnClickListener(v -> cleanAll());
        btnPlayOrig.setOnClickListener(v -> playOriginal());
        btnPlayClean.setOnClickListener(v -> playCleaned());
        btnStopPlay.setOnClickListener(v -> stopPlayback());
        btnSave.setOnClickListener(v -> saveCleaned());
        btnShare.setOnClickListener(v -> shareCleaned());

        refreshModeText();
        loadModelAsync();
    }

    // ------------------------------------------------------------------ model

    private void loadModelAsync() {
        bg.execute(() -> {
            try {
                byte[] model = readAsset("model_int8.onnx");
                aiModelMb = model.length / 1048576.0;
                float[][] meta;
                try (InputStream in = getAssets().open("dpdfnet_meta.bin")) {
                    meta = OnnxDenoiser.loadMeta(in);
                }
                ai = new OnnxDenoiser(model, meta[0], meta[1], meta[2]);
            } catch (Throwable e) {
                aiError = e.getClass().getSimpleName() + ": " + e.getMessage();
                ai = null;
            }
            main.post(this::refreshModeText);
        });
    }

    private void refreshModeText() {
        if (ai != null) {
            modelStatus.setText(String.format(Locale.US,
                    "AI model ready: Fast-DPDFNet INT8 (%.1f MB), offline.%s",
                    aiModelMb, switchAi.isChecked() ? "" : " Simple mode is ON."));
        } else if (aiError != null) {
            modelStatus.setText("AI model unavailable on this device (" + aiError
                    + "). Simple noise reduction will be used.");
        } else {
            modelStatus.setText("Loading AI model…");
        }
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = getAssets().open(name);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    // ------------------------------------------------------------------ picking & samples

    private void pickAudio() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (!uris.isEmpty()) loadUris(uris);
    }

    private void loadUris(List<Uri> uris) {
        setBusy(true);
        sourceText.setText("Reading " + uris.size() + " file(s)…");
        bg.execute(() -> {
            List<Item> loaded = new ArrayList<>();
            StringBuilder errors = new StringBuilder();
            for (Uri uri : uris) {
                try {
                    WavIO.Audio audio;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        audio = WavIO.read(in);
                    } catch (Exception wavFailure) {
                        audio = AudioDecoder.decode(this, uri);
                    }
                    Item item = new Item();
                    item.label = displayName(uri);
                    item.samples16k = Resample.to16k(audio.samples, audio.sampleRate);
                    item.origInfo = item.label + " · "
                            + AudioStats.fmtDuration(audio.samples.length / (double) audio.sampleRate)
                            + " · " + audio.sampleRate + " Hz"
                            + (audio.sampleRate != 16000 ? " → converted to 16 kHz" : "");
                    loaded.add(item);
                } catch (Exception e) {
                    errors.append(displayName(uri)).append(": ").append(e.getMessage()).append('\n');
                }
            }
            main.post(() -> {
                setBusy(false);
                if (!loaded.isEmpty()) {
                    items.clear();
                    items.addAll(loaded);
                    showItem(loaded.get(0));
                    if (errors.length() > 0) showError(errors.toString().trim());
                } else {
                    showError("Could not read that audio.\n" + errors.toString().trim());
                }
            });
        });
    }

    private void loadSample(String assetName, String displayName) {
        if (busy) return;
        setBusy(true);
        sourceText.setText("Loading sample…");
        bg.execute(() -> {
            try {
                byte[] bytes = readAsset(assetName);
                File dir = new File(getCacheDir(), "samples_play");
                dir.mkdirs();
                File file = new File(dir, assetName);
                try (OutputStream out = new FileOutputStream(file)) {
                    out.write(bytes);
                }
                WavIO.Audio audio;
                try (InputStream in = new FileInputStream(file)) {
                    audio = WavIO.read(in);
                }
                Item item = new Item();
                item.label = displayName;
                item.samples16k = Resample.to16k(audio.samples, audio.sampleRate);
                item.origInfo = displayName + " · "
                        + AudioStats.fmtDuration(audio.samples.length / (double) audio.sampleRate)
                        + " · " + audio.sampleRate + " Hz";
                main.post(() -> {
                    setBusy(false);
                    items.clear();
                    items.add(item);
                    showItem(item);
                });
            } catch (Exception e) {
                main.post(() -> {
                    setBusy(false);
                    showError("Sample failed to load: " + e.getMessage());
                });
            }
        });
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) {
            String seg = uri.getLastPathSegment();
            name = seg == null ? "audio file" : Uri.decode(seg);
        }
        int colon = name.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < name.length()) name = name.substring(colon + 1);
        return name;
    }

    // ------------------------------------------------------------------ recording

    private void onRecordPressed() {
        if (busy && !recording) return;
        if (recording) {
            stopRecording();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD);
            showError("Microphone permission is needed to record. Tap Record again after allowing it.");
            return;
        }
        startRecording();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording();
        }
    }

    private void startRecording() {
        int sr = 16000;
        int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            showError("Recording is not available on this device.");
            return;
        }
        recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2);
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, sr,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2);
        }
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            showError("Microphone could not be opened on this device.");
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
            return;
        }
        recordBytes = new ByteArrayOutputStream();
        recording = true;
        recordStartMs = System.currentTimeMillis();
        btnRecord.setText("Stop recording");
        sourceText.setText("Recording… speak now. Tap Stop when done.");
        recorder.startRecording();
        recordThread = new Thread(() -> {
            short[] buf = new short[1600];
            int errors = 0;
            while (recording) {
                int n = recorder.read(buf, 0, buf.length);
                if (n > 0) {
                    errors = 0;
                    synchronized (recordBytes) {
                        ByteBuffer bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN);
                        bb.asShortBuffer().put(buf, 0, n);
                        recordBytes.write(bb.array(), 0, n * 2);
                    }
                } else if (++errors > 100) {
                    recording = false;
                    main.post(() -> showError("No microphone signal arrived. "
                            + "Recording needs a real device microphone."));
                    break;
                }
            }
        }, "recorder");
        recordThread.start();
        scheduleRecordLabel();
    }

    private void scheduleRecordLabel() {
        main.postDelayed(() -> {
            if (!recording) return;
            long secs = (System.currentTimeMillis() - recordStartMs) / 1000;
            btnRecord.setText(String.format(Locale.US, "Stop recording (%d:%02d)", secs / 60, secs % 60));
            if (secs >= 600) {
                stopRecording();
                showError("Stopped at the 10-minute recording limit.");
                return;
            }
            scheduleRecordLabel();
        }, 500);
    }

    private void stopRecording() {
        recording = false;
        btnRecord.setText("Record voice");
        Thread thread = recordThread;
        recordThread = null;
        if (recorder != null) {
            try { recorder.stop(); } catch (Exception ignored) {}
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
        }
        if (thread != null) {
            try { thread.join(2000); } catch (InterruptedException ignored) {}
        }
        byte[] bytes;
        synchronized (recordBytes) {
            bytes = recordBytes.toByteArray();
        }
        if (bytes.length < 3200) {
            showError("Recording was too short or silent (" + bytes.length / 32000.0 + " s). Try again near the mic.");
            return;
        }
        float[] samples = new float[bytes.length / 2];
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < samples.length; i++) samples[i] = bb.getShort(i * 2) / 32768f;
        Item item = new Item();
        item.label = "Recording " + new java.text.SimpleDateFormat("HHmmss", Locale.US)
                .format(new java.util.Date());
        item.samples16k = samples;
        item.origInfo = item.label + " · " + AudioStats.fmtDuration(samples.length / 16000.0) + " · 16000 Hz";
        items.clear();
        items.add(item);
        showItem(item);
    }

    // ------------------------------------------------------------------ cleaning

    private void cleanAll() {
        if (busy || items.isEmpty()) return;
        setBusy(true);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        progressText.setText("Cleaning…");
        boolean useAi = switchAi.isChecked() && ai != null;
        Denoiser denoiser = useAi ? (Denoiser) ai : new DspDenoiser();
        boolean autoLevel = switchAutoLevel.isChecked();
        final int total = items.size();
        bg.execute(() -> {
            long tStart = System.currentTimeMillis();
            double totalAudioSec = 0;
            String failure = null;
            File outDir = new File(getCacheDir(), "cleaned");
            outDir.mkdirs();
            for (int idx = 0; idx < total; idx++) {
                Item item = items.get(idx);
                final int fi = idx;
                try {
                    long t0 = System.currentTimeMillis();
                    float[] cleaned = denoiser.enhance16k(item.samples16k, frac -> {
                        float overall = (fi + frac) / total;
                        main.post(() -> {
                            progressBar.setProgress(Math.round(overall * 100));
                            progressText.setText(String.format(Locale.US,
                                    "Cleaning %s… %d%%", item.label, Math.round(overall * 100)));
                        });
                    });
                    item.cleanSeconds = (System.currentTimeMillis() - t0) / 1000.0;
                    totalAudioSec += item.samples16k.length / 16000.0;
                    if (autoLevel) cleaned = autoLevel(cleaned);
                    item.cleaned = cleaned;
                    item.usedAi = useAi;
                    item.cleanedStats = AudioStats.compute(cleaned, 16000);
                    String base = "cleanvoice_" + sanitize(item.label) + "_" + (idx + 1) + ".wav";
                    File outFile = new File(outDir, base);
                    WavIO.write(outFile, cleaned, 16000);
                    item.cleanedFile = outFile;
                } catch (Exception e) {
                    failure = item.label + ": " + e.getMessage();
                    break;
                }
            }
            final String failText = failure;
            final double elapsed = (System.currentTimeMillis() - tStart) / 1000.0;
            final double audioSec = totalAudioSec;
            main.post(() -> {
                setBusy(false);
                progressBar.setVisibility(View.GONE);
                if (failText != null) {
                    showError("Cleaning stopped: " + failText);
                    return;
                }
                Item last = items.get(items.size() - 1);
                showItem(last);
                double speedup = elapsed > 0 ? audioSec / elapsed : 0;
                resultText.setText(String.format(Locale.US,
                        "Done: %d file(s) cleaned in %.1f s (%.1f× real-time) with %s. "
                                + "Press Play cleaned to compare.",
                        total, elapsed, speedup, last.usedAi
                                ? "the Fast-DPDFNet AI model" : "simple noise reduction"));
                btnSave.setText(total > 1 ? "Save all cleaned" : "Save cleaned");
                updateActionButtons();
                if (total > 1) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < items.size(); i++) {
                        Item it = items.get(i);
                        sb.append(i + 1).append(". ").append(it.label).append(" → ")
                                .append(it.cleanedFile == null ? "—" : it.cleanedFile.getName())
                                .append("  (noise floor ")
                                .append(it.cleanedStats == null ? "?" : String.format(Locale.US, "%.1f dB", it.cleanedStats.noiseFloorDb))
                                .append(")\n");
                    }
                    queueText.setText(sb.toString().trim());
                }
            });
        });
    }

    private static float[] autoLevel(float[] x) {
        float peak = 0;
        for (float v : x) peak = Math.max(peak, Math.abs(v));
        if (peak <= 0.01f) return x;
        float gain = 0.89f / peak;
        float[] out = new float[x.length];
        for (int i = 0; i < x.length; i++) out[i] = x[i] * gain;
        return out;
    }

    private static String sanitize(String s) {
        String base = s.replaceAll("\\.[^.]*$", "").replaceAll("[^A-Za-z0-9_-]+", "_");
        if (base.length() > 40) base = base.substring(0, 40);
        return base.isEmpty() ? "audio" : base;
    }

    // ------------------------------------------------------------------ display helpers

    private void showItem(Item item) {
        current = item;
        stopPlayback();
        sourceText.setText("Selected: " + item.origInfo);
        if (items.size() > 1) {
            StringBuilder sb = new StringBuilder("Queue (" + items.size() + " files — Clean processes all):\n");
            for (int i = 0; i < items.size(); i++) {
                sb.append(i + 1).append(". ").append(items.get(i).origInfo);
                if (items.get(i).cleanedFile != null) sb.append("  ✓ cleaned");
                sb.append('\n');
            }
            queueText.setText(sb.toString().trim());
        } else {
            queueText.setText("");
        }
        waveform.setData(item.samples16k, item.cleaned);
        AudioStats.Stats orig = AudioStats.compute(item.samples16k, 16000);
        if (item.cleaned != null && item.cleanedStats != null) {
            double delta = item.cleanedStats.noiseFloorDb - orig.noiseFloorDb;
            statsText.setText("ORIGINAL\n" + AudioStats.describe(orig)
                    + "\n\nCLEANED (" + item.cleanedStats.durationSec + " s)\n"
                    + AudioStats.describe(item.cleanedStats)
                    + String.format(Locale.US, "\nNoise floor change: %.1f dB %s",
                            delta, delta < -1 ? "(lower = cleaner)" : ""));
        } else {
            statsText.setText("ORIGINAL\n" + AudioStats.describe(orig));
        }
        updateActionButtons();
    }

    private void updateActionButtons() {
        boolean has = current != null;
        btnPlayOrig.setEnabled(has && !busy);
        boolean cleanedReady = has && current.cleanedFile != null;
        btnPlayClean.setEnabled(cleanedReady && !busy);
        btnSave.setEnabled(items.stream().anyMatch(i -> i.cleanedFile != null) && !busy);
        btnShare.setEnabled(cleanedReady && !busy);
        btnClean.setEnabled(has && !busy && !recording);
    }

    private void setBusy(boolean value) {
        busy = value;
        updateActionButtons();
        findViewById(R.id.btnPick).setEnabled(!value);
        findViewById(R.id.btnSampleVoices).setEnabled(!value);
        findViewById(R.id.btnSampleTraffic).setEnabled(!value);
        btnRecord.setEnabled(!value || recording);
        if (!value) btnClean.setEnabled(!items.isEmpty());
    }

    private void showError(String msg) {
        resultText.setText(msg);
        resultText.setTextColor(0xFFB3261E);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        main.postDelayed(() -> resultText.setTextColor(0xFF0B7A55), 6000);
    }

    // ------------------------------------------------------------------ playback

    private File originalPlayFile(Item item) throws IOException {
        File dir = new File(getCacheDir(), "original_play");
        dir.mkdirs();
        File file = new File(dir, "orig_" + sanitize(item.label) + ".wav");
        WavIO.write(file, item.samples16k, 16000);
        return file;
    }

    private void playOriginal() {
        if (current == null) return;
        bg.execute(() -> {
            try {
                File f = originalPlayFile(current);
                main.post(() -> playFile(f));
            } catch (Exception e) {
                main.post(() -> showError("Could not prepare playback: " + e.getMessage()));
            }
        });
    }

    private void playCleaned() {
        if (current != null && current.cleanedFile != null) playFile(current.cleanedFile);
    }

    private void playFile(File file) {
        stopPlayback();
        try {
            player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setOnCompletionListener(mp -> {
                btnStopPlay.setEnabled(false);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                showError("Playback failed (code " + what + ").");
                stopPlayback();
                return true;
            });
            player.prepare();
            player.start();
            btnStopPlay.setEnabled(true);
        } catch (Exception e) {
            showError("Playback failed: " + e.getMessage());
            stopPlayback();
        }
    }

    private void stopPlayback() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        btnStopPlay.setEnabled(false);
    }

    // ------------------------------------------------------------------ save & share

    private void saveCleaned() {
        List<Item> done = new ArrayList<>();
        for (Item item : items) {
            if (item.cleanedFile != null) done.add(item);
        }
        if (done.isEmpty()) return;
        setBusy(true);
        bg.execute(() -> {
            List<String> saved = new ArrayList<>();
            String failure = null;
            for (Item item : done) {
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Audio.Media.DISPLAY_NAME, item.cleanedFile.getName());
                        values.put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav");
                        values.put(MediaStore.Audio.Media.RELATIVE_PATH,
                                Environment.DIRECTORY_MUSIC + "/CleanVoice");
                        values.put(MediaStore.Audio.Media.IS_PENDING, 1);
                        Uri uri = getContentResolver().insert(
                                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
                        if (uri == null) throw new IOException("Media store refused the file");
                        try (OutputStream out = getContentResolver().openOutputStream(uri);
                             InputStream in = new FileInputStream(item.cleanedFile)) {
                            copy(in, out);
                        }
                        values.clear();
                        values.put(MediaStore.Audio.Media.IS_PENDING, 0);
                        getContentResolver().update(uri, values, null, null);
                        saved.add("Music/CleanVoice/" + item.cleanedFile.getName());
                    } else {
                        File dir = new File(getExternalFilesDir(null), "Music/CleanVoice");
                        dir.mkdirs();
                        File target = new File(dir, item.cleanedFile.getName());
                        try (InputStream in = new FileInputStream(item.cleanedFile);
                             OutputStream out = new FileOutputStream(target)) {
                            copy(in, out);
                        }
                        saved.add(target.getAbsolutePath());
                    }
                } catch (Exception e) {
                    failure = e.getMessage();
                    break;
                }
            }
            final String failText = failure;
            main.post(() -> {
                setBusy(false);
                if (failText != null) {
                    showError("Save stopped: " + failText);
                } else {
                    resultText.setTextColor(0xFF0B7A55);
                    resultText.setText("Saved to " + String.join(", ", saved));
                    Toast.makeText(this, "Saved cleaned audio", Toast.LENGTH_LONG).show();
                }
                updateActionButtons();
            });
        });
    }

    private void shareCleaned() {
        Item item = current;
        if (item == null || item.cleanedFile == null) {
            for (int i = items.size() - 1; i >= 0; i--) {
                if (items.get(i).cleanedFile != null) { item = items.get(i); break; }
            }
        }
        if (item == null || item.cleanedFile == null) return;
        Uri uri = LocalFileProvider.uriFor(getCacheDir(), "cleaned", item.cleanedFile.getName());
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("audio/wav");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.putExtra(Intent.EXTRA_TEXT, "CleanVoice cleaned audio");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "Share cleaned audio"));
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) out.write(buf, 0, n);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        recording = false;
        stopPlayback();
        bg.shutdownNow();
        if (ai != null) {
            try { ai.close(); } catch (Exception ignored) {}
            ai = null;
        }
        if (recorder != null) {
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
        }
    }
}
