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

package com.music.spotui.stream;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Framework component for playback track info. */
public final class PlaybackTrackInfo {
    static final int SURFACE = 0xff202b2f;
    static final int TEXT = 0xffc8ecfa;
    static final int SUBDUED = 0xff829aa5;
    static final int OUTLINE = 0xff829aa5;
    static final int ACCENT = 0xff1ed760;
    static final int COLLAPSED_CREDITS = 3;
    static final long RETRY_COOLDOWN_MS = 6000L;
    private static Handler main;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(runnable -> { Thread thread = new Thread(runnable, "Spotishit-track-info"); thread.setDaemon(true); return thread; });
    private static final Map<String, Info> CACHE = new LinkedHashMap<String, Info>(16, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Info> item) { return size() > 16; }
    };
    private static Typeface typeface;
    private PlaybackTrackInfo() { }
    private static synchronized Handler main() { if (main == null) { main = new Handler(Looper.getMainLooper()); } return main; }

    static final class Credit {
        final String name;
        final String role;
        final String artistId;
        Credit(String name, String role, String artistId) { this.name = name; this.role = role; this.artistId = artistId; }
    }

    static final class Info {
        String artistId = "";
        String artistName = "";
        String image = "";
        long listeners = -1;
        String biography = "";
        final List<Credit> credits = new ArrayList<>();
        final List<String> sources = new ArrayList<>();
        boolean empty() { return artistId.isEmpty() && credits.isEmpty(); }
    }

    static String listeners(long count) {
        if (count < 0) { return ""; }
        String value;
        if (count >= 1_000_000_000L) { value = compact(count / 1e9) + "B"; }
        else if (count >= 1_000_000L) { value = compact(count / 1e6) + "M"; }
        else if (count >= 1_000L) { value = compact(count / 1e3) + "K"; }
        else { value = String.valueOf(count); }
        return value + (count == 1 ? " monthly listener" : " monthly listeners");
    }

    private static String compact(double value) {
        double rounded = Math.floor(value * 10 + 1e-9) / 10;
        return rounded == Math.floor(rounded) ? String.valueOf((long) rounded) : String.format(Locale.US, "%.1f", rounded);
    }

    static String plain(String html) {
        if (html == null || html.isEmpty()) { return ""; }
        String text = html.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("<[^>]+>", "");
        text = text.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ");
        return text.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    static Info parse(JSONObject data) {
        Info info = new Info();
        JSONObject artist = data.optJSONObject("artistUnion");
        if (artist != null) {
            info.artistId = artist.optString("id", "");
            if (!PlaybackArtistsData.id(info.artistId)) { info.artistId = PlaybackGql.id(artist.optString("uri", ""), "artist"); }
            JSONObject profile = artist.optJSONObject("profile");
            if (profile != null) {
                info.artistName = profile.optString("name", "");
                JSONObject biography = profile.optJSONObject("biography");
                if (biography != null) { info.biography = plain(biography.optString("text", "")); }
            }
            JSONObject stats = artist.optJSONObject("stats");
            if (stats != null && stats.has("monthlyListeners") && !stats.isNull("monthlyListeners")) { info.listeners = stats.optLong("monthlyListeners", -1); }
            JSONObject header = artist.optJSONObject("headerImage");
            info.image = PlaybackGql.image(header == null ? null : header.optJSONObject("data"), 1000);
            JSONObject visuals = artist.optJSONObject("visuals");
            if (info.image.isEmpty() && visuals != null) {
                JSONObject gallery = visuals.optJSONObject("gallery"); JSONArray items = gallery == null ? null : gallery.optJSONArray("items");
                if (items != null && items.length() > 0) { info.image = PlaybackGql.image(items.optJSONObject(0), 1000); }
            }
            if (info.image.isEmpty() && visuals != null) { info.image = PlaybackGql.image(visuals.optJSONObject("avatarImage"), 640); }
        }
        JSONObject track = data.optJSONObject("trackUnion");
        JSONObject trait = track == null ? null : track.optJSONObject("creditsTrait");
        if (trait != null) {
            JSONObject contributors = trait.optJSONObject("contributors"); JSONArray items = contributors == null ? null : contributors.optJSONArray("items");
            java.util.Map<String, Credit> merged = new LinkedHashMap<>();
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i); if (item == null) { continue; }
                String name = item.optString("name", "").trim(); if (name.isEmpty()) { continue; }
                String role = item.optString("role", "").trim();
                String id = PlaybackGql.id(item.optString("uri", ""), "artist");
                String key = id.isEmpty() ? name.toLowerCase(Locale.ROOT) : id;
                Credit previous = merged.get(key);
                if (previous == null) { merged.put(key, new Credit(name, role, id)); }
                else if (!role.isEmpty() && !previous.role.toLowerCase(Locale.ROOT).contains(role.toLowerCase(Locale.ROOT))) {
                    merged.put(key, new Credit(previous.name, previous.role.isEmpty() ? role : previous.role + ", " + role, previous.artistId));
                }
            }
            info.credits.addAll(merged.values());
            JSONObject sources = trait.optJSONObject("sources"); JSONArray list = sources == null ? null : sources.optJSONArray("items");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject source = list.optJSONObject(i); String name = source == null ? "" : source.optString("name", "").trim();
                if (!name.isEmpty()) { info.sources.add(name); }
            }
        }
        return info;
    }

    private static final class Holder extends LinearLayout {
        View lyrics;
        LinearLayout cards;
        String trackId = "";
        String failedTrackId = "";
        long failedAtMs;
        long generation;
        boolean creditsExpanded;
        boolean bioExpanded;
        Holder(Context context) { super(context); setOrientation(VERTICAL); }
    }

    public static Object factory(Object original) {
        try {
            return PlaybackReflect.function("Function1", (self, method, args) -> {
                View lyrics = (View) PlaybackReflect.call(original, "invoke", args[0]);
                try {
                    Context context = (Context) args[0];
                    Holder holder = new Holder(context);
                    if (lyrics.getParent() instanceof ViewGroup) { ((ViewGroup) lyrics.getParent()).removeView(lyrics); }
                    holder.lyrics = lyrics;
                    holder.addView(lyrics, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    holder.cards = new LinearLayout(context); holder.cards.setOrientation(LinearLayout.VERTICAL);
                    holder.addView(holder.cards, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    return holder;
                } catch (Throwable ignored) { return lyrics; }
            });
        } catch (Throwable ignored) { return original; }
    }

    public static Object update(Object original) {
        try {
            String title = String.valueOf(PlaybackReflect.field(original, "title"));
            return PlaybackReflect.function("Function1", (self, method, args) -> {
                Object view = args[0];
                if (view instanceof Holder) {
                    Holder holder = (Holder) view;
                    PlaybackReflect.call(original, "invoke", holder.lyrics);
                    try { refresh(holder, title); } catch (Throwable ignored) { }
                    return PlaybackReflect.unit();
                }
                return PlaybackReflect.call(original, "invoke", view);
            });
        } catch (Throwable ignored) { return original; }
    }

    static String currentTrack(String title) {
        try {
            Object state = PlaybackReflect.field(Class.forName("com.music.spotui.di.SongPlayer"), "boundState");
            if (state == null) { return ""; }
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(state, "getQueue"));
            int songId = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue();
            int index = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongIndex"))).intValue();
            Object song = null;
            if (queue != null && index >= 0 && index < queue.size() && ((Number) PlaybackReflect.call(queue.get(index), "getId")).intValue() == songId) { song = queue.get(index); }
            for (int i = 0; song == null && queue != null && i < queue.size(); i++) {
                if (((Number) PlaybackReflect.call(queue.get(i), "getId")).intValue() == songId) { song = queue.get(i); }
            }
            if (song == null) { return ""; }
            String songTitle = PlaybackArtistsData.string(song, "getTitle");
            if (title != null && !title.isEmpty() && !"null".equals(title) && !songTitle.isEmpty() && !songTitle.equals(title)) { return ""; }
            String url = PlaybackArtistsData.string(song, "getUrl");
            if (url.startsWith("episode:")) { return ""; }
            return PlaybackArtistsData.extractTrackId(PlaybackArtistsData.string(song, "getSpotifyTrackId"), url);
        } catch (Throwable ignored) { return ""; }
    }

    static boolean shouldSkipRetry(String trackId, String failedTrackId, long failedAtMs, long nowMs) {
        return !trackId.isEmpty() && trackId.equals(failedTrackId) && nowMs - failedAtMs < RETRY_COOLDOWN_MS;
    }

    private static void refresh(Holder holder, String title) {
        String trackId = currentTrack(title);
        if (trackId.equals(holder.trackId)) { return; }
        long nowMs = SystemClock.elapsedRealtime();
        if (shouldSkipRetry(trackId, holder.failedTrackId, holder.failedAtMs, nowMs)) { return; }
        if (!trackId.equals(holder.failedTrackId)) {
            holder.failedTrackId = "";
            holder.failedAtMs = 0L;
        }
        holder.trackId = trackId; long generation = ++holder.generation;
        holder.creditsExpanded = false; holder.bioExpanded = false;
        holder.cards.removeAllViews();
        if (trackId.isEmpty()) { return; }
        Info cached; synchronized (CACHE) { cached = CACHE.get(trackId); }
        if (cached != null) { render(holder, cached); return; }
        WORK.execute(() -> {
            Info info = null;
            try {
                List<PlaybackArtistsData.Entry> entries = PlaybackArtistsData.load(trackId);
                String artistId = "";
                for (PlaybackArtistsData.Entry entry : entries) { if (entry.artist()) { artistId = entry.id; break; } }
                if (!artistId.isEmpty()) { info = parse(PlaybackGql.npvArtist(artistId, trackId)); }
            } catch (Throwable error) {
                android.util.Log.w("SpotishitArtists", "track info failed track=" + trackId + " " + PlaybackArtistsData.describe(error));
            }
            final Info loaded = info;
            if (loaded != null && !loaded.empty()) { synchronized (CACHE) { CACHE.put(trackId, loaded); } }
            main().post(() -> {
                if (holder.generation != generation) { return; }
                if (loaded != null && !loaded.empty()) {
                    holder.failedTrackId = "";
                    holder.failedAtMs = 0L;
                    render(holder, loaded);
                } else {
                    holder.failedTrackId = trackId;
                    holder.failedAtMs = SystemClock.elapsedRealtime();
                    holder.trackId = "";
                }
            });
        });
    }

    private static int dp(Context context, float value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }

    private static Typeface font(Context context, boolean bold) {
        if (typeface == null) {
            try { typeface = context.getResources().getFont(com.music.spotui.R.font.montserrat_extrabold); }
            catch (Throwable ignored) { typeface = Typeface.create("sans-serif", Typeface.BOLD); }
        }
        return bold ? typeface : Typeface.create("sans-serif", Typeface.NORMAL);
    }

    private static TextView text(Context context, String value, float size, int color, boolean bold) {
        TextView view = new TextView(context); Lang.setText(view, value); view.setTextSize(size); view.setTextColor(color);
        view.setTypeface(font(context, bold)); view.setIncludeFontPadding(false); return view;
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color); drawable.setCornerRadius(radius); return drawable;
    }

    private static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context); card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(ThemeStore.map(SURFACE), dp(context, 25))); card.setClipToOutline(true);
        return card;
    }

    private static LinearLayout.LayoutParams cardParams(Context context) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(context, 16), 0, dp(context, 16), dp(context, 24)); return params;
    }

    private static final class Ratio extends FrameLayout {
        Ratio(Context context) { super(context); }
        protected void onMeasure(int width, int height) {
            int w = MeasureSpec.getSize(width);
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(Math.round(w * 0.62f), MeasureSpec.EXACTLY));
        }
    }

    private static void load(ImageView view, String url, int width, int height) {
        try {
            ((com.bumptech.glide.RequestBuilder) com.bumptech.glide.Glide.with(view).load(url)
                    .override(Math.max(1, width), Math.max(1, height)).centerCrop()).into(view);
        } catch (Throwable ignored) { }
    }

    private static Method find(Class<?> type, String name, Class<?>... parameters) throws Exception {
        try { Method method = type.getMethod(name, parameters); method.setAccessible(true); return method; }
        catch (NoSuchMethodException error) { com.music.spotui.LookupLog.missingMethod(type, name, parameters.length); throw error; }
    }

    private static TextView follow(Context context, PlaybackArtistsData.Entry entry, java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons) {
        TextView button = text(context, "Follow", 14, ThemeStore.map(TEXT), true); button.setGravity(Gravity.CENTER); button.setMaxLines(1);
        button.setPadding(dp(context, 16), 0, dp(context, 16), 0);
        GradientDrawable outline = round(Color.TRANSPARENT, dp(context, 18)); outline.setStroke(Math.max(1, dp(context, 1)), ThemeStore.map(OUTLINE)); button.setBackground(outline);
        button.setMinWidth(dp(context, 88)); Lang.describe(button, "Follow " + entry.name);
        button.setOnClickListener(view -> {
            boolean save = !Boolean.TRUE.equals(entry.saved); entry.pending = true; entry.revision++;
            for (TextView each : buttons.get(entry)) { each.setEnabled(false); Lang.setText(each, "…"); }
            WORK.execute(() -> {
                boolean success = false; try { success = PlaybackArtistsData.save(entry, save); } catch (Throwable ignored) { }
                final boolean accepted = success;
                main().post(() -> {
                    entry.pending = false;
                    for (TextView each : buttons.get(entry)) { each.setEnabled(true); label(each, entry); }
                    if (!accepted) { Lang.toast(context, "Couldn't update your Spotify library. Try again.", Toast.LENGTH_SHORT).show(); }
                });
            });
        });
        buttons.computeIfAbsent(entry, key -> new ArrayList<>()).add(button);
        if (entry.saved != null) { label(button, entry); }
        return button;
    }

    private static void label(TextView button, PlaybackArtistsData.Entry entry) {
        boolean following = Boolean.TRUE.equals(entry.saved);
        Lang.setText(button, following ? "Following" : "Follow");
        Lang.describe(button, (following ? "Unfollow " : "Follow ") + entry.name);
    }

    private static void render(Holder holder, Info info) {
        Context context = holder.getContext();
        holder.cards.removeAllViews();
        List<PlaybackArtistsData.Entry> follows = new ArrayList<>();
        java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons = new java.util.IdentityHashMap<>();
        if (!info.artistId.isEmpty()) { holder.cards.addView(about(holder, info, follows, buttons), cardParams(context)); }
        List<Credit> combinedCredits = new ArrayList<>(info.credits);
        String extCredit = com.music.spotui.extensions.ExtensionOverlays.creditLineFor(holder.trackId);
        if (extCredit != null && !extCredit.isEmpty()) {
            combinedCredits.add(new Credit("Blocks Demo", extCredit, ""));
        }
        if (!combinedCredits.isEmpty()) {
            Info displayInfo = new Info();
            displayInfo.artistId = info.artistId;
            displayInfo.artistName = info.artistName;
            displayInfo.image = info.image;
            displayInfo.listeners = info.listeners;
            displayInfo.biography = info.biography;
            displayInfo.credits.addAll(combinedCredits);
            displayInfo.sources.addAll(info.sources);
            holder.cards.addView(credits(holder, displayInfo, follows, buttons), cardParams(context));
        }
        if (follows.isEmpty()) { return; }
        long generation = holder.generation;
        WORK.execute(() -> {
            try { PlaybackArtistsData.status(follows); } catch (Throwable ignored) { }
            main().post(() -> {
                if (holder.generation != generation) { return; }
                for (PlaybackArtistsData.Entry entry : follows) { relabel(buttons, entry); }
            });
        });
    }

    private static void relabel(java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons, PlaybackArtistsData.Entry entry) {
        List<TextView> list = buttons.get(entry); if (list == null || entry.pending) { return; }
        for (TextView button : list) { if (button.isEnabled()) { label(button, entry); } }
    }

    private static PlaybackArtistsData.Entry entry(List<PlaybackArtistsData.Entry> follows, String id, String name) {
        for (PlaybackArtistsData.Entry entry : follows) { if (entry.id.equals(id)) { return entry; } }
        PlaybackArtistsData.Entry entry = new PlaybackArtistsData.Entry(id, name, "Artist", "", ""); follows.add(entry); return entry;
    }

    private static View about(Holder holder, Info info, List<PlaybackArtistsData.Entry> follows, java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons) {
        Context context = holder.getContext();
        LinearLayout card = card(context);
        View.OnClickListener open = view -> PlaybackArtists.openArtist(info.artistId, info.artistName);
        if (!info.image.isEmpty()) {
            Ratio frame = new Ratio(context);
            ImageView image = new ImageView(context); image.setScaleType(ImageView.ScaleType.CENTER_CROP); image.setBackgroundColor(ThemeStore.map(0xff2b363a));
            Lang.describe(image, info.artistName);
            frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View shade = new View(context);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x99000000, 0x00000000}));
            frame.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 72), Gravity.TOP));
            TextView heading = text(context, "About the artist", 16, Color.WHITE, true);
            heading.setShadowLayer(dp(context, 4), 0, 0, 0x80000000);
            FrameLayout.LayoutParams headingParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            headingParams.setMargins(dp(context, 16), dp(context, 16), dp(context, 16), 0);
            frame.addView(heading, headingParams);
            frame.setOnClickListener(open);
            card.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            int width = context.getResources().getDisplayMetrics().widthPixels - dp(context, 32);
            image.post(() -> load(image, info.image, image.getWidth() > 0 ? image.getWidth() : width, image.getHeight() > 0 ? image.getHeight() : Math.round(width * 0.62f)));
        } else {
            TextView heading = text(context, "About the artist", 16, ThemeStore.map(TEXT), true);
            heading.setPadding(dp(context, 16), dp(context, 16), dp(context, 16), 0);
            card.addView(heading);
        }
        LinearLayout body = new LinearLayout(context); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 20));
        LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(context); words.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(context, info.artistName, 20, ThemeStore.map(TEXT), true); name.setMaxLines(2); name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        String count = listeners(info.listeners);
        if (!count.isEmpty()) {
            TextView listeners = text(context, count, 14, ThemeStore.map(SUBDUED), false); listeners.setPadding(0, dp(context, 6), 0, 0); words.addView(listeners);
        }
        words.setOnClickListener(open);
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        PlaybackArtistsData.Entry artist = entry(follows, info.artistId, info.artistName);
        TextView button = follow(context, artist, buttons);
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 36));
        buttonParams.setMargins(dp(context, 12), 0, 0, 0);
        row.addView(button, buttonParams);
        body.addView(row);
        if (!info.biography.isEmpty()) {
            TextView bio = text(context, info.biography, 14, ThemeStore.map(SUBDUED), false); bio.setLineSpacing(dp(context, 3), 1f);
            bio.setPadding(0, dp(context, 14), 0, 0);
            TextView more = text(context, "see more", 14, ThemeStore.map(TEXT), true); more.setPadding(0, dp(context, 6), 0, 0);
            Runnable apply = () -> {
                bio.setMaxLines(holder.bioExpanded ? Integer.MAX_VALUE : 3);
                bio.setEllipsize(holder.bioExpanded ? null : TextUtils.TruncateAt.END);
                Lang.setText(more, holder.bioExpanded ? "see less" : "see more");
            };
            apply.run();
            View.OnClickListener toggle = view -> { holder.bioExpanded = !holder.bioExpanded; apply.run(); };
            bio.setOnClickListener(toggle); more.setOnClickListener(toggle);
            body.addView(bio); body.addView(more);
            bio.post(() -> {
                if (holder.bioExpanded || bio.getLayout() == null) { return; }
                int lines = bio.getLayout().getLineCount();
                boolean clipped = lines > 0 && bio.getLayout().getEllipsisCount(lines - 1) > 0;
                more.setVisibility(clipped ? View.VISIBLE : View.GONE);
            });
        }
        card.addView(body);
        return card;
    }

    private static View credits(Holder holder, Info info, List<PlaybackArtistsData.Entry> follows, java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons) {
        Context context = holder.getContext();
        LinearLayout card = card(context);
        card.setPadding(dp(context, 16), dp(context, 18), dp(context, 16), dp(context, 12));
        LinearLayout header = new LinearLayout(context); header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text(context, "Credits", 18, ThemeStore.map(TEXT), true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView all = text(context, "Show all", 14, ACCENT, true); all.setPadding(dp(context, 8), dp(context, 8), 0, dp(context, 8));
        boolean expandable = info.credits.size() > COLLAPSED_CREDITS;
        all.setVisibility(expandable ? View.VISIBLE : View.GONE);
        header.addView(all);
        card.addView(header);
        LinearLayout rows = new LinearLayout(context); rows.setOrientation(LinearLayout.VERTICAL);
        card.addView(rows);
        Runnable fill = () -> {
            for (int i = 0; i < rows.getChildCount(); i++) { forget(buttons, rows.getChildAt(i)); }
            rows.removeAllViews();
            int shown = holder.creditsExpanded ? info.credits.size() : Math.min(COLLAPSED_CREDITS, info.credits.size());
            for (int i = 0; i < shown; i++) { rows.addView(credit(context, info.credits.get(i), follows, buttons)); }
            if (holder.creditsExpanded && !info.sources.isEmpty()) {
                TextView source = text(context, "Source: " + String.join(", ", info.sources), 13, ThemeStore.map(SUBDUED), false);
                source.setPadding(0, dp(context, 10), 0, dp(context, 6)); rows.addView(source);
            }
            Lang.setText(all, holder.creditsExpanded ? "Show less" : "Show all");
        };
        fill.run();
        all.setOnClickListener(view -> { holder.creditsExpanded = !holder.creditsExpanded; fill.run(); });
        return card;
    }

    private static void forget(java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons, View row) {
        if (!(row instanceof ViewGroup)) { return; }
        ViewGroup group = (ViewGroup) row;
        for (int i = 0; i < group.getChildCount(); i++) { View child = group.getChildAt(i); for (List<TextView> list : buttons.values()) { list.remove(child); } }
    }

    private static View credit(Context context, Credit credit, List<PlaybackArtistsData.Entry> follows, java.util.Map<PlaybackArtistsData.Entry, List<TextView>> buttons) {
        LinearLayout row = new LinearLayout(context); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(context, 12), 0, dp(context, 12)); row.setMinimumHeight(dp(context, 64));
        LinearLayout words = new LinearLayout(context); words.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(context, credit.name, 16, ThemeStore.map(TEXT), false); name.setMaxLines(1); name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        if (!credit.role.isEmpty()) {
            TextView role = text(context, credit.role, 14, ThemeStore.map(SUBDUED), false); role.setMaxLines(2); role.setEllipsize(TextUtils.TruncateAt.END);
            role.setPadding(0, dp(context, 5), 0, 0); words.addView(role);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!credit.artistId.isEmpty()) {
            words.setOnClickListener(view -> PlaybackArtists.openArtist(credit.artistId, credit.name));
            PlaybackArtistsData.Entry entry = entry(follows, credit.artistId, credit.name);
            TextView button = follow(context, entry, buttons);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 36));
            params.setMargins(dp(context, 12), 0, 0, 0);
            row.addView(button, params);
        }
        return row;
    }
}
