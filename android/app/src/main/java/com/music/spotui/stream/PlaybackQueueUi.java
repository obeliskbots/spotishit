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

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** Framework component for playback queue ui. */
public final class PlaybackQueueUi {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Object> navigation = new WeakReference<>(null);
    private static PopupWindow notice;
    private PlaybackQueueUi() { }
    public static void bindNav(Object nav) { navigation = new WeakReference<>(nav); }
    private static final class Factory {
        final Object create;
        Factory(Object nav) throws Exception { create = PlaybackReflect.function("Function1", (self, method, args) -> new QueueView((Context) args[0], nav)); }
    }
    public static void compose(Object nav, Object composer, int flags) throws Exception {
        bindNav(nav); PlaybackReflect.call(composer, "startReplaceGroup", 0x714ea632);
        Object remembered = PlaybackReflect.call(composer, "rememberedValue"); Factory factory;
        if (remembered instanceof Factory) { factory = (Factory) remembered; }
        else { factory = new Factory(nav); PlaybackReflect.call(composer, "updateRememberedValue", factory); }
        Object base = PlaybackReflect.field(Class.forName("androidx.compose.ui.Modifier"), "Companion");
        base = PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "fillMaxSize$default", base, 0f, 1, null);
        Object update = PlaybackReflect.function("Function1", (self, method, args) -> { ((QueueView) args[0]).refresh(); return PlaybackReflect.unit(); });
        PlaybackReflect.stat("androidx.compose.ui.viewinterop.AndroidView_androidKt", "AndroidView", factory.create, base, update, composer, 0, 0);
        PlaybackReflect.call(composer, "endReplaceGroup");
    }
    private static Activity activity() {
        try { Object value = ((WeakReference<?>) PlaybackReflect.field(Class.forName("com.music.spotui.stream.PlaybackAccounts"), "foreground")).get(); return value instanceof Activity ? (Activity) value : null; }
        catch (Throwable ignored) { return null; }
    }
    private static int dp(Context context, float value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }
    private static GradientDrawable shape(int color, int radius) { GradientDrawable shape = new GradientDrawable(); shape.setColor(color); shape.setCornerRadius(radius); return shape; }
    private static TextView text(Context context, String value, int size, int color, boolean bold) {
        TextView view = new TextView(context); Lang.setText(view, value); view.setTextSize(size); view.setTextColor(color); view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL)); return view;
    }
    private static String value(Object song, String getter) { return PlaybackArtistsData.string(song, getter); }
    private static void image(ImageView view, Object song) { try { PlaybackReflect.stat("com.music.spotui.play.SearchOverlay", "loadImage", view, value(song, "getCoverUri"), dp(view.getContext(), 64)); } catch (Throwable ignored) { } }
    private static void open(Object nav, String page) {
        try { Object route = PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.ui.navigation.Routes$" + page), "getRoute"); PlaybackReflect.stat("androidx.navigation.NavController", "navigate$default", nav, route, null, null, 6, null); }
        catch (Throwable ignored) { }
    }
    public static void added() {
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(PlaybackQueueUi::added); return; }
        Activity owner = activity(); if (owner == null || owner.isDestroyed() || owner.isFinishing()) { return; }
        try {
            if (notice != null) { notice.dismiss(); }
            LinearLayout body = new LinearLayout(owner); body.setGravity(Gravity.CENTER_VERTICAL); body.setPadding(dp(owner, 16), dp(owner, 6), dp(owner, 8), dp(owner, 6)); body.setBackground(shape(0xff30434b, dp(owner, 14)));
            TextView label = text(owner, "Added to queue", 14, 0xffecf4f7, true); body.addView(label, new LinearLayout.LayoutParams(0, dp(owner, 44), 1)); label.setGravity(Gravity.CENTER_VERTICAL);
            TextView button = text(owner, "Open", 14, ThemeStore.map(0xffc8ecfa), true); button.setGravity(Gravity.CENTER); body.addView(button, new LinearLayout.LayoutParams(dp(owner, 64), dp(owner, 44)));
            PopupWindow popup = new PopupWindow(body, owner.getResources().getDisplayMetrics().widthPixels - dp(owner, 32), ViewGroup.LayoutParams.WRAP_CONTENT, false); popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); popup.setElevation(dp(owner, 8));
            button.setOnClickListener(view -> { popup.dismiss(); Object nav = navigation.get(); if (nav != null) { open(nav, "Queue"); } });
            popup.showAtLocation(owner.getWindow().getDecorView(), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, dp(owner, 128)); notice = popup; MAIN.postDelayed(() -> { if (notice == popup) { popup.dismiss(); notice = null; } }, 3500);
        } catch (Throwable ignored) { }
    }
    private static final class QueueView extends FrameLayout implements PlaybackQueue.Listener {
        final Object nav;
        final LinearLayout body;
        final TextView count;
        final TextView clear;
        final TextView title;
        final TextView artist;
        final TextView play;
        final ImageView artwork;
        final ListView list;
        final TextView empty;
        final TextView undo;
        final Adapter adapter;
        PlaybackQueue.Removal removal;
        PlaybackQueue.Snapshot snapshot;
        String currentSignature = "";
        long dragging;
        float dragY;
        boolean attached;
        boolean dragMoved;
        final Runnable poll = new Runnable() { public void run() { if (attached) { refresh(); MAIN.postDelayed(this, 500); } } };
        QueueView(Context context, Object nav) {
            super(context); this.nav = nav; setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xff243e49, ThemeStore.map(0xff182225), ThemeStore.map(0xff182225)}));
            body = new LinearLayout(context); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(context, 18), dp(context, 14), dp(context, 18), dp(context, 18)); addView(body, new LayoutParams(-1, -1));
            LinearLayout header = new LinearLayout(context); header.setGravity(Gravity.CENTER_VERTICAL); TextView back = text(context, "‹", 36, 0xffecf4f7, false); back.setGravity(Gravity.CENTER); Lang.describe(back, "Back"); header.addView(back, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 52))); back.setOnClickListener(view -> { try { PlaybackReflect.call(nav, "popBackStack"); } catch (Throwable ignored) { } });
            TextView heading = text(context, "Queue", 25, 0xffecf4f7, true); header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1)); count = text(context, "0", 13, ThemeStore.map(0xffc8ecfa), true); count.setGravity(Gravity.CENTER); count.setBackground(shape(0xff35525f, dp(context, 14))); header.addView(count, new LinearLayout.LayoutParams(dp(context, 40), dp(context, 28))); body.addView(header);
            TextView playing = text(context, "NOW PLAYING", 11, 0xffafc6d1, true); playing.setLetterSpacing(0.13f); playing.setPadding(0, dp(context, 22), 0, dp(context, 9)); body.addView(playing);
            LinearLayout card = new LinearLayout(context); card.setGravity(Gravity.CENTER_VERTICAL); card.setPadding(dp(context, 12), dp(context, 12), dp(context, 6), dp(context, 12)); card.setBackground(shape(0xff2a3b43, dp(context, 16)));
            artwork = new ImageView(context); artwork.setScaleType(ImageView.ScaleType.CENTER_CROP); artwork.setBackground(shape(ThemeStore.map(0xff405158), dp(context, 9))); artwork.setClipToOutline(true); card.addView(artwork, new LinearLayout.LayoutParams(dp(context, 62), dp(context, 62)));
            LinearLayout words = new LinearLayout(context); words.setOrientation(LinearLayout.VERTICAL); title = text(context, "Nothing playing", 16, 0xffecf4f7, true); title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END); artist = text(context, "Pick a track to start", 13, 0xffb3c3ca, false); artist.setMaxLines(1); artist.setEllipsize(TextUtils.TruncateAt.END); artist.setPadding(0, dp(context, 6), 0, 0); words.addView(title); words.addView(artist); LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1); wp.setMargins(dp(context, 12), 0, 0, 0); card.addView(words, wp);
            play = text(context, "▶", 22, ThemeStore.map(0xffc8ecfa), true); play.setGravity(Gravity.CENTER); Lang.describe(play, "Play or pause"); card.addView(play, new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48))); play.setOnClickListener(view -> { try { PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.di.SongPlayer"), "togglePlayback"); refresh(); } catch (Throwable ignored) { } });
            artwork.setOnClickListener(view -> open(nav, "Player")); artist.setOnClickListener(view -> { if (snapshot != null && snapshot.current != null) { PlaybackArtists.show(value(snapshot.current, "getSpotifyTrackId"), value(snapshot.current, "getSinger"), null); } }); body.addView(card);
            LinearLayout section = new LinearLayout(context); section.setGravity(Gravity.CENTER_VERTICAL); section.setPadding(0, dp(context, 22), 0, dp(context, 5)); section.addView(text(context, "Next up", 20, 0xffecf4f7, true), new LinearLayout.LayoutParams(0, -2, 1)); clear = text(context, "Clear", 13, ThemeStore.map(0xffc8ecfa), true); clear.setGravity(Gravity.CENTER); section.addView(clear, new LinearLayout.LayoutParams(dp(context, 64), dp(context, 44))); body.addView(section);
            TextView detail = text(context, "Your additions, in the order they'll play", 12, 0xffa8bdc7, false); detail.setPadding(0, 0, 0, dp(context, 12)); body.addView(detail);
            FrameLayout tracks = new FrameLayout(context); body.addView(tracks, new LinearLayout.LayoutParams(-1, 0, 1)); list = new ListView(context); list.setDivider(null); list.setVerticalScrollBarEnabled(false); list.setSelector(new ColorDrawable(0xff30434b)); list.setPadding(0, 0, 0, dp(context, 8)); tracks.addView(list, new LayoutParams(-1, -1));
            empty = text(context, "Your queue is empty\n\nSwipe right on a track or use Add to queue.", 15, 0xffb3c3ca, false); empty.setGravity(Gravity.CENTER); empty.setPadding(dp(context, 22), 0, dp(context, 22), 0); tracks.addView(empty, new LayoutParams(-1, -1));
            adapter = new Adapter(); list.setAdapter(adapter); list.setEmptyView(empty);
            undo = text(context, "Track removed · Undo", 13, ThemeStore.map(0xffc8ecfa), true); undo.setPadding(dp(context, 12), dp(context, 13), dp(context, 12), dp(context, 13)); undo.setBackground(shape(0xff30434b, dp(context, 12))); undo.setVisibility(GONE); body.addView(undo); undo.setOnClickListener(view -> { PlaybackQueue.undo(removal); removal = null; undo.setVisibility(GONE); refresh(); });
            clear.setOnClickListener(view -> { PlaybackQueue.clearManual(); removal = null; undo.setVisibility(GONE); refresh(); }); 
            TextView footer = text(context, "Your playlist continues after the queue.", 12, 0xff8fa8b5, false); footer.setGravity(Gravity.CENTER); footer.setPadding(0, dp(context, 12), 0, 0); body.addView(footer);
            setOnApplyWindowInsetsListener((view, insets) -> { int top = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(android.view.WindowInsets.Type.systemBars()).top : insets.getSystemWindowInsetTop(); int bottom = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom : insets.getSystemWindowInsetBottom(); int[] location = new int[2]; getLocationOnScreen(location); int extraTop = Math.max(0, top - location[1]); int extraBottom = getHeight() > 0 && location[1] + getHeight() <= getResources().getDisplayMetrics().heightPixels - bottom ? 0 : bottom; body.setPadding(dp(context, 18), dp(context, 14) + extraTop, dp(context, 18), dp(context, 18) + extraBottom); return insets; });
        }
        protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; PlaybackQueue.listen(this, true); refresh(); MAIN.postDelayed(poll, 500); post(this::requestApplyInsets); }
        protected void onDetachedFromWindow() { attached = false; PlaybackQueue.listen(this, false); MAIN.removeCallbacks(poll); dragging = 0; super.onDetachedFromWindow(); }
        public void changed() { if (attached) { MAIN.post(this::refresh); } }
        void refresh() {
            snapshot = PlaybackQueue.snapshot(null); Lang.setText(count, String.valueOf(snapshot.pending.size())); clear.setEnabled(!snapshot.pending.isEmpty()); clear.setAlpha(snapshot.pending.isEmpty() ? 0.35f : 1f);
            boolean changed = adapter.entries.size() != snapshot.pending.size(); if (!changed) { for (int i = 0; i < adapter.entries.size(); i++) { if (adapter.entries.get(i).ticket != snapshot.pending.get(i).ticket) { changed = true; break; } } }
            if (changed) { adapter.entries = snapshot.pending; adapter.notifyDataSetChanged(); }
            String signature = value(snapshot.current, "getSpotifyTrackId") + "|" + value(snapshot.current, "getTitle"); if (!signature.equals(currentSignature)) { currentSignature = signature; Lang.setText(title, snapshot.current == null ? "Nothing playing" : value(snapshot.current, "getTitle")); Lang.setText(artist, snapshot.current == null ? "Pick a track to start" : value(snapshot.current, "getSinger")); image(artwork, snapshot.current); }
            try { boolean playing = Boolean.TRUE.equals(PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.di.SongPlayer"), "isPlaying")); Lang.setText(play, playing ? "Ⅱ" : "▶"); Lang.describe(play, playing ? "Pause" : "Play"); } catch (Throwable ignored) { }
        }
        int position(long ticket) { for (int i = 0; i < adapter.entries.size(); i++) { if (adapter.entries.get(i).ticket == ticket) { return i; } } return -1; }
        void remove(long ticket) { removal = PlaybackQueue.removeManual(ticket); if (removal == null) { return; } undo.setVisibility(VISIBLE); PlaybackQueue.Removal latest = removal; MAIN.postDelayed(() -> { if (removal == latest) { removal = null; undo.setVisibility(GONE); } }, 5000); refresh(); }
        void move(long ticket, int target) { if (PlaybackQueue.moveManual(ticket, target)) { PlaybackSwipe.feedback(); refresh(); } }
        void menu(View anchor, long ticket) { PopupMenu menu = new PopupMenu(getContext(), anchor); menu.getMenu().add("Play next"); menu.getMenu().add("Move up"); menu.getMenu().add("Move down"); menu.getMenu().add("Remove"); menu.setOnMenuItemClickListener(item -> { int at = position(ticket); String action = String.valueOf(item.getTitle()); if (action.equals("Play next")) { move(ticket, 0); } else if (action.equals("Move up")) { move(ticket, at - 1); } else if (action.equals("Move down")) { move(ticket, at + 1); } else { remove(ticket); } return true; }); menu.show(); }
        final class Adapter extends BaseAdapter {
            List<PlaybackQueue.Entry> entries = new ArrayList<>();
            public int getCount() { return entries.size(); }
            public Object getItem(int position) { return entries.get(position); }
            public long getItemId(int position) { return entries.get(position).ticket; }
            public boolean hasStableIds() { return true; }
            public View getView(int position, View recycled, ViewGroup parent) {
                Holder holder; LinearLayout row;
                if (recycled instanceof LinearLayout && recycled.getTag() instanceof Holder) { row = (LinearLayout) recycled; holder = (Holder) row.getTag(); }
                else { row = new LinearLayout(getContext()); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(0, dp(getContext(), 10), 0, dp(getContext(), 10)); holder = new Holder(row); row.setTag(holder); }
                PlaybackQueue.Entry entry = entries.get(position); Lang.setText(holder.name, value(entry.song, "getTitle")); Lang.setText(holder.sub, value(entry.song, "getSinger")); image(holder.cover, entry.song); Lang.setText(holder.order, String.valueOf(position + 1));
                row.setOnClickListener(view -> { PlaybackQueue.playManual(entry.ticket); refresh(); }); holder.remove.setOnClickListener(view -> remove(entry.ticket)); Lang.describe(holder.remove, "Remove " + value(entry.song, "getTitle"));
                holder.sub.setOnClickListener(view -> PlaybackArtists.show(value(entry.song, "getSpotifyTrackId"), value(entry.song, "getSinger"), null)); Lang.describe(holder.drag, "Reorder " + value(entry.song, "getTitle")); holder.drag.setOnClickListener(view -> menu(view, entry.ticket));
                holder.drag.setOnTouchListener((view, event) -> { int action = event.getActionMasked(); if (action == MotionEvent.ACTION_DOWN) { dragging = entry.ticket; dragMoved = false; dragY = event.getRawY(); list.requestDisallowInterceptTouchEvent(true); PlaybackSwipe.feedback(); } else if (action == MotionEvent.ACTION_MOVE && dragging != 0 && Math.abs(event.getRawY() - dragY) >= dp(getContext(), 52)) { int from = position(dragging); int to = from + (event.getRawY() > dragY ? 1 : -1); move(dragging, to); dragMoved = true; dragY = event.getRawY(); } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) { dragging = 0; list.requestDisallowInterceptTouchEvent(false); if (action == MotionEvent.ACTION_UP && !dragMoved && Math.abs(event.getRawY() - dragY) < dp(getContext(), 5)) { view.performClick(); } } return true; }); return row;
            }
        }
        final class Holder {
            final ImageView cover;
            final TextView name;
            final TextView sub;
            final TextView order;
            final TextView remove;
            final TextView drag;
            Holder(LinearLayout row) {
                Context context = getContext(); order = text(context, "1", 11, 0xff8fa8b5, false); order.setGravity(Gravity.CENTER); row.addView(order, new LinearLayout.LayoutParams(dp(context, 22), dp(context, 52)));
                cover = new ImageView(context); cover.setScaleType(ImageView.ScaleType.CENTER_CROP); cover.setBackground(shape(ThemeStore.map(0xff405158), dp(context, 7))); cover.setClipToOutline(true); row.addView(cover, new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)));
                LinearLayout words = new LinearLayout(context); words.setOrientation(LinearLayout.VERTICAL); name = text(context, "", 15, 0xffecf4f7, true); name.setMaxLines(1); name.setEllipsize(TextUtils.TruncateAt.END); sub = text(context, "", 12, 0xffb3c3ca, false); sub.setMaxLines(1); sub.setEllipsize(TextUtils.TruncateAt.END); sub.setPadding(0, dp(context, 5), 0, 0); words.addView(name); words.addView(sub); LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1); params.leftMargin = dp(context, 10); row.addView(words, params);
                remove = text(context, "×", 24, 0xffb3c3ca, false); remove.setGravity(Gravity.CENTER); row.addView(remove, new LinearLayout.LayoutParams(dp(context, 38), dp(context, 48))); drag = text(context, "≡", 24, 0xff8fa8b5, false); drag.setGravity(Gravity.CENTER); row.addView(drag, new LinearLayout.LayoutParams(dp(context, 38), dp(context, 48)));
            }
        }
    }
}
