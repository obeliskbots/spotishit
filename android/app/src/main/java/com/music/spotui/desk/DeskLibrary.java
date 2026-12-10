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

package com.music.spotui.desk;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import com.music.spotui.dj.DjUi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import kotlin.jvm.functions.Function1;

final class DeskLibrary extends LinearLayout {
    private final Object vm;
    private final LinearLayout heading;
    private final LinearLayout filters;
    private final LinearLayout tools;
    private final TextView title;
    private final TextView sort;
    private final EditText search;
    private final ImageView collapse;
    private final ImageView previous;
    private final ImageView next;
    private final HorizontalScrollView scroller;
    private final ListView list;
    private final GridView grid;
    private final TextView empty;
    private final Rows adapter = new Rows();
    private final ArrayList<Item> all = new ArrayList<Item>();
    private final ArrayList<Item> visible = new ArrayList<Item>();
    private Object lastEntries;
    private Object lastArtists;
    private int filter;
    private int order;
    private int mode;
    private boolean rail;

    DeskLibrary(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(DeskKit.card);
        vm = Desk.viewModel("com.music.spotui.ui.viewmodel.LibraryViewModel");
        order = c.getSharedPreferences("spotishit_desk", 0).getInt("library_sort", 0);
        mode = c.getSharedPreferences("spotishit_desk", 0).getInt("library_view", 1);
        heading = row(c);
        heading.setPadding(DeskKit.dp(8), DeskKit.dp(4), DeskKit.dp(8), 0);
        collapse = button(c, heading, DeskIcons.LIBRARY_CLOSE, "Collapse your library", new Runnable() {
            public void run() { Desk.collapseLibrary(!rail); }
        });
        collapse.setOnHoverListener(new View.OnHoverListener() {
            public boolean onHover(View v, MotionEvent event) {
                if (rail && event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER) Desk.collapseLibrary(false);
                return false;
            }
        });
        title = DeskKit.label(c, 14, DeskKit.text, DeskKit.bold);
        com.music.spotui.stream.Lang.setText(title, "Your Library");
        heading.addView(title, new LayoutParams(0, DeskKit.dp(36), 1f));
        title.setGravity(Gravity.CENTER_VERTICAL);
        button(c, heading, DeskIcons.PLUS, "Create playlist", new Runnable() {
            public void run() { createPlaylist(); }
        });
        addView(heading, new LayoutParams(LayoutParams.MATCH_PARENT, DeskKit.dp(44)));
        filters = row(c);
        previous = DeskKit.icon(c, DeskIcons.BACK, DeskKit.text, 28, 16);
        next = DeskKit.icon(c, DeskIcons.FORWARD, DeskKit.text, 28, 16);
        com.music.spotui.stream.Lang.describe(previous, "Previous library filters");
        com.music.spotui.stream.Lang.describe(next, "More library filters");
        previous.setOnClickListener(v -> scrollerScroll(-1));
        next.setOnClickListener(v -> scrollerScroll(1));
        filters.addView(previous, new LayoutParams(DeskKit.dp(28), DeskKit.dp(32)));
        scroller = new HorizontalScrollView(c);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = row(c);
        String[] labels = {"All", "Playlists", "Albums", "Artists"};
        for (int i = 0; i < labels.length; i++) {
            final int value = i;
            TextView chip = DeskKit.label(c, 12, DeskKit.text, DeskKit.bold);
            com.music.spotui.stream.Lang.setText(chip, labels[i]);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(DeskKit.dp(12), 0, DeskKit.dp(12), 0);
            chip.setBackground(DeskKit.ripple(DeskKit.round(DeskKit.raised, 14), 14));
            chip.setFocusable(true);
            chip.setOnClickListener(v -> {
                filter = value;
                for (int j = 0; j < chips.getChildCount(); j++) chips.getChildAt(j).setAlpha(j == value ? 1f : 0.65f);
                rebuild();
            });
            LayoutParams cp = new LayoutParams(LayoutParams.WRAP_CONTENT, DeskKit.dp(28));
            cp.setMargins(0, 0, DeskKit.dp(6), 0);
            chips.addView(chip, cp);
        }
        scroller.addView(chips);
        scroller.setFadingEdgeLength(DeskKit.dp(20));
        scroller.setHorizontalFadingEdgeEnabled(true);
        scroller.getViewTreeObserver().addOnScrollChangedListener(() -> arrows());
        scroller.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> arrows());
        filters.addView(scroller, new LayoutParams(0, DeskKit.dp(32), 1f));
        filters.addView(next, new LayoutParams(DeskKit.dp(28), DeskKit.dp(32)));
        addView(filters, new LayoutParams(LayoutParams.MATCH_PARENT, DeskKit.dp(38)));
        tools = row(c);
        tools.setPadding(DeskKit.dp(8), 0, DeskKit.dp(8), 0);
        button(c, tools, DeskIcons.SEARCH, "Search your library", new Runnable() {
            public void run() {
                boolean show = search.getVisibility() != VISIBLE;
                search.setVisibility(show ? VISIBLE : GONE);
                if (show) search.requestFocus(); else search.setText("");
            }
        });
        search = new EditText(c);
        search.setSingleLine(true);
        search.setTextSize(12);
        search.setTextColor(DeskKit.text);
        search.setHintTextColor(DeskKit.sub);
        com.music.spotui.stream.Lang.setHint(search, "Search your library");
        search.setPadding(DeskKit.dp(8), 0, DeskKit.dp(8), 0);
        search.setBackground(DeskKit.round(DeskKit.raised, 4));
        search.setVisibility(GONE);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) { rebuild(); }
            public void afterTextChanged(Editable s) {}
        });
        tools.addView(search, new LayoutParams(0, DeskKit.dp(30), 1f));
        sort = DeskKit.label(c, 12, DeskKit.sub, DeskKit.regular);
        sort.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        sort.setPadding(DeskKit.dp(8), 0, DeskKit.dp(8), 0);
        com.music.spotui.stream.Lang.describe(sort, "Library sort and view");
        sort.setBackground(DeskKit.ripple(4));
        sort.setFocusable(true);
        sort.setOnClickListener(v -> sortMenu());
        tools.addView(sort, new LayoutParams(0, DeskKit.dp(36), 1f));
        addView(tools, new LayoutParams(LayoutParams.MATCH_PARENT, DeskKit.dp(38)));
        FrameLayout body = new FrameLayout(c);
        list = new ListView(c);
        list.setDivider(null);
        list.setCacheColorHint(0);
        list.setSelector(DeskKit.round(DeskKit.alpha(DeskKit.text,0.06f),6));
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,position,id) -> open(visible.get(position)));
        grid = new GridView(c);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(DeskKit.dp(112));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setAdapter(adapter);
        grid.setSelector(DeskKit.round(DeskKit.alpha(DeskKit.text,0.06f),6));
        grid.setOnItemClickListener((parent,v,position,id) -> open(visible.get(position)));
        body.addView(list, new FrameLayout.LayoutParams(-1,-1));
        body.addView(grid, new FrameLayout.LayoutParams(-1,-1));
        empty = DeskKit.label(c, 12, DeskKit.sub, DeskKit.regular);
        empty.setGravity(Gravity.CENTER);
        empty.setSingleLine(false);
        empty.setOnClickListener(v -> { DeskKit.call(vm, "refresh"); update(); });
        body.addView(empty, new FrameLayout.LayoutParams(-1,-1));
        addView(body, new LayoutParams(-1,0,1f));
        DeskKit.call(vm, "refreshIfStale");
        update();
    }

    private static LinearLayout row(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private static ImageView button(Context c, LinearLayout parent, int icon, String name, final Runnable action) {
        ImageView view = DeskKit.icon(c, icon, DeskKit.sub, 32, 18);
        com.music.spotui.stream.Lang.describe(view, name);
        view.setTooltipText(name);
        view.setOnClickListener(v -> action.run());
        parent.addView(view, new LayoutParams(DeskKit.dp(32), DeskKit.dp(36)));
        return view;
    }

    private void arrows() {
        previous.setEnabled(scroller.canScrollHorizontally(-1));
        previous.setAlpha(previous.isEnabled() ? 1f : 0.18f);
        next.setEnabled(scroller.canScrollHorizontally(1));
        next.setAlpha(next.isEnabled() ? 1f : 0.18f);
    }

    private void scrollerScroll(int direction) { scroller.smoothScrollBy(direction * DeskKit.dp(150), 0); }

    void rail(boolean value) {
        if (rail == value) return;
        rail = value;
        title.setVisibility(value ? GONE : VISIBLE);
        filters.setVisibility(value ? GONE : VISIBLE);
        tools.setVisibility(value ? GONE : VISIBLE);
        heading.setOrientation(value?VERTICAL:HORIZONTAL);
        heading.setGravity(value?Gravity.CENTER_HORIZONTAL:Gravity.CENTER_VERTICAL);
        ViewGroup.LayoutParams hp=heading.getLayoutParams();hp.height=DeskKit.dp(value?84:44);heading.setLayoutParams(hp);
        com.music.spotui.stream.Lang.describe(collapse, value ? "Open your library" : "Collapse your library");
        collapse.setTooltipText(collapse.getContentDescription());
        collapse.setImageDrawable(new DeskIcons(value?DeskIcons.LIBRARY_OPEN:DeskIcons.LIBRARY_CLOSE,DeskKit.sub,DeskKit.dp(18)));
        adapter.notifyDataSetChanged();
        viewMode();
    }

    void update() {
        Object entries = DeskKit.value(DeskKit.call(vm, "getEntries"));
        Object artists = DeskKit.value(DeskKit.call(vm, "getFollowedArtists"));
        if (entries == lastEntries && artists == lastArtists) return;
        lastEntries = entries;
        lastArtists = artists;
        Object data = DeskKit.call(entries, "getData");
        if (!(data instanceof List)) data = entries;
        if (data instanceof List) {
            all.clear();
            for (Object item : (List<?>) data) all.add(new Item(item, false));
            Object dj = DjUi.libraryEntry();
            if (dj != null) all.add(Math.min(2, all.size()), new Item(dj, false));
            if (artists instanceof List) for (Object item : (List<?>) artists) all.add(new Item(item, true));
        }
        rebuild();
    }

    private void rebuild() {
        if (search == null) return;
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        visible.clear();
        for (Item item : all) {
            boolean match = filter == 0 || filter == 1 && !item.artist && !item.album || filter == 2 && item.album || filter == 3 && item.artist;
            if (match && (item.name + " " + item.subtitle).toLowerCase(Locale.ROOT).contains(query)) visible.add(item);
        }
        if (order != 1) Collections.sort(visible, new Comparator<Item>() {
            public int compare(Item a, Item b) {
                if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
                if(order==0)return Long.compare(b.recent,a.recent);
                return (order == 3 ? a.subtitle : a.name).compareToIgnoreCase(order == 3 ? b.subtitle : b.name);
            }
        });
        empty.setVisibility(visible.isEmpty() ? VISIBLE : GONE);
        com.music.spotui.stream.Lang.setText(empty, all.isEmpty() ? "Loading your library\u2026\nClick to refresh" : "No library matches");
        com.music.spotui.stream.Lang.setText(sort, new String[]{"Recents", "Recently added", "Alphabetical", "Creator"}[Math.max(0,Math.min(3,order))] + "  \u2630");
        adapter.notifyDataSetChanged();
        viewMode();
    }

    private void viewMode() {
        list.setVisibility(rail || mode != 2 ? VISIBLE : GONE);
        grid.setVisibility(!rail && mode == 2 ? VISIBLE : GONE);
    }

    private void sortMenu() {
        PopupMenu menu = new PopupMenu(getContext(), sort);
        String[] orders = {"Recents", "Recently added", "Alphabetical", "Creator"};
        for (int i=0;i<orders.length;i++) menu.getMenu().add(0,i,i,orders[i]).setCheckable(true).setChecked(order==i);
        String[] modes = {"Compact", "List", "Grid"};
        for (int i=0;i<modes.length;i++) menu.getMenu().add(1,10+i,10+i,modes[i]).setCheckable(true).setChecked(mode==i);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getGroupId()==0) order=item.getItemId(); else mode=item.getItemId()-10;
            getContext().getSharedPreferences("spotishit_desk",0).edit().putInt("library_sort",order).putInt("library_view",mode).apply();
            rebuild();
            return true;
        });
        menu.show();
    }

    private void open(Item item) {
        item.recent=System.currentTimeMillis();
        getContext().getSharedPreferences("spotishit_desk",0).edit().putLong("library_open_"+item.id,item.recent).apply();
        if(item.model.getClass().getName().endsWith("$History")){
            DeskKit.statik("com.music.spotui.ui.screens.LibraryScreeenKt","openLibraryItem",item.model,Desk.nav());return;
        }
        if (!item.artist) DeskKit.statik("com.music.spotui.ui.screens.LibraryScreeenKt", "openLibraryEntry", item.model, Desk.nav());
        else Desk.go(DeskKit.str(DeskKit.statik("com.music.spotui.ui.navigation.RoutesKt", "artistRoute", item.name, item.id)));
    }

    private void createPlaylist() {
        final EditText name = new EditText(getContext());
        name.setSingleLine(true);
        com.music.spotui.stream.Lang.setHint(name, "Playlist name");
        AlertDialog dialog = com.music.spotui.stream.Lang.positive(com.music.spotui.stream.Lang.negative(com.music.spotui.stream.Lang.title(new AlertDialog.Builder(getContext()), "Create playlist").setView(name), "Cancel",null), "Create",null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text=name.getText().toString().trim();
            if (text.isEmpty() || text.length()>100) { name.setError("Enter a name up to 100 characters"); return; }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            Object sync=DeskKit.field(null,"com.music.spotui.data.api.SpotifySync","INSTANCE");
            DeskKit.call(sync,"createPlaylistWithTrack",getContext(),text,"",new Function1<Object,Object>() {
                public Object invoke(Object success) {
                    Desk.MAIN.post(() -> {
                        if (Boolean.TRUE.equals(success)) { dialog.dismiss(); DeskKit.call(vm,"refresh"); }
                        else { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true); com.music.spotui.stream.Lang.toast(getContext(),"Couldn't create playlist. Try again.",Toast.LENGTH_SHORT).show(); }
                    });
                    return DeskKit.unit();
                }
            });
        }));
        dialog.show();
        dialog.getWindow().setLayout(Math.min(DeskKit.dp(360),Desk.lastWidth()-DeskKit.dp(32)),LayoutParams.WRAP_CONTENT);
    }

    static final class Item {
        final Object model;
        final String name,id,subtitle,image;
        final boolean artist,album,pinned;
        long recent;
        Item(Object model, boolean artist) {
            this.model=model; this.artist=artist;
            String title=DeskKit.str(DeskKit.call(model,"getName"));
            name=title.isEmpty()?DeskKit.str(DeskKit.call(model,"getTitle")):title;
            String key=DeskKit.str(DeskKit.call(model,artist?"getId":"getSpotifyId"));
            id=key.isEmpty()?DeskKit.str(DeskKit.call(model,"getStableKey")):key;
            Context context=Desk.activity();
            recent=context==null?0:context.getSharedPreferences("spotishit_desk",0).getLong("library_open_"+id,0);
            subtitle=artist?"Artist":DeskKit.str(DeskKit.call(model,"getSubtitle"));
            image=DeskKit.str(DeskKit.call(model,"getCoverUri"));
            album=subtitle.toLowerCase(Locale.ROOT).startsWith("album") || id.startsWith("album:");
            pinned=id.equals("liked-songs") || id.equals("downloaded-offline") || name.equals("DJ") || name.equals("Listening history");
        }
    }

    final class Rows extends BaseAdapter {
        public int getCount() { return visible.size(); }
        public Object getItem(int i) { return visible.get(i); }
        public long getItemId(int i) { return visible.get(i).id.hashCode(); }
        public View getView(int i, View recycled, ViewGroup parent) {
            boolean tile=!rail && mode==2;
            Cell cell=recycled instanceof Cell && ((Cell)recycled).tile==tile ? (Cell)recycled : new Cell(getContext(),tile);
            Item item=visible.get(i);
            int image=DeskKit.dp(rail?48:tile?96:mode==0?36:44);
            cell.art.getLayoutParams().width=image;
            cell.art.getLayoutParams().height=image;
            com.music.spotui.stream.Lang.setText(cell.name, item.name);
            com.music.spotui.stream.Lang.setText(cell.subtitle, item.subtitle);
            cell.words.setVisibility(rail?GONE:VISIBLE);
            cell.subtitle.setVisibility(mode==0 && !tile?GONE:VISIBLE);
            com.music.spotui.stream.Lang.describe(cell, "Open "+item.name);
            cell.setLayoutParams(new AbsListView.LayoutParams(-1,DeskKit.dp(rail?64:tile?144:mode==0?48:60)));
            String key=item.id+item.image;
            if (!key.equals(cell.art.getTag())) {
                cell.art.setTag(key);
                cell.art.setBackground(null);
                if (item.id.equals("liked-songs")) {
                    GradientDrawable fill=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff602cff,0xffbde6dc});
                    fill.setCornerRadius(DeskKit.dp(4));cell.art.setBackground(fill);
                    cell.art.setScaleType(ImageView.ScaleType.CENTER);
                    cell.art.setImageDrawable(new DeskIcons(DeskIcons.HEART_FILL,0xffffffff,DeskKit.dp(22)));
                } else if (item.id.equals("downloaded-offline")) {
                    cell.art.setScaleType(ImageView.ScaleType.CENTER);
                    cell.art.setImageDrawable(new DeskIcons(DeskIcons.DOWNLOAD,DeskKit.text,DeskKit.dp(24)));
                } else {
                    cell.art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    DeskKit.image(cell.art,item.image,DeskKit.dp(tile?128:64));
                }
            }
            return cell;
        }
    }

    static final class Cell extends LinearLayout {
        final ImageView art;
        final LinearLayout words;
        final TextView name,subtitle;
        final boolean tile;
        Cell(Context c,boolean tile) {
            super(c);this.tile=tile;
            setOrientation(tile?VERTICAL:HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(DeskKit.dp(8),DeskKit.dp(4),DeskKit.dp(8),DeskKit.dp(4));
            setBackground(DeskKit.hoverBackground(6));
            art=new ImageView(c);DeskKit.clip(art,4,false);
            addView(art,new LayoutParams(DeskKit.dp(44),DeskKit.dp(44)));
            words=new LinearLayout(c);words.setOrientation(VERTICAL);
            name=DeskKit.label(c,13,DeskKit.text,DeskKit.bold);
            subtitle=DeskKit.label(c,11,DeskKit.sub,DeskKit.regular);
            words.addView(name);words.addView(subtitle);
            LayoutParams wp=new LayoutParams(tile?-1:0,LayoutParams.WRAP_CONTENT,tile?0f:1f);
            wp.leftMargin=tile?0:DeskKit.dp(10);wp.topMargin=tile?DeskKit.dp(6):0;
            addView(words,wp);
        }
    }
}
