/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.dj;

import android.app.AlertDialog;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.function.Consumer;
import com.music.spotui.stream.Lang;

/** Organizes the DJ's mixing, voice, and AI connection settings into separate pages. */
final class DjSettingsPage {
    private final DjKit k;
    private final DjEngine engine;
    private final DjSettings s;
    private Dialog dialog;
    private TextView voiceStatus;
    private TextView voicePick;
    private TextView engineButton;
    private TextView packStatus;
    private TextView packButton;
    private boolean downloading;

    DjSettingsPage(DjKit kit, DjEngine engine) {
        this.k = kit;
        this.engine = engine;
        this.s = engine.settings;
    }

    void show() {
        LinearLayout root = body();
        addCategory(root, "Mixing", "New discoveries, explicit songs, and your taste profile", this::mixSection);
        addCategory(root, "DJ voice", "When the DJ speaks and how it sounds", this::voiceSection);
        addCategory(root, "AI connection", "API key, provider, and models", this::aiSection);
        k.page("DJ settings", null, root, null).show();
    }

    private LinearLayout body() {
        LinearLayout root = k.column();
        root.setPadding(k.dp(20), k.dp(16), k.dp(20), k.dp(24));
        return root;
    }

    private void addCategory(LinearLayout root, String title, String description, Consumer<LinearLayout> build) {
        LinearLayout row = k.row();
        row.setPadding(k.dp(16), k.dp(15), k.dp(16), k.dp(15));
        k.action(row, k.stroke(k.card, k.outline, 22));
        LinearLayout copy = k.column();
        copy.addView(k.bold(title, 17, k.text));
        copy.addView(k.plain(description, 13, k.muted), k.wide(3));
        row.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView arrow = k.plain("›", 27, k.accent);
        arrow.setPadding(k.dp(10), 0, 0, 0);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(arrow);
        Lang.describe(row, title + ". " + description);
        copy.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        row.setOnClickListener(v -> {
            LinearLayout content = body();
            dialog = k.page(title, null, content, null);
            build.accept(content);
            dialog.show();
        });
        root.addView(row, k.wide(root.getChildCount() == 0 ? 0 : 10));
    }

    private void toast(String value) {
        Lang.toast(k.activity, value, Toast.LENGTH_LONG).show();
    }

