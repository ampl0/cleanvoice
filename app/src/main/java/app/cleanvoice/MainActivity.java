package app.cleanvoice;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * CleanVoice — a small upright audio-cleaning studio in three screens.
 * Home: library of recordings (persistent) + pick/record + demo clips.
 * Editor: waveform, transport with seek, instant Original/Cleaned A/B,
 * analysis stats, clean/re-clean, save/share, delete.
 * Settings: AI model on/off, auto-level, about, clear library.
 * Everything runs on-device; there is no INTERNET permission.
 */
public final class MainActivity extends Activity {
    private static final int REQ_PICK = 1001;
    private static final int REQ_RECORD = 1002;
    private static final int REQ_NOTIF = 1003;
    private static final int PEAK_BINS = 128;
    private static final long LONG_FRAMES = 15L * 60 * 16000; // 15 min at 16 kHz
    private static final long SEGMENTED_FRAMES = 60L * 16000;  // 60 s

    private enum Screen { HOME, EDITOR, SETTINGS }

    private static final class Item {
        String id;
        String label;
        String info;
        long createdAt;
        File origFile;
        File cleanedFile;
        float[] peaks;
        String sampleAsset; // non-empty for demo clips
        // transient, loaded on demand
        float[] samples16k;
        float[] cleaned;
        AudioStats.Stats origStats;
        AudioStats.Stats cleanedStats;
        boolean usedAi;
        double cleanSeconds;

        boolean isCleaned() { return cleanedFile != null; }
    }

    // Process-wide worker: survives Activity recreation and, together with
    // CleanService's foreground state, keeps long jobs running in background.
    private static final ExecutorService BG = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    // screens
    private View screenHome;
    private View screenEditor;
    private View screenSettings;
    private Screen currentScreen = Screen.HOME;

    // home
    private TextView modelStatus;
    private TextView tvFilesCount;
    private TextView homeFooter;
    private View demoCard;
    private View emptyState;
    private LinearLayout filesContainer;
    private View btnPick;
    private View btnRecord;
    private TextView tvRecordLabel;
    private Button btnCleanAll;
    private View homeProgressWrap;
    private ProgressBar homeProgressBar;
    private TextView homeProgressText;

    // editor
    private TextView tvEditorTitle;
    private TextView tvEditorMeta;
    private WaveformView waveform;
    private SeekBar seekBar;
    private TextView tvTimeCurrent;
    private TextView tvTimeTotal;
    private ImageButton btnPlayPause;
    private Button btnABOriginal;
    private Button btnABCleaned;
    private View btnClean;
    private TextView tvCleanLabel;
    private View editorProgressWrap;
    private ProgressBar progressBar;
    private TextView progressText;
    private TextView statsText;
    private TextView statDelta;
    private TextView resultText;
    private View btnSave;
    private View btnShare;
    private ImageButton btnDelete;

    // settings
    private Switch switchAi;
    private Switch switchAutoLevel;

    private volatile OnnxDenoiser ai;
    private volatile String aiError;
    private double aiModelMb;

    private final List<Item> items = new ArrayList<>();
    private Item current;
    private boolean busy;
    private volatile boolean cancelRequested;
    private List<Item> pendingCleanTargets;
    private volatile long cleanStartMs;
    private volatile double cleanTotalSec;

