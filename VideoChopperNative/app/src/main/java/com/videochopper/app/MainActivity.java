package com.videochopper.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.ui.PlayerView;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

public class MainActivity extends Activity {
    private static final int REQ_VIDEO = 1, REQ_OUTRO = 2;

    private Uri srcUri, outroUri, resultUri;
    private String srcName = "video";
    private ExoPlayer player;
    private PlayerView playerView;
    private Double pendingA = null;
    private volatile boolean running = false;
    private String encoderChoice = null;

    private EditText etKeep, etSkip, etStart, etCuts, etZoomAmt, etZoomEvery, etZoomLasts, etGain;
    private Spinner spZoom, spTrans, spFlip, spNoise;
    private TextView tvSrc, tvOutro, tvMark, tvStatus, tvResult;
    private ProgressBar bar;
    private Button btnGo, btnCancel, btnPlay, btnShare;
    private View zoomAmtBox, zoomQuadBox;

    private static final String[] ZOOM_NAMES = {"None", "Simple zoom (fixed)", "Random zoom in and out", "Random zoom into 1 of 4 parts"};
    private static final String[] ZOOM_VALUES = {"none", "simple", "smooth", "quadrant"};
    private static final String[] FLIP_NAMES = {"None", "Mirror left-right", "Upside down", "Both"};
    private static final String[] FLIP_VALUES = {"none", "horizontal", "vertical", "both"};
    private static final String[] NOISE_NAMES = {"Off", "Light", "Medium", "Strong"};
    private static final String[] NOISE_VALUES = {"off", "light", "medium", "strong"};

