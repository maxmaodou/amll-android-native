package com.maodou.amll;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * AMLL lyric player demo backed by NetEase Cloud Music lyrics (YRC word-by-word, LRC fallback).
 * Playback is simulated by an internal clock timer (no audio decoding), as requested.
 */
public class LyricPlayerActivity extends Activity {
    private PlayerView player;
    private CoverBackgroundView coverBackground;
    private SeekBar seekBar;
    private SeekBar arcSeek;
    private SeekBar sizeSeek;
    private TextView arcLabel;
    private TextView sizeLabel;
    private TextView glowLabel;
    private SeekBar glowSeek;
    private Button fontBtn;
    private LinearLayout settingsPanel;
    private Button togglePanelBtn;
    private Button tintBtn;
    private TextView bgBrightLabel, bgSatLabel, bgVigLabel, bgTintLabel;
    private float bgTintAmount = 0f;
    private int bgTintColor = 0xffffffff;
    private static final int[] BG_TINTS = { 0xffffffff, 0xffff8a65, 0xff64b5f6, 0xff81c784, 0xffba68c8 };
    private static final String[] BG_TINT_NAMES = { "白", "橙", "蓝", "绿", "紫" };
    private Button textColorBtn, coverColorBtn;
    private Button doneSelBtn;
    private int[] coverColors = null;
    private static final int[] TEXT_COLORS = {
            0xffffffff, 0xffffff00, 0xff64b5f6, 0xff81c784, 0xffff8a65, 0xffba68c8 };
    private static final String[] TEXT_COLOR_NAMES = { "白", "黄", "蓝", "绿", "橙", "紫" };

    private interface SliderCallback { void onValue(int v); }

    /** Adds a labelled slider row (label + value text + SeekBar) to the settings panel. */
    private void addSliderRow(LinearLayout parent, String name, int initial, int min, int max,
                              TextView valueView, final SliderCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextColor(0xFFD0D0D0);
        label.setTextSize(11);
        label.setPadding(0, 0, dp(4), 0);
        row.addView(label);
        valueView.setTextColor(0xFFD0D0D0);
        valueView.setTextSize(11);
        valueView.setPadding(dp(4), 0, dp(4), 0);
        row.addView(valueView);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(initial - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                cb.onValue(progress + min);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        cb.onValue(initial);
    }

    private void toggleSettingsPanel() {
        if (settingsPanel == null) return;
        boolean show = settingsPanel.getVisibility() != View.VISIBLE;
        settingsPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        togglePanelBtn.setText(show ? "收起" : "展开");
    }
    private TextView timeText;
    private TextView infoText;
    private Button playBtn;

    private long songId;
    private String songName = "";
    private String songArtist = "";
    private String coverUrl = "";
    private long songDurationMs = 0;

    private List<LyricLine> lines;
    private double simPosMs = 0;
    private double simDurationMs = 180000;
    private boolean simPlaying = true;
    private long lastTickAt = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            double dt = lastTickAt == 0 ? 0 : (now - lastTickAt);
            lastTickAt = now;
            if (dt > 100) dt = 100;
            if (simPlaying) {
                simPosMs += dt;
                if (simPosMs >= simDurationMs) {
                    simPosMs = simDurationMs;
                    setSimPlaying(false);
                }
            }
            syncUi();
            ui.postDelayed(this, 16);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        songId = getIntent().getLongExtra("id", 0);
        songName = getIntent().getStringExtra("name");
        songArtist = getIntent().getStringExtra("artist");
        songDurationMs = getIntent().getLongExtra("duration", 0);
        coverUrl = getIntent().getStringExtra("cover");
        if (coverUrl == null) coverUrl = "";
        if (songName == null) songName = "";
        if (songArtist == null) songArtist = "";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101318);