    private MediaPlayer player;
    private boolean modeCleaned;
    private float pendingFraction;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (player != null && player.isPlaying()) {
                updateTransportUi();
                main.postDelayed(this, 250);
            }
        }
    };

    private AudioRecord recorder;
    private Thread recordThread;
    private volatile boolean recording;
    private ByteArrayOutputStream recordBytes;
    private long recordStartMs;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        screenHome = findViewById(R.id.screenHome);
        screenEditor = findViewById(R.id.screenEditor);
        screenSettings = findViewById(R.id.screenSettings);

        modelStatus = findViewById(R.id.modelStatus);
        tvFilesCount = findViewById(R.id.tvFilesCount);
        homeFooter = findViewById(R.id.homeFooter);
        demoCard = findViewById(R.id.demoCard);
        emptyState = findViewById(R.id.emptyState);
        filesContainer = findViewById(R.id.filesContainer);
        btnPick = findViewById(R.id.btnPick);
        btnRecord = findViewById(R.id.btnRecord);
        tvRecordLabel = findViewById(R.id.tvRecordLabel);
        btnCleanAll = findViewById(R.id.btnCleanAll);
        homeProgressWrap = findViewById(R.id.homeProgressWrap);
        homeProgressBar = findViewById(R.id.homeProgressBar);
        homeProgressText = findViewById(R.id.homeProgressText);

        tvEditorTitle = findViewById(R.id.tvEditorTitle);
        tvEditorMeta = findViewById(R.id.tvEditorMeta);
        waveform = findViewById(R.id.waveform);
        seekBar = findViewById(R.id.seekBar);
        tvTimeCurrent = findViewById(R.id.tvTimeCurrent);
        tvTimeTotal = findViewById(R.id.tvTimeTotal);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnABOriginal = findViewById(R.id.btnABOriginal);
        btnABCleaned = findViewById(R.id.btnABCleaned);
        btnClean = findViewById(R.id.btnClean);
        tvCleanLabel = findViewById(R.id.tvCleanLabel);
        editorProgressWrap = findViewById(R.id.editorProgressWrap);
        progressBar = findViewById(R.id.progressBar);
        progressText = findViewById(R.id.progressText);
        statsText = findViewById(R.id.statsText);
        statDelta = findViewById(R.id.statDelta);
        resultText = findViewById(R.id.resultText);
        btnSave = findViewById(R.id.btnSave);
        btnShare = findViewById(R.id.btnShare);
        btnDelete = findViewById(R.id.btnDelete);
        switchAi = findViewById(R.id.switchAi);
        switchAutoLevel = findViewById(R.id.switchAutoLevel);

        SharedPreferences prefs = getSharedPreferences("cleanvoice_prefs", MODE_PRIVATE);
        switchAi.setChecked(prefs.getBoolean("switch_ai", true));
        switchAutoLevel.setChecked(prefs.getBoolean("switch_auto_level", true));
        switchAi.setOnCheckedChangeListener((v, checked) -> {
            prefs.edit().putBoolean("switch_ai", checked).apply();
            refreshModeText();
            updateEditorButtons();
        });
        switchAutoLevel.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean("switch_auto_level", checked).apply());

        findViewById(R.id.btnSettings).setOnClickListener(v -> showScreen(Screen.SETTINGS));
        findViewById(R.id.btnBackSettings).setOnClickListener(v -> showScreen(Screen.HOME));
        findViewById(R.id.btnBackEditor).setOnClickListener(v -> goHome());
        findViewById(R.id.btnDelete).setOnClickListener(v -> confirmDeleteCurrent());
        findViewById(R.id.btnClearAll).setOnClickListener(v -> confirmClearAll());
        findViewById(R.id.btnSampleVoices).setOnClickListener(v ->
                loadSample("sample_voices.wav", "Voices in a café (demo)"));
        findViewById(R.id.btnSampleTraffic).setOnClickListener(v ->
                loadSample("sample_traffic.wav", "Traffic & horns (demo)"));
        btnPick.setOnClickListener(v -> pickAudio());
        btnRecord.setOnClickListener(v -> onRecordPressed());
        btnCleanAll.setOnClickListener(v -> {
            List<Item> pending = new ArrayList<>();
            for (Item item : items) if (!item.isCleaned()) pending.add(item);
            requestClean(pending);
        });
        btnClean.setOnClickListener(v -> {
            if (current != null) {
                List<Item> one = new ArrayList<>();
                one.add(current);
                requestClean(one);
            }
        });
        findViewById(R.id.btnCancelClean).setOnClickListener(v -> cancelRequested = true);
        findViewById(R.id.btnCancelHome).setOnClickListener(v -> cancelRequested = true);
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        btnABOriginal.setOnClickListener(v -> switchAB(false));
        btnABCleaned.setOnClickListener(v -> switchAB(true));
        btnSave.setOnClickListener(v -> saveCleaned(current));
        btnShare.setOnClickListener(v -> shareCleaned(current));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) seekToFraction(progress / 1000f);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        waveform.setOnSeekListener(this::seekToFraction);

        loadHistory();
        rebuildFileList();
        refreshModeText();
        loadModelAsync();
        showScreen(Screen.HOME);
        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** Imports shared/opened media: audio files as-is, video via its audio track. */
    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        List<Uri> uris = new ArrayList<>();
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = streamUri(intent);
            if (stream != null) uris.add(stream);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = streamUris(intent);
            if (list != null) {
                uris.addAll(list);
            } else {
                Uri stream = streamUri(intent);
                if (stream != null) uris.add(stream);
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            Uri data = intent.getData();
            if (data != null) uris.add(data);
        } else {
            return;
        }
        List<Uri> media = new ArrayList<>();
        for (Uri uri : uris) {
            String type = null;
            try {
                type = getContentResolver().getType(uri);
            } catch (Exception ignored) {
            }
            if (type == null || type.startsWith("audio/") || type.startsWith("video/")) {
                media.add(uri);
            }
        }
        if (!media.isEmpty()) {
            loadUris(media);
        } else if (!uris.isEmpty()) {
            showHomeMessage("That file type isn't supported — share an audio or video file.");
        }
    }

    @SuppressWarnings("deprecation")
    private Uri streamUri(Intent intent) {
        try {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private ArrayList<Uri> streamUris(Intent intent) {
        try {
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void onBackPressed() {
        if (currentScreen != Screen.HOME) {
            goHome();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        recording = false;
        releasePlayer();
        if (ai != null) {
            try { ai.close(); } catch (Exception ignored) {}
            ai = null;
        }
        if (recorder != null) {
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
        }
    }

    // ------------------------------------------------------------------ navigation

    private void showScreen(Screen screen) {
        currentScreen = screen;
        screenHome.setVisibility(screen == Screen.HOME ? View.VISIBLE : View.GONE);
        screenEditor.setVisibility(screen == Screen.EDITOR ? View.VISIBLE : View.GONE);
        screenSettings.setVisibility(screen == Screen.SETTINGS ? View.VISIBLE : View.GONE);
    }

    private void goHome() {
        releasePlayer();
        if (current != null) {
            current.samples16k = null;
            current.cleaned = null;
            current = null;
        }
        rebuildFileList();
        showScreen(Screen.HOME);
    }

    // ------------------------------------------------------------------ persistence

    private File filesDir(String sub) {
        File dir = new File(getFilesDir(), sub);
        dir.mkdirs();
        return dir;
    }

    private String relPath(File file) {
        String base = getFilesDir().getAbsolutePath();
        String path = file.getAbsolutePath();
        return path.startsWith(base) ? path.substring(base.length() + 1) : file.getName();
    }

    private void saveHistory() {
        try {
            JSONArray arr = new JSONArray();
            for (Item item : items) {
                JSONObject o = new JSONObject();
                o.put("id", item.id);
                o.put("label", item.label);
                o.put("info", item.info);
                o.put("created", item.createdAt);
                o.put("orig", relPath(item.origFile));
                o.put("cleaned", item.cleanedFile == null ? "" : relPath(item.cleanedFile));
                o.put("sample", item.sampleAsset == null ? "" : item.sampleAsset);
                o.put("peaks", peaksToCsv(item.peaks));
                arr.put(o);
            }
            getSharedPreferences("cleanvoice_prefs", MODE_PRIVATE)
                    .edit().putString("history_v2", arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private void loadHistory() {
        items.clear();
        String json = getSharedPreferences("cleanvoice_prefs", MODE_PRIVATE)
                .getString("history_v2", null);
        if (json == null) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Item item = new Item();
                item.id = o.optString("id", "item" + i);
                item.label = o.optString("label", "Recording");
                item.info = o.optString("info", "");
                item.createdAt = o.optLong("created", System.currentTimeMillis());
                item.sampleAsset = o.optString("sample", "");
                String origRel = o.optString("orig", "");
                String cleanRel = o.optString("cleaned", "");
                item.origFile = origRel.isEmpty() ? null : new File(getFilesDir(), origRel);
                item.cleanedFile = cleanRel.isEmpty() ? null : new File(getFilesDir(), cleanRel);
                if (item.origFile == null || !item.origFile.isFile()) continue;
                if (item.cleanedFile != null && !item.cleanedFile.isFile()) item.cleanedFile = null;
                item.peaks = peaksFromCsv(o.optString("peaks", ""));
                items.add(item);
            }
        } catch (Exception ignored) {
            items.clear();
        }
    }

    private static String peaksToCsv(float[] peaks) {
        if (peaks == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < peaks.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.US, "%.3f", peaks[i]));
        }
        return sb.toString();
    }

    private static float[] peaksFromCsv(String csv) {
        if (csv == null || csv.isEmpty()) return null;
        String[] parts = csv.split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { out[i] = Float.parseFloat(parts[i]); } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    private static float[] computePeaks(float[] x) {
        float[] peaks = new float[PEAK_BINS];
        if (x == null || x.length == 0) return peaks;
        float peak = 0;
        for (float v : x) peak = Math.max(peak, Math.abs(v));
        if (peak <= 0) return peaks;
        for (int b = 0; b < PEAK_BINS; b++) {
            int from = (int) ((double) b * x.length / PEAK_BINS);
            int to = Math.max(from + 1, (int) ((double) (b + 1) * x.length / PEAK_BINS));
            float m = 0;
            for (int i = from; i < to && i < x.length; i++) m = Math.max(m, Math.abs(x[i]));
            peaks[b] = m / peak;
        }
        return peaks;
    }

    private static String newId() {
        return System.currentTimeMillis() + "_" + (int) (Math.random() * 100000);
    }

    // ------------------------------------------------------------------ model

    private void loadModelAsync() {
        BG.execute(() -> {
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
            main.post(() -> {
                refreshModeText();
                updateEditorButtons();
                rebuildFileList();
            });
        });
    }

    private void refreshModeText() {
        if (ai != null) {
            String edition = aiModelMb > 5 ? "HQ (FP32)" : "INT8";
            modelStatus.setText(String.format(Locale.US,
                    "AI model ready · Fast-DPDFNet %s (%.1f MB) · works offline%s",
                    edition, aiModelMb, switchAi.isChecked() ? "" : " · simple reducer selected"));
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

    private boolean aiLoading() {
        return ai == null && aiError == null;
    }

    // ------------------------------------------------------------------ library UI

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private String dateLabel(long millis) {
        return new SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(new Date(millis));
    }

    private void rebuildFileList() {
        filesContainer.removeAllViews();
        boolean empty = items.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        demoCard.setVisibility(empty && !busy ? View.VISIBLE : View.GONE);
        tvFilesCount.setText(empty ? "" : "(" + items.size() + ")");
        int pending = 0;
        for (Item item : items) if (!item.isCleaned()) pending++;
        btnCleanAll.setVisibility(pending > 0 && !busy ? View.VISIBLE : View.GONE);
        if (pending > 0) {
            btnCleanAll.setText(pending == 1 ? "Clean pending file" : "Clean " + pending + " pending files");
        }
        for (final Item item : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackgroundResource(R.drawable.bg_card);
            row.setElevation(dp(1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(10);
            row.setLayoutParams(lp);
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription(item.label);

            WaveformView thumb = new WaveformView(this);
            thumb.setLayoutParams(new LinearLayout.LayoutParams(dp(96), dp(44)));
            if (item.peaks != null) thumb.setPeaks(item.peaks);
            row.addView(thumb);

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textLp.leftMargin = dp(12);
            textCol.setLayoutParams(textLp);

            TextView name = new TextView(this);
            name.setText(item.label);
            name.setTextColor(getColor(R.color.ink));
            name.setTextSize(16);
            name.getPaint().setFakeBoldText(true);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            textCol.addView(name);

            TextView meta = new TextView(this);
            String dur = item.origStats != null
                    ? AudioStats.fmtDuration(item.origStats.durationSec)
                    : "";
            meta.setText(dateLabel(item.createdAt)
                    + (dur.isEmpty() ? "" : " · " + dur)
                    + (item.sampleAsset != null && !item.sampleAsset.isEmpty() ? " · Demo" : ""));
            meta.setTextColor(getColor(R.color.muted));
            meta.setTextSize(13);
            textCol.addView(meta);
            row.addView(textCol);

            TextView chip = new TextView(this);
            chip.setBackgroundResource(R.drawable.bg_chip);
            chip.setPadding(dp(10), dp(5), dp(10), dp(5));
            chip.setTextSize(11);
            chip.getPaint().setFakeBoldText(true);
            if (item.isCleaned()) {
                chip.setText("CLEANED");
                chip.setTextColor(getColor(R.color.accent_dark));
            } else {
                chip.setText("TO CLEAN");
                chip.setTextColor(getColor(R.color.muted));
            }
            row.addView(chip);

            row.setOnClickListener(v -> openEditor(item));
            filesContainer.addView(row);
        }
    }

    private void showHomeMessage(String msg) {
        modelStatus.setText(msg);
        main.postDelayed(this::refreshModeText, 6000);
    }

    // ------------------------------------------------------------------ importing

    private File writeOriginalFile(Item item, float[] samples16k) throws IOException {
        File file = new File(filesDir(item.sampleAsset != null && !item.sampleAsset.isEmpty()
                ? "samples" : "originals"), item.id + ".wav");
        WavIO.write(file, samples16k, 16000);
        return file;
    }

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
        showHomeMessage("Reading " + uris.size() + " file(s)…");
        BG.execute(() -> {
            List<Item> loaded = new ArrayList<>();
            StringBuilder errors = new StringBuilder();
            for (Uri uri : uris) {
                long srcSize = sizeOf(uri);
                if (srcSize > 300L * 1024 * 1024) {
                    errors.append(displayName(uri))
                            .append(": file is too large (max 300 MB) — please trim or split it\n");
                    continue;
                }
                try {
                    WavIO.Audio audio;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        audio = WavIO.read(in);
                    } catch (Exception wavFailure) {
                        audio = AudioDecoder.decode(this, uri);
                    }
                    if (audio.sampleRate <= 0
                            || audio.samples.length / (double) audio.sampleRate > 1800) {
                        errors.append(displayName(uri))
                                .append(": longer than 30 minutes — please trim or split the file\n");
                        continue;
                    }
                    float[] samples = Resample.to16k(audio.samples, audio.sampleRate);
                    String label = displayName(uri);
                    Item item = new Item();
                    item.label = label;
                    item.info = label + " · "
                            + AudioStats.fmtDuration(audio.samples.length / (double) audio.sampleRate)
                            + " · " + audio.sampleRate + " Hz"
                            + (audio.sampleRate != 16000 ? " → converted to 16 kHz" : "");
                    item.id = newId();
                    item.createdAt = System.currentTimeMillis();
                    item.sampleAsset = "";
                    item.origFile = writeOriginalFile(item, samples);
                    // Drop the decoded audio: with many/large files queued,
                    // keeping every float[] resident would risk OOM. It is
                    // re-read from origFile on demand (loadAudioSync).
                    item.samples16k = null;
                    item.origStats = AudioStats.compute(samples, 16000);
                    item.peaks = computePeaks(samples);
                    loaded.add(item);
                } catch (Exception e) {
                    errors.append(displayName(uri)).append(": ").append(e.getMessage()).append('\n');
                }
            }
            main.post(() -> {
                setBusy(false);
                if (!loaded.isEmpty()) {
                    items.addAll(0, loaded);
                    saveHistory();
                    rebuildFileList();
                    if (errors.length() > 0) showHomeMessage(errors.toString().trim());
                    if (loaded.size() == 1) openEditor(loaded.get(0));
                    else Toast.makeText(this, loaded.size() + " files added to your library",
                            Toast.LENGTH_LONG).show();
                } else {
                    showHomeMessage("Could not read that audio.\n" + errors.toString().trim());
                }
            });
        });
    }

    private void loadSample(String assetName, String label) {
        if (busy) return;
        for (Item item : items) {
            if (assetName.equals(item.sampleAsset)) {
                openEditor(item);
                return;
            }
        }
        setBusy(true);
        showHomeMessage("Loading demo clip…");
        BG.execute(() -> {
            try {
                byte[] bytes = readAsset(assetName);
                File dir = filesDir("samples");
                File file = new File(dir, assetName);
                try (OutputStream out = new FileOutputStream(file)) {
                    out.write(bytes);
                }
                WavIO.Audio audio;
                try (InputStream in = new FileInputStream(file)) {
                    audio = WavIO.read(in);
                }
                float[] samples = Resample.to16k(audio.samples, audio.sampleRate);
                Item item = new Item();
                item.id = newId();
                item.label = label;
                item.info = label + " · "
                        + AudioStats.fmtDuration(audio.samples.length / (double) audio.sampleRate)
                        + " · " + audio.sampleRate + " Hz";
                item.createdAt = System.currentTimeMillis();
                item.sampleAsset = assetName;
                item.origFile = file;
                item.samples16k = samples;
                item.origStats = AudioStats.compute(samples, 16000);
                item.peaks = computePeaks(samples);
                main.post(() -> {
                    setBusy(false);
                    items.add(0, item);
                    saveHistory();
                    rebuildFileList();
                    openEditor(item);
                });
            } catch (Exception e) {
                main.post(() -> {
                    setBusy(false);
                    showHomeMessage("Demo clip failed to load: " + e.getMessage());
                });
            }
        });
    }

    private long sizeOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {
        }
        return -1;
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
            showHomeMessage("Microphone permission is needed to record. Tap Record again after allowing it.");
            return;
        }
        startRecording();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF) {
            getSharedPreferences("cleanvoice_prefs", MODE_PRIVATE)
                    .edit().putBoolean("notif_asked", true).apply();
            if (pendingCleanTargets != null) {
                List<Item> pending = pendingCleanTargets;
                pendingCleanTargets = null;
                cleanTargets(pending);
            }
            return;
        }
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
            showHomeMessage("Recording is not available on this device.");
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
            showHomeMessage("Microphone could not be opened on this device.");
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
            return;
        }
        recordBytes = new ByteArrayOutputStream();
        recording = true;
        recordStartMs = System.currentTimeMillis();
        tvRecordLabel.setText("Stop recording");
        showHomeMessage("Recording… speak now. Tap Stop when done.");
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
                    main.post(() -> showHomeMessage("No microphone signal arrived. "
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
            tvRecordLabel.setText(String.format(Locale.US, "Stop recording (%d:%02d)", secs / 60, secs % 60));
            if (secs >= 600) {
                stopRecording();
                showHomeMessage("Stopped at the 10-minute recording limit.");
                return;
            }
            scheduleRecordLabel();
        }, 500);
    }

    private void stopRecording() {
        recording = false;
        tvRecordLabel.setText("Record voice");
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
            showHomeMessage("Recording was too short or silent (" + bytes.length / 32000.0 + " s). Try again near the mic.");
            return;
        }
        float[] samples = new float[bytes.length / 2];
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < samples.length; i++) samples[i] = bb.getShort(i * 2) / 32768f;
        setBusy(true);
        BG.execute(() -> {
            try {
                Item item = new Item();
                item.id = newId();
                item.createdAt = System.currentTimeMillis();
                item.label = "Recording " + new SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
                        .format(new Date(item.createdAt));
                item.info = item.label + " · " + AudioStats.fmtDuration(samples.length / 16000.0) + " · 16000 Hz";
                item.sampleAsset = "";
                item.origFile = writeOriginalFile(item, samples);
                item.samples16k = samples;
                item.origStats = AudioStats.compute(samples, 16000);
                item.peaks = computePeaks(samples);
                main.post(() -> {
                    setBusy(false);
                    items.add(0, item);
                    saveHistory();
                    rebuildFileList();
                    openEditor(item);
                });
            } catch (Exception e) {
                main.post(() -> {
                    setBusy(false);
                    showHomeMessage("Could not save the recording: " + e.getMessage());
                });
            }
        });
    }

    // ------------------------------------------------------------------ editor

    private void openEditor(Item item) {
        if (current != null && current != item) {
            current.samples16k = null;
            current.cleaned = null;
        }
        current = item;
        modeCleaned = item.isCleaned();
        pendingFraction = 0f;
        releasePlayer();
        showScreen(Screen.EDITOR);
        tvEditorTitle.setText(item.label);
        tvEditorMeta.setText(item.info + " · " + dateLabel(item.createdAt));
        waveform.clear();
        statsText.setText("Loading audio…");
        statDelta.setVisibility(View.GONE);
        resultText.setText("");
        updateABButtons();
        updateEditorButtons();
        BG.execute(() -> {
            try {
                loadAudioSync(item);
                main.post(() -> {
                    if (current == item) populateEditor(item);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (current == item) showEditorError("Could not load this audio: " + e.getMessage());
                });
            }
        });
    }

    private void populateEditor(Item item) {
        if (item.samples16k != null) {
            waveform.setData(item.samples16k, item.cleaned);
        } else if (item.peaks != null) {
            waveform.setPeaks(item.peaks);
        } else {
            waveform.clear();
        }
        waveform.setProgress(0f);
        seekBar.setProgress(0);
        double dur = item.origStats != null ? item.origStats.durationSec
                : (item.samples16k != null ? item.samples16k.length / 16000.0 : 0);
        tvTimeCurrent.setText("0:00");
        tvTimeTotal.setText(formatTimeMs((long) (dur * 1000)));
        if (item.origStats != null) {
            if (item.cleanedStats != null) {
                double delta = item.cleanedStats.noiseFloorDb - item.origStats.noiseFloorDb;
                statsText.setText("ORIGINAL\n" + AudioStats.describe(item.origStats)
                        + "\n\nCLEANED\n" + AudioStats.describe(item.cleanedStats));
                statDelta.setText(String.format(Locale.US,
                        "Noise floor %.1f dB %s", delta,
                        delta < -1 ? "· cleaner" : "· no change"));
                statDelta.setVisibility(View.VISIBLE);
            } else {
                statsText.setText("ORIGINAL\n" + AudioStats.describe(item.origStats)
                        + "\n\nCLEANED\nNot cleaned yet — tap Clean noise below.");
                statDelta.setVisibility(View.GONE);
            }
        }
        updateABButtons();
        updateEditorButtons();
    }

    private void loadAudioSync(Item item) throws Exception {
        if (item.samples16k == null && frameCountOf(item) > LONG_FRAMES) {
            // Very long file: stats by streaming windows, waveform from
            // stored peaks — never decode the whole recording into memory.
            try (WavIO.WavReader r = new WavIO.WavReader(item.origFile)) {
                item.origStats = AudioStats.computeStreaming(r);
            }
            if (item.isCleaned()) {
                try (WavIO.WavReader r = new WavIO.WavReader(item.cleanedFile)) {
                    item.cleanedStats = AudioStats.computeStreaming(r);
                }
            }
            return;
        }
        if (item.samples16k == null) {
            WavIO.Audio audio;
            try (InputStream in = new FileInputStream(item.origFile)) {
                audio = WavIO.read(in);
            }
            item.samples16k = Resample.to16k(audio.samples, audio.sampleRate);
            item.origStats = AudioStats.compute(item.samples16k, 16000);
            if (item.peaks == null) item.peaks = computePeaks(item.samples16k);
        }
        if (item.isCleaned() && item.cleaned == null) {
            WavIO.Audio audio;
            try (InputStream in = new FileInputStream(item.cleanedFile)) {
                audio = WavIO.read(in);
            }
            item.cleaned = Resample.to16k(audio.samples, audio.sampleRate);
            item.cleanedStats = AudioStats.compute(item.cleaned, 16000);
        }
    }

    private void showEditorError(String msg) {
        resultText.setTextColor(getColor(R.color.danger));
        resultText.setText(msg);
        main.postDelayed(() -> {
            resultText.setTextColor(getColor(R.color.accent_dark));
            if (currentScreen == Screen.EDITOR) resultText.setText("");
        }, 7000);
    }

    private void updateEditorButtons() {
        if (current == null) return;
        boolean loaded = current.samples16k != null || current.origStats != null;
        boolean canClean = !busy && loaded && !aiLoading();
        btnClean.setEnabled(canClean);
        btnClean.setAlpha(canClean ? 1f : 0.55f);
        if (busy) {
            tvCleanLabel.setText("Cleaning…");
        } else if (aiLoading() && switchAi.isChecked()) {
            tvCleanLabel.setText("Loading AI model…");
        } else if (current.isCleaned()) {
            tvCleanLabel.setText("Cleaned · tap to clean again");
        } else {
            tvCleanLabel.setText("Clean noise");
        }
        btnSave.setEnabled(!busy && current.isCleaned());
        btnShare.setEnabled(!busy && current.isCleaned());
        btnDelete.setEnabled(!busy);
        btnABOriginal.setEnabled(!busy);
        btnABCleaned.setEnabled(!busy && current.isCleaned());
    }

    private void updateABButtons() {
        boolean origSel = !modeCleaned;
        btnABOriginal.setBackgroundResource(origSel ? R.drawable.bg_white_pill : android.R.color.transparent);
        btnABCleaned.setBackgroundResource(modeCleaned ? R.drawable.bg_white_pill : android.R.color.transparent);
        btnABOriginal.getPaint().setFakeBoldText(origSel);
        btnABCleaned.getPaint().setFakeBoldText(modeCleaned);
    }

    // ------------------------------------------------------------------ cleaning

    private void requestClean(List<Item> targets) {
        if (busy || targets == null || targets.isEmpty()) return;
        SharedPreferences prefs = getSharedPreferences("cleanvoice_prefs", MODE_PRIVATE);
        boolean needAsk = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("notif_asked", false);
        if (needAsk) {
            pendingCleanTargets = new ArrayList<>(targets);
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            showHomeMessage("Allow notifications to track long cleaning jobs in the background.");
            return;
        }
        cleanTargets(targets);
    }

    private long frameCountOf(Item item) {
        if (item == null) return 0;
        if (item.samples16k != null) return item.samples16k.length;
        if (item.origFile == null) return 0;
        try {
            return SegmentedCleaner.framesOf(item.origFile);
        } catch (Exception e) {
            return 0;
        }
    }

    private double durationSecOf(Item item) {
        long frames = frameCountOf(item);
        if (frames > 0) return frames / 16000.0;
        return item != null && item.origStats != null ? item.origStats.durationSec : 0;
    }

    private void reportProgress(String label, float overall) {
        overall = Math.max(0f, Math.min(1f, overall));
        int pct = Math.round(overall * 100);
        double elapsed = (System.currentTimeMillis() - cleanStartMs) / 1000.0;
        double audioDone = overall * cleanTotalSec;
        String speedEta = "";
        if (elapsed > 0.3 && audioDone > 0.2) {
            double speedup = audioDone / elapsed;
            double eta = (overall > 0.02 && overall < 1) ? elapsed * (1 - overall) / overall : 0;
            speedEta = String.format(Locale.US, " · %.1f× RT · ~%s left", speedup, fmtEta(eta));
        }
        String text = String.format(Locale.US, "Cleaning %s… %d%%%s", label, pct, speedEta);
        setCleanProgress(overall, text);
        CleanService.progress(text, pct);
    }

    private static String fmtEta(double sec) {
        long s = Math.round(sec);
        if (s < 60) return s + "s";
        return (s / 60) + "m" + String.format(Locale.US, "%02ds", s % 60);
    }

    private void cleanTargets(List<Item> targets) {
        if (busy || targets == null || targets.isEmpty()) return;
        cancelRequested = false;
        setBusy(true);
        homeProgressWrap.setVisibility(View.VISIBLE);
        editorProgressWrap.setVisibility(View.VISIBLE);
        homeProgressBar.setProgress(0);
        progressBar.setProgress(0);
        btnCleanAll.setVisibility(View.GONE);
        final List<Item> work = new ArrayList<>(targets);
        final boolean useAi = switchAi.isChecked() && ai != null;
        final Denoiser denoiser = useAi ? (Denoiser) ai : new DspDenoiser();
        final boolean autoLevel = switchAutoLevel.isChecked();
        CleanService.start(getApplicationContext());
        cleanStartMs = System.currentTimeMillis();
        cleanTotalSec = 0;
        for (Item t : work) cleanTotalSec += durationSecOf(t);
        if (cleanTotalSec <= 0) cleanTotalSec = work.size();
        BG.execute(() -> {
            long tStart = System.currentTimeMillis();
            double totalAudioSec = 0;
            String failure = null;
            boolean cancelled = false;
            for (int idx = 0; idx < work.size(); idx++) {
                final Item item = work.get(idx);
                final int fi = idx;
                try {
                    if (cancelRequested) throw new SegmentedCleaner.Cancelled();
                    long frames = frameCountOf(item);
                    long t0 = System.currentTimeMillis();
                    if (frames > SEGMENTED_FRAMES) {
                        // Long file: streamed segment-by-segment, never fully in memory.
                        File outFile = new File(filesDir("cleaned"), item.id + "_cleaned.wav");
                        SegmentedCleaner.clean(item.origFile, outFile, denoiser, autoLevel, frac -> {
                            if (cancelRequested) throw new SegmentedCleaner.Cancelled();
                            final float overall = (fi + frac) / work.size();
                            main.post(() -> reportProgress(item.label, overall));
                        });
                        item.cleanSeconds = (System.currentTimeMillis() - t0) / 1000.0;
                        totalAudioSec += frames / 16000.0;
                        item.cleaned = null;
                        item.usedAi = useAi;
                        try (WavIO.WavReader r = new WavIO.WavReader(outFile)) {
                            item.cleanedStats = AudioStats.computeStreaming(r);
                        }
                        item.cleanedFile = outFile;
                        if (item.origStats == null) {
                            try (WavIO.WavReader r = new WavIO.WavReader(item.origFile)) {
                                item.origStats = AudioStats.computeStreaming(r);
                            }
                        }
                        if (item.samples16k != null) {
                            // Editor already has the original in memory: decode
                            // the cleaned result too so its waveform overlays.
                            WavIO.Audio cleanedAudio;
                            try (InputStream in = new FileInputStream(outFile)) {
                                cleanedAudio = WavIO.read(in);
                            }
                            item.cleaned = Resample.to16k(cleanedAudio.samples, cleanedAudio.sampleRate);
                        }
                    } else {
                        loadAudioSync(item);
                        float[] cleaned = denoiser.enhance16k(item.samples16k, frac -> {
                            if (cancelRequested) throw new SegmentedCleaner.Cancelled();
                            float overall = (fi + frac) / work.size();
                            main.post(() -> reportProgress(item.label, overall));
                        });
                        item.cleanSeconds = (System.currentTimeMillis() - t0) / 1000.0;
                        totalAudioSec += item.samples16k.length / 16000.0;
                        if (autoLevel) cleaned = autoLevel(cleaned);
                        item.cleaned = cleaned;
                        item.usedAi = useAi;
                        item.cleanedStats = AudioStats.compute(cleaned, 16000);
                        File outFile = new File(filesDir("cleaned"), item.id + "_cleaned.wav");
                        WavIO.write(outFile, cleaned, 16000);
                        item.cleanedFile = outFile;
                    }
                    if (item.peaks == null && item.samples16k != null) {
                        item.peaks = computePeaks(item.samples16k);
                    }
                } catch (SegmentedCleaner.Cancelled c) {
                    cancelled = true;
                    break;
                } catch (Exception e) {
                    failure = item.label + ": " + e.getMessage();
                    break;
                }
            }
            final String failText = failure;
            final boolean wasCancelled = cancelled;
            final double elapsed = (System.currentTimeMillis() - tStart) / 1000.0;
            final double audioSec = totalAudioSec;
            final double speedupFinal = elapsed > 0 ? audioSec / elapsed : 0;
            if (wasCancelled) {
                CleanService.finished(getApplicationContext(), "Cleaning cancelled",
                        "No files were changed. Tap to reopen CleanVoice.", true);
            } else if (failText != null) {
                CleanService.finished(getApplicationContext(), "Cleaning stopped", failText, true);
            } else {
                CleanService.finished(getApplicationContext(),
                        "Done — " + work.size() + (work.size() == 1 ? " file" : " files") + " cleaned",
                        String.format(Locale.US, "Finished in %.1f s (%.1f× real-time). Tap to listen.",
                                elapsed, speedupFinal),
                        false);
            }
            main.post(() -> {
                setBusy(false);
                homeProgressWrap.setVisibility(View.GONE);
                editorProgressWrap.setVisibility(View.GONE);
                saveHistory();
                rebuildFileList();
                if (current != null && work.contains(current)) {
                    populateEditor(current);
                    double speedup = elapsed > 0 ? audioSec / elapsed : 0;
                    if (wasCancelled) {
                        resultText.setTextColor(getColor(R.color.danger));
                        resultText.setText("Cleaning cancelled — the file is unchanged.");
                        main.postDelayed(() -> resultText.setTextColor(getColor(R.color.accent_dark)), 4000);
                    } else if (failText != null) {
                        showEditorError("Cleaning stopped: " + failText);
                    } else {
                        resultText.setText(String.format(Locale.US,
                                "Done in %.1f s (%.1f× real-time) with %s. "
                                        + "Switch to Cleaned to hear the result.",
                                elapsed, speedup, current.usedAi
                                        ? "the Fast-DPDFNet AI model" : "the simple reducer"));
                    }
                } else if (wasCancelled) {
                    showHomeMessage("Cleaning cancelled.");
                } else if (failText != null) {
                    showHomeMessage("Cleaning stopped: " + failText);
                } else if (!work.isEmpty()) {
                    double speedup = elapsed > 0 ? audioSec / elapsed : 0;
                    showHomeMessage(String.format(Locale.US,
                            "Done: %d file(s) cleaned in %.1f s (%.1f× real-time). Tap a file to listen.",
                            work.size(), elapsed, speedup));
                }
                updateEditorButtons();
            });
        });
    }

    private void setCleanProgress(float overall, String text) {
        int pct = Math.round(overall * 100);
        homeProgressBar.setProgress(pct);
        homeProgressText.setText(text);
        progressBar.setProgress(pct);
        progressText.setText(text);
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

    // ------------------------------------------------------------------ playback

    private File currentSourceFile() {
        if (current == null) return null;
        if (modeCleaned && current.cleanedFile != null) return current.cleanedFile;
        return current.origFile;
    }

    private void togglePlayPause() {
        if (current == null || busy) return;
        if (player == null) {
            startPlayer(currentSourceFile(), Math.round(pendingFraction * durationMs()), true);
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            main.removeCallbacks(ticker);
            btnPlayPause.setImageResource(R.drawable.ic_play);
            btnPlayPause.setContentDescription("Play");
        } else {
            player.start();
            btnPlayPause.setImageResource(R.drawable.ic_pause);
            btnPlayPause.setContentDescription("Pause");
            main.post(ticker);
        }
    }

    private void startPlayer(File file, int positionMs, boolean autoplay) {
        releasePlayer();
        if (file == null || !file.isFile()) {
            showEditorError("Audio file not found for playback.");
            return;
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setOnCompletionListener(mp -> {
                btnPlayPause.setImageResource(R.drawable.ic_play);
                btnPlayPause.setContentDescription("Play");
                pendingFraction = 0f;
                seekBar.setProgress(0);
                waveform.setProgress(0f);
                tvTimeCurrent.setText("0:00");
            });
            player.setOnErrorListener((mp, what, extra) -> {
                showEditorError("Playback failed (code " + what + ").");
                releasePlayer();
                return true;
            });
            player.prepare();
            if (positionMs > 0 && positionMs < player.getDuration()) player.seekTo(positionMs);
            if (autoplay) player.start();
            btnPlayPause.setImageResource(autoplay ? R.drawable.ic_pause : R.drawable.ic_play);
            btnPlayPause.setContentDescription(autoplay ? "Pause" : "Play");
            updateTransportUi();
            if (autoplay) main.post(ticker);
        } catch (Exception e) {
            showEditorError("Playback failed: " + e.getMessage());
            releasePlayer();
        }
    }

    private void releasePlayer() {
        main.removeCallbacks(ticker);
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        btnPlayPause.setImageResource(R.drawable.ic_play);
        btnPlayPause.setContentDescription("Play");
    }

    private int durationMs() {
        if (player != null) return Math.max(0, player.getDuration());
        if (current != null && current.samples16k != null) {
            return (int) (current.samples16k.length * 1000L / 16000);
        }
        if (current != null && current.origStats != null) {
            return (int) (current.origStats.durationSec * 1000);
        }
        return 0;
    }

    private void updateTransportUi() {
        if (player == null) return;
        int dur = Math.max(1, player.getDuration());
        int pos = player.getCurrentPosition();
        float frac = (float) pos / dur;
        pendingFraction = frac;
        seekBar.setProgress(Math.round(frac * 1000));
        tvTimeCurrent.setText(formatTimeMs(pos));
        tvTimeTotal.setText(formatTimeMs(dur));
        waveform.setProgress(frac);
    }

    private void seekToFraction(float fraction) {
        fraction = Math.max(0f, Math.min(1f, fraction));
        pendingFraction = fraction;
        waveform.setProgress(fraction);
        int dur = durationMs();
        seekBar.setProgress(Math.round(fraction * 1000));
        tvTimeCurrent.setText(formatTimeMs(Math.round(fraction * dur)));
        if (player != null && dur > 0) {
            player.seekTo(Math.round(fraction * dur));
        }
    }

    private void switchAB(boolean cleaned) {
        if (current == null) return;
        if (cleaned && !current.isCleaned()) return;
        modeCleaned = cleaned;
        updateABButtons();
        if (player != null) {
            int pos = player.getCurrentPosition();
            boolean wasPlaying = player.isPlaying();
            startPlayer(currentSourceFile(), pos, wasPlaying);
        } else {
            updateTransportUiFromPending();
        }
    }

    private void updateTransportUiFromPending() {
        int dur = durationMs();
        seekBar.setProgress(Math.round(pendingFraction * 1000));
        tvTimeCurrent.setText(formatTimeMs(Math.round(pendingFraction * dur)));
        waveform.setProgress(pendingFraction);
    }

    private static String formatTimeMs(long ms) {
        long secs = ms / 1000;
        return String.format(Locale.US, "%d:%02d", secs / 60, secs % 60);
    }

    // ------------------------------------------------------------------ delete / clear

    private void confirmDeleteCurrent() {
        if (current == null || busy) return;
        final Item victim = current;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Delete this recording?")
                .setMessage(victim.label + "\n\nThis deletes the original and cleaned files on this device.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> deleteItem(victim))
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getColor(R.color.danger));
    }

    private void deleteItem(Item item) {
        releasePlayer();
        deleteQuietly(item.origFile);
        deleteQuietly(item.cleanedFile);
        items.remove(item);
        if (current == item) current = null;
        saveHistory();
        rebuildFileList();
        showScreen(Screen.HOME);
        Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show();
    }

    private void confirmClearAll() {
        if (busy || items.isEmpty()) return;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Delete all files?")
                .setMessage("This permanently deletes every recording and cleaned file in your library.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete all", (d, w) -> {
                    for (Item item : new ArrayList<>(items)) {
                        deleteQuietly(item.origFile);
                        deleteQuietly(item.cleanedFile);
                    }
                    items.clear();
                    current = null;
                    saveHistory();
                    rebuildFileList();
                    Toast.makeText(this, "Library cleared", Toast.LENGTH_LONG).show();
                })
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getColor(R.color.danger));
    }

    private static void deleteQuietly(File file) {
        if (file != null) {
            try { file.delete(); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------------ save & share

    private void saveCleaned(Item item) {
        if (item == null || item.cleanedFile == null || busy) return;
        setBusy(true);
        BG.execute(() -> {
            String message;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Audio.Media.DISPLAY_NAME,
                            sanitize(item.label) + " [CleanVoice].wav");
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
                    message = "Saved to Music/CleanVoice";
                } else {
                    File dir = new File(getExternalFilesDir(null), "Music/CleanVoice");
                    dir.mkdirs();
                    File target = new File(dir, sanitize(item.label) + " [CleanVoice].wav");
                    try (InputStream in = new FileInputStream(item.cleanedFile);
                         OutputStream out = new FileOutputStream(target)) {
                        copy(in, out);
                    }
                    message = "Saved to " + target.getAbsolutePath();
                }
            } catch (Exception e) {
                message = "Save failed: " + e.getMessage();
            }
            final String msg = message;
            main.post(() -> {
                setBusy(false);
                resultText.setText(msg);
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                updateEditorButtons();
            });
        });
    }

    private void shareCleaned(Item item) {
        if (item == null || item.cleanedFile == null) return;
        String subdir = parentName(item.cleanedFile.getParentFile());
        Uri uri = LocalFileProvider.uriFor(getFilesDir(), subdir, item.cleanedFile.getName());
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("audio/wav");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.putExtra(Intent.EXTRA_TEXT, "CleanVoice cleaned audio");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "Share cleaned audio"));
    }

    private String parentName(File dir) {
        if (dir == null) return "cleaned";
        String name = dir.getName();
        if (name.equals("cleaned") || name.equals("originals")
                || name.equals("samples") || name.equals("samples_play")
                || name.equals("original_play")) {
            return name;
        }
        return "cleaned";
    }

    private static String sanitize(String s) {
        String base = s.replaceAll("\\.[^.]*$", "").replaceAll("[^A-Za-z0-9_-]+", "_");
        if (base.length() > 40) base = base.substring(0, 40);
        return base.isEmpty() ? "audio" : base;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) out.write(buf, 0, n);
        }
    }

    // ------------------------------------------------------------------ misc state

    private void setBusy(boolean value) {
        busy = value;
        if (!value) cancelRequested = false;
        btnPick.setEnabled(!value);
        btnRecord.setEnabled(!value || recording);
        findViewById(R.id.btnSampleVoices).setEnabled(!value);
        findViewById(R.id.btnSampleTraffic).setEnabled(!value);
        findViewById(R.id.btnSettings).setEnabled(!value);
        if (value) {
            btnCleanAll.setVisibility(View.GONE);
        } else {
            rebuildFileList();
        }
        updateEditorButtons();
    }
}