    // ------------------------------------------------------------------ small UI helpers
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private TextView text(String s, float sp, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s, 18, true, Color.BLACK);
        t.setPadding(0, dp(22), 0, dp(6));
        return t;
    }

    private TextView note(String s) { return text(s, 13, false, Color.DKGRAY); }

    private EditText edit(String value, int inputType) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(inputType);
        e.setSingleLine(true);
        return e;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) r.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return r;
    }

    private LinearLayout labeled(String label, View field) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(3), 0, dp(3), 0);
        c.addView(note(label));
        c.addView(field);
        return c;
    }

    private Spinner spinner(String[] names) {
        Spinner s = new Spinner(this);
        s.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        return s;
    }

    private static final int NUM = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
    private static final int NUM_SIGNED = NUM | InputType.TYPE_NUMBER_FLAG_SIGNED;
    private static final int TXT = InputType.TYPE_CLASS_TEXT;

    // ------------------------------------------------------------------ screen
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(40));
        sv.addView(root);
        setContentView(sv);

        root.addView(text("Video Chopper", 28, true, Color.BLACK));
        root.addView(note("Keep a few seconds, skip a few, repeat. Everything happens on this phone."));

        // ---- video
        root.addView(header("Video"));
        root.addView(button("Choose a video", v -> pick(REQ_VIDEO)));
        tvSrc = note("No video chosen yet.");
        root.addView(tvSrc);
        playerView = new PlayerView(this);
        playerView.setBackgroundColor(Color.BLACK);
        playerView.setVisibility(View.GONE);
        root.addView(playerView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)));

        // ---- cuts
        root.addView(header("Cut out parts (optional)"));
        root.addView(note("Play the video, pause where a part begins, press START. Pause where it ends, press END."));
        LinearLayout nudge = row(
                button("-5s", v -> nudge(-5)), button("-1s", v -> nudge(-1)), button("-0.1", v -> nudge(-0.1)),
                button("+0.1", v -> nudge(0.1)), button("+1s", v -> nudge(1)), button("+5s", v -> nudge(5)));
        root.addView(nudge);
        root.addView(row(button("Mark cut START", v -> markStart()), button("Mark cut END", v -> markEnd())));
        tvMark = note("");
        root.addView(tvMark);
        etCuts = edit("", TXT);
        etCuts.setHint("1:00-1:20, 3:05-3:30");
        root.addView(labeled("Parts to cut out (you can also type them)", etCuts));
        root.addView(row(button("Set \"Start from\" here", v -> etStart.setText(Engine.fmtTime(posSeconds()))),
                button("Clear cuts", v -> { etCuts.setText(""); pendingA = null; tvMark.setText(""); })));

        // ---- pattern
        root.addView(header("Pattern"));
        etKeep = edit("3", NUM);
        etSkip = edit("7", NUM);
        etStart = edit("0", TXT);
        root.addView(row(labeled("Keep (sec)", etKeep), labeled("Skip (sec)", etSkip), labeled("Start from", etStart)));

        // ---- effects
        root.addView(header("Effects"));
        spZoom = spinner(ZOOM_NAMES);
        root.addView(labeled("Zoom", spZoom));
        etZoomAmt = edit("1.3", NUM);
        zoomAmtBox = labeled("Amount (x), 1.1 to 3", etZoomAmt);
        root.addView(zoomAmtBox);
        etZoomEvery = edit("20", NUM);
        etZoomLasts = edit("5", NUM);
        spTrans = spinner(new String[]{"Smooth", "Quick"});
        zoomQuadBox = row(labeled("Every (sec)", etZoomEvery), labeled("Lasts (sec)", etZoomLasts), labeled("Transition", spTrans));
        root.addView(zoomQuadBox);
        spZoom.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { updateZoomBoxes(); }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        updateZoomBoxes();
        spFlip = spinner(FLIP_NAMES);
        root.addView(labeled("Flip", spFlip));

        // ---- sound and ending
        root.addView(header("Sound and ending"));
        spNoise = spinner(NOISE_NAMES);
        etGain = edit("0", NUM_SIGNED);
        root.addView(row(labeled("Noise reduction", spNoise), labeled("Volume change (dB)", etGain)));
        root.addView(note("Video to attach at the end (optional)"));
        root.addView(row(button("Choose end video", v -> pick(REQ_OUTRO)), button("Remove it", v -> { outroUri = null; tvOutro.setText("No end video."); })));
        tvOutro = note("No end video.");
        root.addView(tvOutro);

        // ---- go
        btnGo = button("Start", v -> start());
        btnGo.setPadding(0, dp(14), 0, dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(24);
        root.addView(btnGo, lp);
        btnCancel = button("Cancel", v -> { FFmpegKit.cancel(); setStatus("Cancelling..."); });
        btnCancel.setVisibility(View.GONE);
        root.addView(btnCancel);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)));
        tvStatus = note("Choose a video, then press Start.");
        root.addView(tvStatus);
        tvResult = text("", 15, true, Color.BLACK);
        root.addView(tvResult);
        btnPlay = button("Play the result", v -> openResult(Intent.ACTION_VIEW));
        btnShare = button("Share the result", v -> openResult(Intent.ACTION_SEND));
        btnPlay.setVisibility(View.GONE);
        btnShare.setVisibility(View.GONE);
        root.addView(row(btnPlay, btnShare));
    }

    private void updateZoomBoxes() {
        String z = ZOOM_VALUES[spZoom.getSelectedItemPosition()];
        zoomAmtBox.setVisibility(z.equals("simple") || z.equals("smooth") ? View.VISIBLE : View.GONE);
        zoomQuadBox.setVisibility(z.equals("quadrant") ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ choosing files
    private void pick(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        startActivityForResult(i, req);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String name = displayName(uri);
        if (req == REQ_VIDEO) {
            srcUri = uri;
            srcName = name;
            tvSrc.setText("Loading " + name + " ...");
            if (player == null) {
                player = new ExoPlayer.Builder(this).build();
                player.setSeekParameters(SeekParameters.EXACT);
                playerView.setPlayer(player);
            }
            player.setMediaItem(MediaItem.fromUri(uri));
            player.prepare();
            playerView.setVisibility(View.VISIBLE);
            new Thread(() -> {
                Engine.Info info = probe(FFmpegKitConfig.getSafParameterForRead(this, uri));
                runOnUiThread(() -> tvSrc.setText(name + (info.duration > 0 ? "  (" + Engine.fmtTime(info.duration) + ")" : "")));
            }).start();
        } else if (req == REQ_OUTRO) {
            outroUri = uri;
            tvOutro.setText("End video: " + name);
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        return "video";
    }

    // ------------------------------------------------------------------ player and marks
    private double posSeconds() { return player == null ? 0 : player.getCurrentPosition() / 1000.0; }

    private void nudge(double seconds) {
        if (player == null) return;
        player.pause();
        player.seekTo(Math.max(0, player.getCurrentPosition() + Math.round(seconds * 1000)));
    }

    private void markStart() {
        if (player == null) { tvMark.setText("Choose a video first."); return; }
        pendingA = posSeconds();
        tvMark.setText("Cut starts at " + Engine.fmtTime(pendingA) + ". Now find where it ends and press END.");
    }

    private void markEnd() {
        if (pendingA == null) { tvMark.setText("Press \"Mark cut START\" first."); return; }
        double b = posSeconds();
        if (b <= pendingA + 0.04) { tvMark.setText("The end has to be after the start."); return; }
        String part = Engine.fmtTime(pendingA) + "-" + Engine.fmtTime(b);
        String cur = etCuts.getText().toString().trim().replaceAll(",\\s*$", "");
        etCuts.setText(cur.isEmpty() ? part : cur + ", " + part);
        tvMark.setText("Added " + part);
        pendingA = null;
    }

    // ------------------------------------------------------------------ run
    private void setStatus(String s) { runOnUiThread(() -> tvStatus.setText(s)); }
    private void setProgress(double pct) { runOnUiThread(() -> bar.setProgress((int) Math.max(0, Math.min(100, pct)))); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private double number(EditText e, String what) {
        try { return Double.parseDouble(e.getText().toString().trim()); }
        catch (NumberFormatException x) { throw new IllegalArgumentException(what + " must be a number."); }
    }

    private Engine.Options readOptions() {
        Engine.Options o = new Engine.Options();
        o.keep = number(etKeep, "Keep");
        o.skip = number(etSkip, "Skip");
        if (o.keep <= 0 || o.skip < 0) throw new IllegalArgumentException("Keep must be above 0 and skip 0 or more.");
        try { o.start = Engine.parseTime(etStart.getText().toString()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Start time must look like 45 or 1:30."); }
        try { o.cuts = Engine.parseCuts(etCuts.getText().toString()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Cut-out parts must look like 1:00-1:20, 3:05-3:30."); }
        String z = ZOOM_VALUES[spZoom.getSelectedItemPosition()];
        if (!z.equals("none")) {
            Engine.Zoom zoom = new Engine.Zoom();
            zoom.mode = z;
            if (z.equals("quadrant")) {
                zoom.every = number(etZoomEvery, "Zoom every");
                zoom.lasts = number(etZoomLasts, "Zoom lasts");
                if (zoom.every < 2 || zoom.lasts < 1 || zoom.lasts > zoom.every)
                    throw new IllegalArgumentException("Zoom: \"every\" must be at least 2 s, and \"lasts\" at least 1 s and not longer than \"every\".");
                zoom.transition = spTrans.getSelectedItemPosition() == 1 ? "quick" : "smooth";
            } else {
                zoom.amount = number(etZoomAmt, "Zoom amount");
                if (zoom.amount < 1.05 || zoom.amount > 3) throw new IllegalArgumentException("Zoom amount must be between 1.1 and 3.");
            }
            o.zoom = zoom;
        }
        o.flip = FLIP_VALUES[spFlip.getSelectedItemPosition()];
        o.noise = NOISE_VALUES[spNoise.getSelectedItemPosition()];
        o.gainDb = number(etGain, "Volume change");
        if (o.gainDb < -30 || o.gainDb > 30) throw new IllegalArgumentException("Volume change must be between -30 and 30 dB.");
        return o;
    }

    private void start() {
        if (running) return;
        if (srcUri == null) { toast("Choose a video first."); return; }
        final Engine.Options o;
        try { o = readOptions(); } catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
        if (player != null) player.pause();
        running = true;
        resultUri = null;
        btnGo.setEnabled(false);
        btnCancel.setVisibility(View.VISIBLE);
        btnPlay.setVisibility(View.GONE);
        btnShare.setVisibility(View.GONE);
        tvResult.setText("");
        bar.setProgress(0);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> runJob(o)).start();
    }

    private Engine.Info probe(String arg) {
        FFmpegSession s = FFmpegKit.executeWithArguments(new String[]{"-i", arg});
        return Engine.parseInfo(s.getOutput());
    }

    private String pickEncoder() {
        if (encoderChoice == null) {
            FFmpegSession s = FFmpegKit.executeWithArguments(new String[]{"-hide_banner", "-encoders"});
            encoderChoice = Engine.chooseEncoder(s.getOutput());
        }
        return encoderChoice;
    }

    private static String tail(String log) {
        if (log == null) return "";
        log = log.trim();
        return log.length() > 350 ? log.substring(log.length() - 350) : log;
    }

    private void runJob(Engine.Options o) {
        File cache = getCacheDir();
        File rawIn = new File(cache, "audio_in.f32"), rawOut = new File(cache, "audio_clean.f32"), outFile = new File(cache, "chopped.mp4");
        try {
            String srcArg = FFmpegKitConfig.getSafParameterForRead(this, srcUri);
            setStatus("Reading the video ...");
            Engine.Info mi = probe(srcArg);
            if (mi.duration <= 0) throw new IllegalStateException("Could not read this video.");
            String outroArg = null;
            Engine.Info oi = null;
            if (outroUri != null) {
                outroArg = FFmpegKitConfig.getSafParameterForRead(this, outroUri);
                oi = probe(outroArg);
                if (oi.duration <= 0) throw new IllegalStateException("Could not read the end video.");
            }

            String cleanRaw = null;
            double base = 0;
            double[] np = Engine.noiseParams(o.noise);
            if (np != null) {
                if (!mi.hasAudio) {
                    setStatus("This video has no sound, so noise reduction was skipped.");
                } else {
                    setStatus("Noise reduction: reading the sound ...");
                    FFmpegSession d = FFmpegKit.executeWithArguments(new String[]{"-y", "-v", "error", "-i", srcArg, "-vn",
                            "-f", "f32le", "-ac", "2", "-ar", Integer.toString(Engine.SR), rawIn.getAbsolutePath()});
                    if (!ReturnCode.isSuccess(d.getReturnCode())) throw new IllegalStateException("Could not read the sound for noise reduction.");
                    setStatus("Noise reduction: cleaning the sound (this takes a while) ...");
                    Denoiser.process(rawIn, rawOut, np[0], np[1], (int) np[2], p -> setProgress(p * 0.4));
                    rawIn.delete();
                    cleanRaw = rawOut.getAbsolutePath();
                    base = 40;
                }
            }

            List<String> encoders = new ArrayList<>();
            encoders.add(pickEncoder());
            if (!encoders.get(0).equals("mpeg4")) encoders.add("mpeg4");   // safety net

            boolean ok = false;
            String lastLog = "";
            for (String enc : encoders) {
                outFile.delete();
                Engine.Plan plan = Engine.buildPlan(o, mi, oi, srcArg, outroArg, cleanRaw, outFile.getAbsolutePath(), enc, new Random());
                final double expected = plan.expectedSeconds, b0 = base;
                FFmpegKitConfig.enableStatisticsCallback(st -> {
                    double sec = st.getTime() / 1000.0;
                    if (expected > 0) setProgress(b0 + (100 - b0) * Math.min(0.99, sec / expected));
                });
                setStatus("Editing the video ...");
                FFmpegSession s = FFmpegKit.executeWithArguments(plan.args.toArray(new String[0]));
                if (ReturnCode.isCancel(s.getReturnCode())) throw new IllegalStateException("Cancelled.");
                if (ReturnCode.isSuccess(s.getReturnCode()) && outFile.length() > 0) { ok = true; break; }
                lastLog = tail(s.getOutput());
            }
            if (!ok) throw new IllegalStateException("Editing failed. " + lastLog);

            setStatus("Saving to your Movies folder ...");
            String stamp = new SimpleDateFormat("yyMMdd_HHmmss", Locale.US).format(new Date());
            String base2 = srcName.replaceAll("\\.[^.]*$", "").replaceAll("[^A-Za-z0-9_-]+", "_");
            if (base2.length() > 40) base2 = base2.substring(0, 40);
            final String fileName = base2 + "_chopped_" + stamp + ".mp4";
            final Uri saved = saveToMovies(outFile, fileName);
            setProgress(100);
            runOnUiThread(() -> {
                resultUri = saved;
                tvStatus.setText("Done.");
                tvResult.setText("Saved in Movies/VideoChopper/" + fileName);
                btnPlay.setVisibility(View.VISIBLE);
                btnShare.setVisibility(View.VISIBLE);
            });
        } catch (Throwable t) {
            final String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            setStatus("Something went wrong: " + msg);
        } finally {
            rawIn.delete();
            rawOut.delete();
            outFile.delete();
            running = false;
            runOnUiThread(() -> {
                btnGo.setEnabled(true);
                btnCancel.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }
    }

    private Uri saveToMovies(File f, String name) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Video.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/VideoChopper");
        v.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("Could not create the file in Movies.");
        try (InputStream in = new FileInputStream(f); OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("Could not write to Movies.");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Video.Media.IS_PENDING, 0);
        getContentResolver().update(uri, done, null, null);
        return uri;
    }

    private void openResult(String action) {
        if (resultUri == null) return;
        Intent i = new Intent(action);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            if (Intent.ACTION_SEND.equals(action)) {
                i.setType("video/mp4");
                i.putExtra(Intent.EXTRA_STREAM, resultUri);
                startActivity(Intent.createChooser(i, "Share video"));
            } else {
                i.setDataAndType(resultUri, "video/mp4");
                startActivity(i);
            }
        } catch (Exception e) {
            toast("No app found to open the video. Find it in your Gallery under Movies/VideoChopper.");
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (player != null) { player.release(); player = null; }
    }
}