        android.widget.FrameLayout stage = new android.widget.FrameLayout(this);
        coverBackground = new CoverBackgroundView(this);
        stage.addView(coverBackground, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        player = new PlayerView(this);
        player.setBackgroundColor(Color.TRANSPARENT);
        stage.addView(player, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFF161A22);
        int pad = dp(12);
        panel.setPadding(pad, pad, pad, pad);

        infoText = new TextView(this);
        infoText.setText(songName + " - " + songArtist);
        infoText.setTextColor(0xFFE0E0E0);
        infoText.setTextSize(13);
        infoText.setSingleLine(true);

        // collapse/expand header: the settings panel can be hidden so it stops covering lyrics
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(infoText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        doneSelBtn = new Button(this);
        doneSelBtn.setText("完成");
        doneSelBtn.setTextSize(11);
        doneSelBtn.setVisibility(View.GONE);
        doneSelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { player.finishSelection(); }
        });
        header.addView(doneSelBtn);
        togglePanelBtn = new Button(this);
        togglePanelBtn.setText("收起");
        togglePanelBtn.setTextSize(11);
        togglePanelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleSettingsPanel(); }
        });
        header.addView(togglePanelBtn);
        panel.addView(header);

        settingsPanel = new LinearLayout(this);
        settingsPanel.setOrientation(LinearLayout.VERTICAL);
        panel.addView(settingsPanel);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) timeText.setText(fmt(progressMs(progress)) + " / " + fmt((long) simDurationMs));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                seekTo(progressMs(sb.getProgress()), true);
            }
        });
        settingsPanel.addView(seekBar);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        timeText = new TextView(this);
        timeText.setText("00:00 / 00:00");
        timeText.setTextColor(0xFFA0A0A0);
        timeText.setTextSize(12);
        row1.addView(timeText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        playBtn = new Button(this);
        playBtn.setText("暂停");
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setSimPlaying(!simPlaying); }
        });
        row1.addView(playBtn);

        Button restart = new Button(this);
        restart.setText("重头");
        restart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { seekTo(0, true); }
        });
        row1.addView(restart);
        settingsPanel.addView(row1);

        // Toggles exposing all AMLL DomLyricPlayer features.
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(makeSwitch("模糊", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableBlur(on); }
        }));
        row2.addView(makeSwitch("缩放", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableScale(on); }
        }));
        row2.addView(makeSwitch("弹簧", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableSpring(on); }
        }));
        settingsPanel.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.addView(makeSwitch("隐藏已播", false, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setHidePassedLines(on); }
        }));
        row3.addView(makeSwitch("背景后置", false, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setAlwaysPostpositionBackground(on); }
        }));
        row3.addView(makeSwitch("宽遮罩", false, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setWordFadeWidth(on ? 1.0 : 0.5); }
        }));
        settingsPanel.addView(row3);

        // sub line toggles: translation / romanization
        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        row4.addView(makeSwitch("翻译", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setShowTranslation(on); }
        }));
        row4.addView(makeSwitch("音译", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setShowRomanization(on); }
        }));
        row4.addView(makeSwitch("长按多选", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableLongPressSelection(on); }
        }));
        settingsPanel.addView(row4);

        // arc layout: toggle + angle slider
        LinearLayout row5 = new LinearLayout(this);
        row5.setOrientation(LinearLayout.HORIZONTAL);
        row5.setGravity(Gravity.CENTER_VERTICAL);
        row5.addView(makeSwitch("弧形", false, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableArcLayout(on); }
        }));
        arcLabel = new TextView(this);
        arcLabel.setText("角度 6°");
        arcLabel.setTextColor(0xFFD0D0D0);
        arcLabel.setTextSize(11);
        arcLabel.setPadding(dp(6), 0, dp(6), 0);
        row5.addView(arcLabel);
        arcSeek = new SeekBar(this);
        arcSeek.setMax(60);
        arcSeek.setProgress(6);
        arcSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                player.setArcAngleDeg(progress);
                arcLabel.setText("角度 " + progress + "°");
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        row5.addView(arcSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsPanel.addView(row5);

        // text size, bold and font family
        LinearLayout row6 = new LinearLayout(this);
        row6.setOrientation(LinearLayout.HORIZONTAL);
        row6.setGravity(Gravity.CENTER_VERTICAL);
        row6.addView(makeSwitch("粗体", false, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setBoldText(on); }
        }));
        sizeLabel = new TextView(this);
        sizeLabel.setText("字号 100%");
        sizeLabel.setTextColor(0xFFD0D0D0);
        sizeLabel.setTextSize(11);
        sizeLabel.setPadding(dp(6), 0, dp(6), 0);
        row6.addView(sizeLabel);
        sizeSeek = new SeekBar(this);
        sizeSeek.setMax(150);
        sizeSeek.setProgress(100);
        sizeSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int pct = Math.max(50, progress);
                player.setFontScale(pct / 100.0);
                sizeLabel.setText("字号 " + pct + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        row6.addView(sizeSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsPanel.addView(row6);

        LinearLayout row7 = new LinearLayout(this);
        row7.setOrientation(LinearLayout.HORIZONTAL);
        row7.setGravity(Gravity.CENTER_VERTICAL);
        fontBtn = new Button(this);
        fontBtn.setText("字体：默认");
        fontBtn.setTextSize(11);
        final String[] families = { null, "serif", "monospace", "sans-serif-condensed", "sans-serif-light" };
        final String[] labels = { "默认", "衬线", "等宽", "窄体", "细体" };
        fontBtn.setOnClickListener(new View.OnClickListener() {
            int idx = 0;
            @Override public void onClick(View v) {
                idx = (idx + 1) % families.length;
                player.setFontFamily(families[idx]);
                fontBtn.setText("字体：" + labels[idx]);
            }
        });
        row7.addView(fontBtn);
        settingsPanel.addView(row7);

        // text glow
        LinearLayout row8 = new LinearLayout(this);
        row8.setOrientation(LinearLayout.HORIZONTAL);
        row8.setGravity(Gravity.CENTER_VERTICAL);
        row8.addView(makeSwitch("辉光", false, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableTextGlow(on); }
        }));
        glowLabel = new TextView(this);
        glowLabel.setText("强度 60%");
        glowLabel.setTextColor(0xFFD0D0D0);
        glowLabel.setTextSize(11);
        glowLabel.setPadding(dp(6), 0, dp(6), 0);
        row8.addView(glowLabel);
        glowSeek = new SeekBar(this);
        glowSeek.setMax(100);
        glowSeek.setProgress(60);
        glowSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int pct = Math.max(5, progress);
                player.setTextGlowStrength(pct / 100.0);
                glowLabel.setText("强度 " + pct + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        row8.addView(glowSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsPanel.addView(row8);

        // 已唱内容放大：正在播放的行里已经唱过的部分稍微放大（开关 + 倍率）
        LinearLayout rowSung = new LinearLayout(this);
        rowSung.setOrientation(LinearLayout.HORIZONTAL);
        rowSung.setGravity(Gravity.CENTER_VERTICAL);
        rowSung.addView(makeSwitch("已唱放大", true, new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { player.setEnableSungScale(on); }
        }));
        final TextView sungLabel = new TextView(this);
        sungLabel.setText("倍率 4%");
        sungLabel.setTextColor(0xFFD0D0D0);
        sungLabel.setTextSize(11);
        sungLabel.setPadding(dp(6), 0, dp(6), 0);
        rowSung.addView(sungLabel);
        SeekBar sungSeek = new SeekBar(this);
        sungSeek.setMax(30);
        sungSeek.setProgress(4);
        sungSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int pct = Math.max(0, progress);
                player.setSungScaleAmount(pct / 100.0);
                sungLabel.setText("倍率 " + pct + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        rowSung.addView(sungSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsPanel.addView(rowSung);

        // ---- background customization (brightness / saturation / vignette / tint) ----
        bgBrightLabel = new TextView(this);
        addSliderRow(settingsPanel, "亮度", 100, 20, 200, bgBrightLabel, new SliderCallback() {
            @Override public void onValue(int v) {
                coverBackground.setBrightness(v / 100f);
                bgBrightLabel.setText("亮度 " + v + "%");
            }
        });
        bgSatLabel = new TextView(this);
        addSliderRow(settingsPanel, "饱和", 100, 0, 300, bgSatLabel, new SliderCallback() {
            @Override public void onValue(int v) {
                coverBackground.setSaturation(v / 100f);
                bgSatLabel.setText("饱和 " + v + "%");
            }
        });
        bgVigLabel = new TextView(this);
        addSliderRow(settingsPanel, "暗角", 100, 0, 150, bgVigLabel, new SliderCallback() {
            @Override public void onValue(int v) {
                coverBackground.setVignette(v / 100f);
                bgVigLabel.setText("暗角 " + v + "%");
            }
        });
        bgTintLabel = new TextView(this);
        addSliderRow(settingsPanel, "着色", 0, 0, 100, bgTintLabel, new SliderCallback() {
            @Override public void onValue(int v) {
                coverBackground.setTint(bgTintColor, v / 100f);
                bgTintLabel.setText("着色 " + v + "%");
            }
        });
        // tint colour cycle button
        LinearLayout rowTint = new LinearLayout(this);
        rowTint.setOrientation(LinearLayout.HORIZONTAL);
        rowTint.setGravity(Gravity.CENTER_VERTICAL);
        tintBtn = new Button(this);
        tintBtn.setText("色调：白");
        tintBtn.setTextSize(11);
        tintBtn.setOnClickListener(new View.OnClickListener() {
            int idx = 0;
            @Override public void onClick(View v) {
                idx = (idx + 1) % BG_TINTS.length;
                bgTintColor = BG_TINTS[idx];
                tintBtn.setText("色调：" + BG_TINT_NAMES[idx]);
                coverBackground.setTint(bgTintColor, bgTintAmount / 100f);
            }
        });
        rowTint.addView(tintBtn);
        settingsPanel.addView(rowTint);

        // text colour: palette from the cover + preset swatches
        LinearLayout rowTextColor = new LinearLayout(this);
        rowTextColor.setOrientation(LinearLayout.HORIZONTAL);
        rowTextColor.setGravity(Gravity.CENTER_VERTICAL);
        textColorBtn = new Button(this);
        textColorBtn.setText("文字色：白");
        textColorBtn.setTextSize(11);
        textColorBtn.setOnClickListener(new View.OnClickListener() {
            int idx = 0;
            @Override public void onClick(View v) {
                idx = (idx + 1) % TEXT_COLORS.length;
                player.setTextColor(TEXT_COLORS[idx]);
                textColorBtn.setText("文字色：" + TEXT_COLOR_NAMES[idx]);
            }
        });
        rowTextColor.addView(textColorBtn);
        coverColorBtn = new Button(this);
        coverColorBtn.setText("封面取色");
        coverColorBtn.setTextSize(11);
        coverColorBtn.setOnClickListener(new View.OnClickListener() {
            int idx = 0;
            @Override public void onClick(View v) {
                int[] pal = coverColors;
                if (pal == null || pal.length == 0) return;
                idx = (idx + 1) % pal.length;
                player.setTextColor(pal[idx]);
                textColorBtn.setText("文字色：#" + String.format("%06X", pal[idx] & 0xffffff));
            }
        });
        rowTextColor.addView(coverColorBtn);
        settingsPanel.addView(rowTextColor);

        root.addView(panel);
        setContentView(root);

        player.setOnLineClickedListener(new PlayerView.OnLineClickedListener() {
            @Override public void onLineClicked(int lineIndex) {
                double t = lineStartTime(lineIndex);
                if (t >= 0) seekTo(t, true);
            }
        });
        player.setOnSelectionChangedListener(new PlayerView.OnSelectionChangedListener() {
            @Override public void onSelectionChanged(boolean selectionMode, int selectedCount) {
                // in selection mode the bottom bar shows how many lines are chosen;
                // tapping its done button finishes the selection and shows the picked lines
                if (doneSelBtn != null) doneSelBtn.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
                if (selectionMode) {
                    infoText.setText("已选 " + selectedCount + " 行 · 点击「完成」返回所选歌词");
                } else {
                    infoText.setText(songName + " - " + songArtist);
                }
            }
        });
        player.setOnSelectionFinishedListener(new PlayerView.OnSelectionFinishedListener() {
            @Override public void onSelectionFinished(List<LyricLine> selectedLines) {
                StringBuilder sb = new StringBuilder();
                for (LyricLine l : selectedLines) {
                    if (sb.length() > 0) sb.append("\\n");
                    sb.append(PlayerView.lineText(l));
                }
                android.util.Log.d("AMLLSEL", "selected " + selectedLines.size() + " lines:\\n" + sb);
                Toast.makeText(LyricPlayerActivity.this,
                        "已选 " + selectedLines.size() + " 行:\\n" + sb, Toast.LENGTH_LONG).show();
            }
        });

        loadLyrics();
        loadCover();
    }

    /** Downloads the album cover and feeds the AMLL mesh-gradient background. */
    private void loadCover() {
        android.util.Log.d("AMLLBG", "loadCover url=" + coverUrl);
        if (coverUrl == null || coverUrl.trim().length() == 0) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final android.graphics.Bitmap bmp = CoverBackgroundView.downloadCover(coverUrl);
                    android.util.Log.d("AMLLBG", "cover decoded " + (bmp != null ? bmp.getWidth() + "x" + bmp.getHeight() : "null"));
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (coverBackground != null && bmp != null) {
                                coverBackground.setCover(bmp);
                                // extract dominant colours from the cover for text colouring
                                try { coverColors = coverBackground.palette(4); } catch (Throwable ignored) { }
                            }
                        }
                    });
                } catch (Throwable t) {
                    android.util.Log.d("AMLLBG", "cover failed: " + t);
                }
            }
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (player.isSelectionMode()) {
            // finish (not cancel) so the listener receives the chosen lines
            player.finishSelection();
            return;
        }
        super.onBackPressed();
    }

    private void setSimPlaying(boolean playing) {
        simPlaying = playing;
        playBtn.setText(playing ? "暂停" : "播放");
        player.setPlaying(playing);
        lastTickAt = SystemClock.uptimeMillis();
    }

    private void seekTo(double timeMs, boolean fromUser) {
        simPosMs = Math.max(0, Math.min(simDurationMs, timeMs));
        lastTickAt = SystemClock.uptimeMillis();
        player.setCurrentTime(simPosMs, fromUser);
        if (fromUser && timelineNeedsSnap()) {
            // setCurrentTime(…, true) already recalculates layout with SEEK strategy
        }
        syncUi();
    }

    private boolean timelineNeedsSnap() { return false; }

    private long progressMs(int progress) {
        return (long) (simDurationMs * progress / 1000.0);
    }

    private void syncUi() {
        int progress = simDurationMs > 0 ? (int) Math.round(simPosMs / simDurationMs * 1000) : 0;
        seekBar.setProgress(Math.max(0, Math.min(1000, progress)));
        timeText.setText(fmt((long) simPosMs) + " / " + fmt((long) simDurationMs));
        player.setCurrentTime(simPosMs, false);
    }

    private Switch makeSwitch(String label, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(0xFFD0D0D0);
        sw.setTextSize(11);
        sw.setChecked(checked);
        sw.setPadding(0, 0, dp(6), 0);
        sw.setOnCheckedChangeListener(l);
        return sw;
    }

    /** Walks original lines in the same order as player groups (bg lines merge into previous group). */
    private double lineStartTime(int groupIndex) {
        if (lines == null) return -1;
        int gi = -1;
        for (int i = 0; i < lines.size(); i++) {
            LyricLine l = lines.get(i);
            if (!l.isBG || gi < 0) gi++;
            if (gi == groupIndex) return l.startTime;
        }
        return -1;
    }

    private void loadLyrics() {
        infoText.setText(songName + " - " + songArtist + "  [加载歌词…]");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final NetEaseApi.LyricResult ly = NetEaseApi.lyric(songId);
                    final List<LyricLine> parsed;
                    final String mode;
                    if (ly.yrc != null && ly.yrc.trim().length() > 0) {
                        parsed = LyricParser.parseYrc(ly.yrc);
                        mode = "YRC 逐字";
                    } else {
                        parsed = LyricParser.parseLrc(ly.lrc);
                        mode = "LRC 逐行";
                    }
                    if (parsed.isEmpty() && ly.lrc != null && ly.lrc.trim().length() > 0) {
                        parsed.addAll(LyricParser.parseLrc(ly.lrc));
                    }
                    // ytlrc is word-timed and matches yrc exactly; tlyric is the LRC fallback
                    String translation = (ly.ytlrc != null && ly.ytlrc.trim().length() > 0)
                            ? ly.ytlrc : ly.tlyric;
                    if (translation != null && translation.trim().length() > 0) {
                        LyricParser.attachTranslations(parsed, translation);
                    }
                    // romanization (音译) arrives as an LRC-timed line list; merge it as romanLyric
                    if (ly.romalrc != null && ly.romalrc.trim().length() > 0) {
                        LyricParser.attachRomanizations(parsed, ly.romalrc);
                    }
                    ui.post(new Runnable() {
                        @Override public void run() {
                            lines = parsed;
                            double maxEnd = 0;
                            for (LyricLine l : parsed) maxEnd = Math.max(maxEnd, l.endTime);
                            simDurationMs = Math.max(songDurationMs, maxEnd);
                            if (simDurationMs <= 0) simDurationMs = 180000;
                            infoText.setText(songName + " - " + songArtist + "  [" + mode + ", "
                                    + parsed.size() + " 行" + (parsed.isEmpty() ? "" : "") + "]");
                            player.setLyricLines(parsed, 0);
                            if (parsed.isEmpty()) {
                                Toast.makeText(LyricPlayerActivity.this, "没有歌词", Toast.LENGTH_LONG).show();
                            }
                            player.setPlaying(true);
                            lastTickAt = SystemClock.uptimeMillis();
                            ui.removeCallbacks(ticker);
                            ui.postDelayed(ticker, 16);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            infoText.setText("加载失败: " + e);
                            Toast.makeText(LyricPlayerActivity.this, "加载失败: " + e, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(ticker);
        if (simPlaying) setSimPlaying(false);
        if (coverBackground != null) coverBackground.pause();
    }

    @Override protected void onResume() {
        super.onResume();
        lastTickAt = SystemClock.uptimeMillis();
        ui.removeCallbacks(ticker);
        ui.postDelayed(ticker, 16);
        if (coverBackground != null) coverBackground.resume();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(ticker);
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