    private void voiceSection(LinearLayout root) {
        LinearLayout card = k.card();
        Switch talk = k.toggle(card, "DJ speaks between sets", s.voice());
        LinearLayout timing = k.column();
        String[] options = {"Never", "Sometimes", "Every set"};
        int selected = Math.max(0, Math.min(s.talk(), options.length - 1));
        timing.addView(k.plain("How often", 13, k.muted));
        TextView frequency = k.button(options[selected] + "  ›", k.raised, k.text);
        frequency.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        timing.addView(frequency, k.wide(4));
        frequency.setOnClickListener(v -> {
            String[] translated = new String[options.length];
            for (int i = 0; i < options.length; i++) {
                translated[i] = Lang.t(options[i]);
            }
            Lang.title(new AlertDialog.Builder(k.activity), "How often the DJ speaks")
                    .setSingleChoiceItems(translated, s.talk(), (d, which) -> {
                        s.put("talk", which);
                        Lang.setText(frequency, options[which] + "  ›");
                        d.dismiss();
                    }).show();
        });
        Switch pause = k.toggle(timing, "Pause music while the DJ speaks", s.breakMode());
        pause.setOnCheckedChangeListener((b, on) -> s.put("breakMode", on));
        timing.setVisibility(s.voice() ? View.VISIBLE : View.GONE);
        card.addView(timing, k.wide(8));
        talk.setOnCheckedChangeListener((b, on) -> {
            s.put("voice", on);
            if (on) {
                k.reveal(timing);
            } else {
                timing.setVisibility(View.GONE);
            }
        });
        root.addView(card);

        root.addView(k.section("Voice and preview"));
        LinearLayout voice = k.card();
        voice.addView(k.plain("Voice engine", 13, k.muted));
        engineButton = k.button(engineLabel(), k.raised, k.text);
        engineButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        voice.addView(engineButton, k.wide(4));
        engineButton.setOnClickListener(v -> pickEngine());
        packStatus = k.plain("", 13, k.muted);
        packStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        voice.addView(packStatus, k.wide(8));
        packButton = k.button("Download voice", k.raised, k.text);
        voice.addView(packButton, k.wide(8));
        packButton.setOnClickListener(v -> packAction());
        voicePick = k.button(label(), k.raised, k.text);
        voicePick.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        voice.addView(voicePick, k.wide(8));
        voicePick.setOnClickListener(v -> pickVoice());
        refreshEngine();
        TextView test = k.button("Preview voice", DjKit.RED, 0xffffffff);
        voice.addView(test, k.wide(10));
        voiceStatus = k.plain("", 13, k.muted);
        voiceStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        voiceStatus.setVisibility(View.GONE);
        voice.addView(voiceStatus, k.wide(8));
        test.setOnClickListener(v -> preview());
        TextView speed = k.plain("Voice speed", 13, k.muted);
        voice.addView(speed, k.wide(16));
        SeekBar rate = k.slider();
        rate.setId(View.generateViewId());
        speed.setLabelFor(rate.getId());
        rate.setProgress(Math.round((s.speechRate() - 0.7f) / 0.8f * 100));
        rate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    s.put("rate", 0.7f + 0.8f * progress / 100f);
                }
            }

            public void onStartTrackingTouch(SeekBar bar) {
            }

            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        voice.addView(rate, k.wide(2));
        root.addView(voice);
    }

    private String label() {
        return DjOfflineVoice.NAMES[s.localVoice()] + "  ›";
    }

    private void pickVoice() {
        Lang.title(new AlertDialog.Builder(k.activity), "DJ voice")
                .setSingleChoiceItems(DjOfflineVoice.NAMES, s.localVoice(), (d, which) -> {
                    s.put("localVoice", which);
                    Lang.setText(voicePick, label());
                    d.dismiss();
                    preview();
                }).show();
    }

    private String engineLabel() {
        return (s.voiceEngine() == DjSettings.ENGINE_PHONE ? "Phone voice" : "KittenTTS 2 Pico") + "  ›";
    }

    private void pickEngine() {
        String[] names = {Lang.t("KittenTTS 2 Pico (on device, English)"), Lang.t("Phone voice (Android text-to-speech)")};
        Lang.title(new AlertDialog.Builder(k.activity), "Voice engine")
                .setSingleChoiceItems(names, s.voiceEngine(), (d, which) -> {
                    s.put("voiceEngine", which);
                    d.dismiss();
                    refreshEngine();
                }).show();
    }

    /** Shows the KittenTTS pack state and the voice picker for the selected engine. */
    private void refreshEngine() {
        Lang.setText(engineButton, engineLabel());
        boolean kitten = s.voiceEngine() == DjSettings.ENGINE_KITTEN;
        boolean classes = DjVoicePack.runtimeClassesPresent();
        boolean ready = DjOfflineVoice.isAvailable(k.activity);
        voicePick.setVisibility(kitten && ready ? View.VISIBLE : View.GONE);
        packStatus.setVisibility(kitten ? View.VISIBLE : View.GONE);
        packButton.setVisibility(View.GONE);
        if (!kitten || downloading) {
            return;
        }
        packStatus.setTextColor(k.muted);
        if (ready && DjVoicePack.bundledRuntime(k.activity)) {
            Lang.setText(packStatus, "Included with this build.");
        } else if (ready) {
            Lang.setText(packStatus, "Voice pack installed · " + megabytes(DjVoicePack.installedBytes(k.activity)) + ".");
            Lang.setText(packButton, "Remove voice pack");
            packButton.setVisibility(View.VISIBLE);
        } else if (!classes || DjVoicePack.abi() == null) {
            Lang.setText(packStatus, "KittenTTS is not available on this device. The phone voice is used instead.");
        } else {
            Lang.setText(packStatus, "Not downloaded yet. The phone voice is used until you download it.");
            Lang.setText(packButton, "Download voice · " + megabytes(DjVoicePack.downloadSize()));
            packButton.setVisibility(View.VISIBLE);
        }
    }

    private static String megabytes(long bytes) {
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private void packAction() {
        if (downloading) {
            return;
        }
        if (DjOfflineVoice.isAvailable(k.activity)) {
            DjVoicePack.remove(k.activity);
            toast("Voice pack removed. The phone voice is used until you download it again.");
            refreshEngine();
            return;
        }
        downloading = true;
        packButton.setVisibility(View.GONE);
        packStatus.setTextColor(k.muted);
        Lang.setText(packStatus, "Downloading voice pack…");
        Dialog page = dialog;
        android.content.Context app = k.activity.getApplicationContext();
        Thread worker = new Thread(() -> {
            String failure = null;
            try {
                DjVoicePack.download(app, (done, total) -> k.activity.runOnUiThread(() -> {
                    if (page.isShowing()) {
                        Lang.setText(packStatus, "Downloading voice pack… " + (int) (done * 100 / Math.max(1, total)) + "%");
                    }
                }));
            } catch (Exception error) {
                android.util.Log.w(DjSource.TAG, "DJ voice pack download failed", error);
                failure = error.getMessage();
            }
            String message = failure;
            k.activity.runOnUiThread(() -> {
                downloading = false;
                if (!page.isShowing()) {
                    return;
                }
                refreshEngine();
                if (message != null) {
                    packStatus.setTextColor(k.accent);
                    Lang.setText(packStatus, "Couldn’t download the voice pack. Check your connection and try again.");
                    packButton.setVisibility(View.VISIBLE);
                } else {
                    toast("KittenTTS voice is ready.");
                }
            });
        }, "dj-voice-download");
        worker.start();
    }

    private void preview() {
        Dialog page = dialog;
        TextView feedback = voiceStatus;
        feedback.setVisibility(View.VISIBLE);
        boolean kitten = DjVoice.usesKitten(k.activity, s);
        feedback.setTextColor(k.muted);
        Lang.setText(feedback, "Preparing a voice preview…");
        String name = DjEngine.listenerName();
        final String line = "[cheerful] Hey" + (name.length() > 0 ? " " + name : "")
                + ", it's your Spotishit DJ. Let's find something to play.";
        engine.runAi(() -> {
            java.io.File out = new java.io.File(engine.store.file("voice"), "preview_" + System.currentTimeMillis() % 1000 + ".wav");
            boolean ok = DjVoice.render(k.activity, s, line, out);
            k.activity.runOnUiThread(() -> {
                if (!page.isShowing()) {
                    return;
                }
                Lang.setText(feedback, ok ? (kitten ? "Playing KittenTTS preview." : "Playing phone voice preview.")
                        : "Couldn’t render the DJ voice. Check that a text-to-speech engine is installed.");
                feedback.setTextColor(ok ? k.muted : k.accent);
                if (ok) {
                    DjVoice.play(out, null);
                }
            });
        });
    }

    private void aiSection(LinearLayout root) {
        Dialog page = dialog;
        LinearLayout card = k.card();
        card.addView(k.plain("Connect an AI provider for music suggestions and DJ scripts. Voice audio is generated on this device. The DJ can also make mixes using your listening history.", 14, k.muted));
        final EditText key = k.field(card, "API key", "", true);
        Lang.setHint(key, s.hasKey() ? "Saved · enter a new key to replace it" : "Enter your provider key");

        LinearLayout advanced = k.column();
        advanced.setVisibility(View.GONE);
        TextView settings = k.button("Provider and models", k.raised, k.text);
        k.disclosureState(settings, "Provider and models", false);
        settings.setOnClickListener(v -> {
            boolean open = advanced.getVisibility() != View.VISIBLE;
            if (open) {
                k.reveal(advanced);
            } else {
                advanced.setVisibility(View.GONE);
            }
            k.disclosureState(settings, "Provider and models", open);
        });
        card.addView(settings, k.wide(12));
        card.addView(advanced);
        advanced.addView(k.plain("Use Groq or another OpenAI-compatible endpoint. Only a summary of your taste is sent.", 13, k.muted), k.wide(10));
        final EditText base = k.field(advanced, "Endpoint", s.base(), false);
        final EditText model = k.field(advanced, "Main model", s.model(), false);
        final EditText fast = k.field(advanced, "Faster model for DJ talk", s.prefsFast(), false);
        Lang.setHint(fast, "Use main model");
        TextView models = k.button("Save & browse models", k.raised, k.text);
        advanced.addView(models, k.wide(12));

        TextView save = k.button("Save connection", DjKit.RED, 0xffffffff);
        TextView test = k.button("Save & test connection", k.raised, k.text);
        card.addView(save, k.wide(16));
        card.addView(test, k.wide(8));
        TextView feedback = k.plain("", 13, k.accent);
        feedback.setVisibility(View.GONE);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(feedback, k.wide(8));

        Consumer<String> showFeedback = message -> {
            feedback.setVisibility(View.VISIBLE);
            Lang.setText(feedback, message);
        };
        java.util.function.BooleanSupplier persist = () -> {
            String value = key.getText().toString().trim();
            if (!value.isEmpty() && !s.setKey(value)) {
                showFeedback.accept("Couldn’t store the key securely. Please try again.");
                return false;
            }
            if (!value.isEmpty()) {
                key.setText("");
                Lang.setHint(key, "Saved · enter a new key to replace it");
            }
            s.put("base", base.getText().toString().trim());
            s.put("model", model.getText().toString().trim());
            s.put("fastModel", fast.getText().toString().trim());
            DjLlm.MISSING.clear();
                return true;
        };
        save.setOnClickListener(v -> {
            if (persist.getAsBoolean()) {
                showFeedback.accept("Connection settings saved.");
                engine.refreshAll();
            }
        });
        test.setOnClickListener(v -> {
            if (!persist.getAsBoolean()) {
                return;
            }
            showFeedback.accept("Testing connection…");
            test.setEnabled(false);
            engine.runAi(() -> {
                String result;
                try {
                    DjLlm llm = new DjLlm(s);
                    llm.chat(llm.fastModel, "Reply with exactly one word: ready", "ping", false, 20, 0);
                    result = "Connected · " + llm.fastModel;
                } catch (Throwable error) {
                    result = "Connection failed · " + DjLlm.brief(String.valueOf(error.getMessage()));
                }
                String shown = result;
                k.activity.runOnUiThread(() -> {
                    if (page.isShowing()) {
                        test.setEnabled(true);
                        showFeedback.accept(shown);
                    }
                });
            });
        });
        models.setOnClickListener(v -> {
            if (!persist.getAsBoolean()) {
                return;
            }
            models.setEnabled(false);
            showFeedback.accept("Loading models…");
            engine.runAi(() -> {
                try {
                    List<String> available = new DjLlm(s).models();
                    k.activity.runOnUiThread(() -> {
                        if (!page.isShowing()) {
                            return;
                        }
                        models.setEnabled(true);
                        showFeedback.accept(available.isEmpty() ? "No models listed." : "Connection settings saved.");
                        if (!available.isEmpty()) {
                            String[] items = available.toArray(new String[0]);
                            Lang.title(new AlertDialog.Builder(k.activity), "Choose main model").setItems(items, (d, which) -> {
                                model.setText(items[which]);
                                s.put("model", items[which]);
                                DjLlm.MISSING.clear();
                                showFeedback.accept("Main model saved.");
                            }).show();
                        }
                    });
                } catch (Throwable error) {
                    k.activity.runOnUiThread(() -> {
                        if (page.isShowing()) {
                            models.setEnabled(true);
                            showFeedback.accept("Couldn’t load models · " + DjLlm.brief(String.valueOf(error.getMessage())));
                        }
                    });
                }
            });
        });
        root.addView(card);
    }

    private void mixSection(LinearLayout root) {
        LinearLayout card = k.card();
        Switch ai = k.toggle(card, "Let AI suggest new songs", s.aiCurate());
        ai.setOnCheckedChangeListener((b, on) -> s.put("aiCurate", on));
        Switch explicit = k.toggle(card, "Allow explicit songs", s.explicitOk());
        explicit.setOnCheckedChangeListener((b, on) -> s.put("explicit", on));
        root.addView(card);
        root.addView(k.section("Taste profile"));
        LinearLayout taste = k.card();
        taste.addView(k.plain("Refresh what the DJ has learned from your listening history.", 14, k.muted));
        TextView refresh = k.button("Rebuild taste profile", k.raised, k.text);
        refresh.setOnClickListener(v -> {
            engine.refreshAll();
            toast("Rebuilding your taste profile in the background");
        });
        taste.addView(refresh, k.wide(10));
        root.addView(taste);
    }
}
