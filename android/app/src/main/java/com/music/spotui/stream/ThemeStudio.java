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
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Framework component for theme studio. */
public final class ThemeStudio {
    private static final int BG = 0xff182225, SURFACE = 0xff202b2f, RAISED = 0xff2b363a, SOFT = 0xff344044, TEXT = 0xffc8ecfa, TEXT2 = 0xff829aa5, ACCENT = 0xffbeebff, OUTLINE = 0xff405158, HIGH = 0xffff5364, MUTED = 0xffa6bcc6;
    private static final int[] SEEDS = {0xffbeebff, 0xffbba5ff, 0xff6cb8ff, 0xff3df5d0, 0xff87dbad, 0xffc5e478, 0xfff2d06b, 0xffedb781, 0xffff8a5c, 0xffff5c7a, 0xfff397cb, 0xffc79bff, 0xffd6d6d6};
    private static final int[] HIGHLIGHTS = {0xffff5364, 0xffff8fb8, 0xffff8a5c, 0xffffb547, 0xfff2d06b, 0xff7bf1c8, 0xff6cb8ff, 0xffc79bff};
    private final Context context;
    private final Typeface regular, bold;
    private Dialog dialog;
    private String opened;
    private boolean openedAmoled;
    private ScrollView scroll;
    private LinearLayout body, snack;
    private TextView undoButton;
    private boolean inEditor;
    private int[] colors, original;
    private String name;
    private int editing = -1;
    private boolean quick = true;
    private int role = 6;
    private int seed, highlight;
    private float depth = 0.6f, tint = 0.5f, contrast = 0.5f;
    private final ArrayList<int[]> history = new ArrayList<>();
    private ThemePreview preview;
    private EditText nameInput;
    private LinearLayout modeBox;
    private TextView quickTab, fullTab;
    private ThemePicker picker;
    private SeekBar hueBar, satBar, valueBar;
    private EditText hexInput;
    private TextView roleTitle, roleUse, roleContrast, fixButton;
    private HorizontalScrollView chipScroll;
    private final ArrayList<View> roleChips = new ArrayList<>();
    private final ArrayList<View> roleDots = new ArrayList<>();
    private final ArrayList<View> shadeViews = new ArrayList<>();
    private final ArrayList<View> paletteViews = new ArrayList<>();
    private final ArrayList<View> seedViews = new ArrayList<>();
    private final ArrayList<View> highlightViews = new ArrayList<>();
    private boolean syncing;
    private Runnable hideSnack;
    private View yours;

    private ThemeStudio(Context c) { context = c; regular = PlaybackSettingsUi.font(c, 0); bold = PlaybackSettingsUi.font(c, 1); }
    public static void open(Context c) { new ThemeStudio(c).show(); }
    private int color(int c) { return ThemeStore.map(c); }
    private int dp(float n) { return Math.round(n*context.getResources().getDisplayMetrics().density); }
    private TextView label(String s, int size, boolean heavy, int color) { TextView t=new TextView(context); Lang.setText(t, s); t.setTextSize(size); t.setTextColor(color); t.setTypeface(heavy?bold:regular); t.setIncludeFontPadding(false); return t; }
    private LinearLayout column() { LinearLayout l=new LinearLayout(context); l.setOrientation(1); return l; }
    private LinearLayout row() { LinearLayout l=new LinearLayout(context); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private GradientDrawable shape(int color, float radius) { GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private GradientDrawable circle(int color, int ring) { GradientDrawable d=new GradientDrawable(); d.setShape(GradientDrawable.OVAL); d.setColor(color); if(ring!=0) d.setStroke(dp(3),ring); else d.setStroke(dp(1),0x40ffffff); return d; }
    private Drawable ripple(Drawable content) { return new RippleDrawable(ColorStateList.valueOf(0x24ffffff),content,content==null?new ColorDrawable(-1):null); }
    private LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    private LinearLayout.LayoutParams margins(int w, int h, int l, int t, int r, int b) { LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(w,h); p.setMargins(dp(l),dp(t),dp(r),dp(b)); return p; }
    private TextView action(String text, int size, String description, Runnable run) {
        TextView t=label(text,size,true,color(TEXT)); t.setGravity(17); t.setMinWidth(dp(48)); t.setMinHeight(dp(48)); t.setFocusable(true); Lang.describe(t, description); t.setBackground(ripple(null)); t.setOnClickListener(v->run.run()); return t;
    }
    private TextView button(String text, boolean primary, Runnable run) {
        TextView t=label(text,15,true,primary?color(BG):color(TEXT)); t.setGravity(17); t.setMinHeight(dp(52)); t.setPadding(dp(18),0,dp(18),0); t.setFocusable(true);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),shape(primary?color(ACCENT):color(RAISED),26),null)); t.setOnClickListener(v->run.run()); return t;
    }
    private TextView heading(LinearLayout parent, String text) { TextView t=label(text,15,true,color(TEXT)); t.setPadding(0,dp(20),0,dp(10)); parent.addView(t); return t; }
    private void afterLayout(View v, Runnable run) {
        v.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){ public void onLayoutChange(View x,int a,int b,int c,int d,int e,int f,int g,int h){ x.removeOnLayoutChangeListener(this); x.post(run); } });
        v.requestLayout();
    }
    private static String hex(int c) { return String.format(java.util.Locale.ROOT,"#%06X",c&0xffffff); }
    private void style(SeekBar bar) { bar.setProgressTintList(ColorStateList.valueOf(color(ACCENT))); bar.setThumbTintList(ColorStateList.valueOf(color(ACCENT))); bar.setProgressBackgroundTintList(ColorStateList.valueOf(color(OUTLINE))); }

    private void show() {
        opened=ThemeStore.current(context);
        openedAmoled=ThemeStore.amoled(context);
        dialog=new Dialog(context,android.R.style.Theme_Material_NoActionBar) { public void onBackPressed() { back(); } };
        dialog.setOnDismissListener(d->{ if(!opened.equals(ThemeStore.current(context)) || openedAmoled!=ThemeStore.amoled(context)) recreate(); });
        dialog.show(); dialog.getWindow().setLayout(-1,-1); androidx.core.view.WindowCompat.setDecorFitsSystemWindows(dialog.getWindow(), false);
        gallery(0);
    }
    private void recreate() {
        Context c=context; while(c instanceof android.content.ContextWrapper && !(c instanceof Activity)) c=((android.content.ContextWrapper)c).getBaseContext();
        if(c instanceof Activity) ((Activity)c).recreate();
    }
    private LinearLayout chrome(String title, boolean editor) {
        FrameLayout frame=new FrameLayout(context); frame.setBackgroundColor(color(BG));
        LinearLayout root=column(); frame.addView(root,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout bar=row(); bar.setBackgroundColor(color(SURFACE));
        bar.addView(action("‹",28,editor?"Back to themes":"Close themes",this::back),lp(dp(56),dp(56)));
        TextView t=label(title,18,true,color(TEXT)); t.setGravity(17); bar.addView(t,new LinearLayout.LayoutParams(0,dp(56),1));
        if(editor) { undoButton=action("↶",22,"Undo",this::undo); bar.addView(undoButton,lp(dp(56),dp(56))); refreshUndo(); }
        else { undoButton=null; TextView done=action("Done",15,"Close themes",()->dialog.dismiss()); done.setTextColor(color(ACCENT)); bar.addView(done,lp(dp(72),dp(56))); }
        root.addView(bar);
        snack=row(); snack.setPadding(dp(16),dp(4),dp(4),dp(4)); snack.setBackground(shape(color(SOFT),14)); snack.setElevation(dp(6)); snack.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM); sp.setMargins(dp(16),0,dp(16),dp(16)); frame.addView(snack,sp);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v,i)->{ androidx.core.graphics.Insets b=i.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()); androidx.core.graphics.Insets k=i.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()); v.setPadding(b.left,b.top,b.right,Math.max(b.bottom,k.bottom)); return i; });
        dialog.setContentView(frame);
        dialog.getWindow().setStatusBarColor(color(SURFACE)); dialog.getWindow().setNavigationBarColor(color(BG));
        frame.requestApplyInsets();
        return root;
    }
    private void message(String text, String actionLabel, Runnable run) {
        snack.removeAllViews();
        TextView m=label(text,14,false,color(TEXT)); m.setMaxLines(2); snack.addView(m,new LinearLayout.LayoutParams(0,-2,1));
        if(run!=null) { TextView a=action(actionLabel,14,actionLabel,()->{snack.setVisibility(View.GONE);run.run();}); a.setTextColor(color(ACCENT)); a.setPadding(dp(12),0,dp(12),0); snack.addView(a,lp(-2,dp(48))); }
        else snack.setMinimumHeight(dp(48));
        snack.setVisibility(View.VISIBLE); snack.announceForAccessibility(text);
        if(hideSnack!=null) snack.removeCallbacks(hideSnack);
        View current=snack; hideSnack=()->current.setVisibility(View.GONE); snack.postDelayed(hideSnack,5000);
    }
    private void back() {
        if(!inEditor) { dialog.dismiss(); return; }
        if(changed()) Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(context), "Discard changes?"), "Your edits to this theme won't be saved."), "Keep editing",null), "Discard",(d,w)->gallery(0)).show();
        else gallery(0);
    }

    private void gallery(int y) {
        inEditor=false; colors=null; preview=null; picker=null;
        LinearLayout root=chrome("Colours",false);
        scroll=new ScrollView(context); body=column(); body.setPadding(dp(16),dp(8),dp(16),dp(96)); scroll.addView(body); root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView now=label("Using "+ThemeStore.currentName(context)+" · tap a theme to try it",13,false,color(MUTED)); now.setPadding(dp(4),dp(10),dp(4),0); body.addView(now);
        PlaybackSettingsUi.toggle(context,body,"AMOLED black","Pure black backgrounds for OLED screens. Saves battery.",ThemeStore.amoled(context),(button,on)->{
            ThemeStore.amoled(context,on);
            int position=scroll.getScrollY();
            button.post(()->{ if(dialog.isShowing()) gallery(position); });
        });
        heading(body,"Presets");
        ArrayList<View> cards=new ArrayList<>();
        for(int i=0;i<ThemeStore.NAMES.length;i++) cards.add(card(ThemeStore.NAMES[i],ThemeStore.palette(ThemeStore.PALETTES[i]),-1));
        grid(cards);
        yours=heading(body,"Your themes");
        cards=new ArrayList<>();
        cards.add(createCard());
        JSONArray saved=ThemeStore.saved(context);
        for(int i=0;i<saved.length();i++) { try { JSONObject o=saved.getJSONObject(i); cards.add(card(o.getString("name"),ThemeStore.palette(o.getString("colors")),i)); } catch(Exception ignored) {} }
        grid(cards);
        TextView importer=button("Import a theme code",false,this::importCode); body.addView(importer,margins(-1,-2,0,20,0,0));
        if(y>0) afterLayout(body,()->scroll.scrollTo(0,y));
    }
    private void grid(ArrayList<View> cards) {
        for(int i=0;i<cards.size();i+=2) {
            LinearLayout line=new LinearLayout(context);
            line.addView(cards.get(i),margins(0,-2,0,0,6,12)); ((LinearLayout.LayoutParams)cards.get(i).getLayoutParams()).weight=1;
            if(i+1<cards.size()) { line.addView(cards.get(i+1),margins(0,-2,6,0,0,12)); ((LinearLayout.LayoutParams)cards.get(i+1).getLayoutParams()).weight=1; }
            else { View space=new View(context); line.addView(space,new LinearLayout.LayoutParams(0,1,1)); }
            body.addView(line,lp(-1,-2));
        }
    }
    private View card(String label, int[] p, int index) {
        boolean on=ThemeStore.encode(p).equals(ThemeStore.current(context));
        LinearLayout card=column(); card.setPadding(dp(8),dp(8),dp(4),dp(2));
        GradientDrawable bg=shape(p[0],18); bg.setStroke(dp(on?2.5f:1),on?color(ACCENT):p[7]); card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),bg,null));
        ThemePreview thumb=new ThemePreview(context,p,false,0,regular,bold); card.addView(thumb,margins(-1,dp(128),0,0,4,0));
        LinearLayout top=row(); top.setPadding(dp(4),dp(8),0,0);
        TextView n=label(label,14,true,p[4]); n.setSingleLine(true); n.setEllipsize(android.text.TextUtils.TruncateAt.END); top.addView(n,new LinearLayout.LayoutParams(0,-2,1));
        if(on) { TextView check=label("✓ On",12,true,p[0]); check.setPadding(dp(8),dp(3),dp(8),dp(3)); check.setBackground(shape(p[6],10)); top.addView(check,margins(-2,-2,4,0,4,0)); }
        card.addView(top);
        LinearLayout actions=row();
        TextView edit=label(index<0?"Customize":"Edit",13,true,p[6]); edit.setGravity(Gravity.CENTER_VERTICAL); edit.setMinHeight(dp(44)); edit.setPadding(dp(4),0,dp(12),0); edit.setFocusable(true); Lang.describe(edit, (index<0?"Customize ":"Edit ")+label); edit.setOnClickListener(v->edit(label,p,index,index<0));
        actions.addView(edit,new LinearLayout.LayoutParams(0,-2,1));
        TextView more=label("⋯",20,true,p[4]); more.setGravity(17); more.setFocusable(true); Lang.describe(more, "More options for "+label); more.setBackground(ripple(null)); more.setOnClickListener(v->menu(v,label,p,index));
        actions.addView(more,lp(dp(44),dp(44)));
        card.addView(actions);
        card.setFocusable(true); Lang.describe(card, on?label+", applied":"Apply "+label);
        card.setOnClickListener(v->use(label,p,label+" applied"));
        card.setOnLongClickListener(v->{menu(more,label,p,index);return true;});
        return card;
    }
    private View createCard() {
        LinearLayout card=column(); card.setGravity(17); card.setMinimumHeight(dp(214));
        GradientDrawable bg=shape(color(SURFACE),18); bg.setStroke(dp(1.5f),color(OUTLINE),dp(6),dp(5)); card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),bg,null));
        TextView plus=label("+",36,true,color(ACCENT)); plus.setGravity(17); card.addView(plus);
        TextView t=label("New theme",14,true,color(TEXT)); t.setGravity(17); t.setPadding(0,dp(6),0,dp(4)); card.addView(t);
        TextView sub=label("Pick one color, we do the rest",12,false,color(MUTED)); sub.setGravity(17); sub.setPadding(dp(10),0,dp(10),0); card.addView(sub);
        card.setFocusable(true); Lang.describe(card, "Create a new theme");
        card.setOnClickListener(v->edit("My theme",ThemeStore.palette(ThemeStore.current(context)),-1,true));
        return card;
    }
    private void menu(View anchor, String label, int[] p, int index) {
        PopupMenu m=new PopupMenu(context,anchor);
        m.getMenu().add(0,1,0,index<0?"Customize":"Edit");
        if(index>=0) m.getMenu().add(0,2,0,"Duplicate");
        m.getMenu().add(0,3,0,"Share theme code");
        if(index>=0) m.getMenu().add(0,4,0,"Delete");
        m.setOnMenuItemClickListener(item->{
            int id=item.getItemId();
            if(id==1) edit(label,p,index,index<0);
            else if(id==2) { if(ThemeStore.save(context,label+" copy",p,-1)) { gallery(scroll.getScrollY()); message(label+" copy added",null,null); } }
            else if(id==3) share(label,p);
            else if(id==4) confirmDelete(label,index,false);
            return true;
        });
        m.show();
    }
    private void share(String label, int[] p) {
        Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,ThemeStore.share(label,p));
        Intent chooser=Intent.createChooser(send,"Share "+label);
        if(!(context instanceof Activity)) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { context.startActivity(chooser); } catch(Exception e) { Lang.toast(context,"Could not share theme",Toast.LENGTH_SHORT).show(); }
    }
    private void confirmDelete(String label, int index, boolean fromEditor) {
        Lang.positive(Lang.negative(Lang.message(Lang.title(new AlertDialog.Builder(context), "Delete "+label+"?"), "If it's applied, it stays on until you pick another theme."), "Cancel",null), "Delete",(d,w)->{ int y=fromEditor||scroll==null?0:scroll.getScrollY(); if(ThemeStore.remove(context,index)) { gallery(y); message(label+" deleted",null,null); } }).show();
    }
    private void importCode() {
        LinearLayout box=column(); box.setPadding(dp(22),dp(4),dp(22),0);
        EditText input=new EditText(context); input.setMinLines(3); input.setGravity(Gravity.TOP); Lang.setHint(input, "Paste a Spotishit theme code"); input.setTypeface(regular);
        try { ClipboardManager clip=(ClipboardManager)context.getSystemService(Context.CLIPBOARD_SERVICE); CharSequence text=clip.hasPrimaryClip()?clip.getPrimaryClip().getItemAt(0).coerceToText(context):null; if(text!=null) { ThemeStore.shared(text.toString()); input.setText(text); } } catch(Exception ignored) {}
        box.addView(input);
        AlertDialog d=Lang.positive(Lang.negative(Lang.title(new AlertDialog.Builder(context), "Import a theme").setView(box), "Cancel",null), "Preview",null).create(); d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{ try { String text=input.getText().toString(); int[] p=ThemeStore.shared(text); d.dismiss(); edit(ThemeStore.sharedName(text),p,-1,false); } catch(Exception e) { input.setError(e.getMessage()); } });
    }
    private void use(String label, int[] p, String text) { use(label,p,text,false); }
    private void use(String label, int[] p, String text, boolean showYours) {
        String previousName=ThemeStore.currentName(context), previous=ThemeStore.current(context);
        if(!ThemeStore.apply(context,label,ThemeStore.encode(p))) { Lang.toast(context,"Could not apply theme",Toast.LENGTH_SHORT).show(); return; }
        int y=scroll!=null&&!inEditor?scroll.getScrollY():0;
        gallery(y);
        if(showYours) { View target=yours; afterLayout(body,()->scroll.smoothScrollTo(0,Math.max(0,target.getTop()-dp(8)))); }
        if(previous.equals(ThemeStore.encode(p))) { message(text,null,null); return; }
        message(text,"Undo",()->{ ThemeStore.apply(context,previousName,previous); gallery(scroll.getScrollY()); message("Back to "+previousName,null,null); });
    }

    private void edit(String label, int[] p, int index, boolean preset) {
        name=preset&&Arrays.asList(ThemeStore.NAMES).contains(label)?label+" custom":label;
        colors=p.clone(); original=p.clone(); editing=index; history.clear(); quick=index<0&&preset&&label.equals("My theme"); role=6;
        float[] bg=ThemeStore.hsv(colors[0]); seed=colors[6]; highlight=colors[8];
        depth=ThemeStore.clamp((bg[2]-0.015f)/0.21f); tint=ThemeStore.clamp(bg[1]/0.6f); contrast=0.5f;
        editor();
    }
    private boolean changed() { return original==null||!Arrays.equals(colors,original)||nameInput!=null&&!nameInput.getText().toString().trim().equals(name); }
    private void editor() {
        inEditor=true;
        LinearLayout root=chrome(editing>=0?"Edit theme":"New theme",true);
        LinearLayout top=column(); top.setPadding(dp(10),dp(8),dp(10),dp(6));
        preview=new ThemePreview(context,colors,true,color(TEXT2),regular,bold);
        Lang.describe(preview, "Live preview of Home, Now playing and Library. Tap any part to change its color.");
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        preview.setOnPick(r->{ role=r; if(quick) { quick=false; modes(); } else syncRole(true); });
        top.addView(preview,lp(-1,dp(236)));
        TextView tip=label("Tap any part of the preview to recolor it",12,false,color(MUTED)); tip.setGravity(17); tip.setPadding(0,dp(2),0,0); top.addView(tip);
        root.addView(top);
        View divider=new View(context); divider.setBackgroundColor(color(OUTLINE)); root.addView(divider,lp(-1,dp(1)));
        scroll=new ScrollView(context); body=column(); body.setPadding(dp(20),dp(10),dp(20),dp(24)); scroll.addView(body); root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        nameInput=new EditText(context); nameInput.setSingleLine(true); nameInput.setText(name); Lang.setHint(nameInput, "Theme name"); Lang.describe(nameInput, "Theme name");
        nameInput.setTextColor(color(TEXT)); nameInput.setHintTextColor(color(MUTED)); nameInput.setTypeface(bold); nameInput.setTextSize(16); nameInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        nameInput.setBackground(shape(color(SOFT),14)); nameInput.setPadding(dp(16),dp(9),dp(16),dp(9)); body.addView(nameInput,lp(-1,-2));
        LinearLayout tabs=row(); tabs.setPadding(dp(4),dp(4),dp(4),dp(4)); tabs.setBackground(shape(color(SURFACE),24));
        quickTab=tab("Quick",()->{ if(!quick) { quick=true; modes(); } }); fullTab=tab("Every color",()->{ if(quick) { quick=false; modes(); } });
        tabs.addView(quickTab,new LinearLayout.LayoutParams(0,dp(44),1)); tabs.addView(fullTab,new LinearLayout.LayoutParams(0,dp(44),1));
        body.addView(tabs,margins(-1,-2,0,10,0,0));
        modeBox=column(); body.addView(modeBox,lp(-1,-2));
        if(editing>=0) { TextView delete=action("Delete this theme",14,"Delete this theme",()->confirmDelete(name,editing,true)); delete.setTextColor(color(HIGH)); body.addView(delete,margins(-1,-2,0,24,0,0)); }
        LinearLayout bottom=row(); bottom.setPadding(dp(16),dp(10),dp(16),dp(12)); bottom.setBackgroundColor(color(SURFACE));
        bottom.addView(button("Save and apply",true,this::save),new LinearLayout.LayoutParams(0,-2,1));
        root.addView(bottom);
        modes();
    }
    private TextView tab(String text, Runnable run) { TextView t=label(text,14,true,color(TEXT)); t.setGravity(17); t.setFocusable(true); t.setOnClickListener(v->run.run()); return t; }
    private void modes() {
        quickTab.setBackground(quick?shape(color(ACCENT),20):null); quickTab.setTextColor(quick?color(BG):color(TEXT2)); quickTab.setSelected(quick);
        fullTab.setBackground(!quick?shape(color(ACCENT),20):null); fullTab.setTextColor(!quick?color(BG):color(TEXT2)); fullTab.setSelected(!quick);
        modeBox.removeAllViews(); seedViews.clear(); highlightViews.clear(); roleChips.clear(); roleDots.clear(); shadeViews.clear(); paletteViews.clear(); picker=null;
        if(quick) quickControls(); else fullControls();
        preview.setFocus(quick?-1:role);
    }
    private void mark() {
        if(history.isEmpty()||!Arrays.equals(history.get(history.size()-1),colors)) { history.add(colors.clone()); if(history.size()>80) history.remove(0); }
        refreshUndo();
    }
    private void refreshUndo() { if(undoButton==null) return; boolean any=!history.isEmpty(); undoButton.setEnabled(any); undoButton.setAlpha(any?1f:0.35f); }
    private void undo() {
        if(history.isEmpty()) return;
        colors=history.remove(history.size()-1); preview.setColors(colors); refreshUndo();
        if(!quick) { for(int i=0;i<roleDots.size();i++) roleDots.get(i).setBackground(circle(colors[i],0)); syncRole(false); }
        message("Undone",null,null);
    }
    private void save() {
        String n=nameInput.getText().toString().trim();
        if(n.isEmpty()||n.length()>40) { nameInput.setError("Use 1–40 characters"); nameInput.requestFocus(); return; }
        if(!ThemeStore.save(context,n,colors,editing)) { Lang.toast(context,"Could not save theme",Toast.LENGTH_SHORT).show(); return; }
        use(n,colors,n+" saved and applied",true);
    }

    private void quickControls() {
        heading(modeBox,"Main color");
        LinearLayout seeds=row();
        boolean known=false; for(int s:SEEDS) known|=s==seed;
        LinearLayout custom=column(); custom.setVisibility(known?View.GONE:View.VISIBLE);
        for(int s:SEEDS) {
            View v=new View(context); v.setTag(s); v.setFocusable(true); Lang.describe(v, "Main color "+hex(s));
            v.setOnClickListener(x->{ mark(); seed=s; custom.setVisibility(View.GONE); regenerate(); refreshSeeds(); });
            seeds.addView(v,margins(dp(40),dp(40),0,0,10,0)); seedViews.add(v);
        }
        View wheel=new View(context); GradientDrawable rainbow=new GradientDrawable(); rainbow.setShape(GradientDrawable.OVAL); rainbow.setGradientType(GradientDrawable.SWEEP_GRADIENT);
        rainbow.setColors(new int[]{0xffff5364,0xffffd25c,0xff87dbad,0xff6cb8ff,0xffc79bff,0xffff5364}); wheel.setBackground(rainbow); wheel.setFocusable(true); Lang.describe(wheel, "Pick any main color");
        wheel.setOnClickListener(x->custom.setVisibility(custom.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        seeds.addView(wheel,margins(dp(40),dp(40),0,0,10,0));
        HorizontalScrollView scroller=new HorizontalScrollView(context); scroller.setHorizontalScrollBarEnabled(false); scroller.addView(seeds); modeBox.addView(scroller);
        ThemePicker area=new ThemePicker(context,seed,c->{ seed=c; regenerate(); refreshSeeds(); }); area.setOnStart(this::mark);
        SeekBar hue=hueSlider(area.hue(),n->area.setComponent(0,n));
        custom.addView(area,margins(-1,dp(190),0,10,0,0)); custom.addView(hue,lp(-1,dp(40))); modeBox.addView(custom);
        refreshSeeds();
        slider("Darkness","Pitch black","Dim",depth,v->{depth=v;regenerate();});
        slider("Color in backgrounds","Neutral gray","Vivid",tint,v->{tint=v;regenerate();});
        slider("Contrast","Soft","Crisp",contrast,v->{contrast=v;regenerate();});
        heading(modeBox,"Highlight · hearts and playing bars");
        LinearLayout highs=row();
        TextView auto=label("Auto",13,true,color(TEXT)); auto.setGravity(17); auto.setPadding(dp(14),0,dp(14),0); auto.setTag(0); auto.setFocusable(true); Lang.describe(auto, "Automatic highlight");
        auto.setOnClickListener(x->{ mark(); highlight=0; regenerate(); refreshHighlights(); }); highs.addView(auto,margins(-2,dp(40),0,0,10,0)); highlightViews.add(auto);
        for(int h:HIGHLIGHTS) { View v=new View(context); v.setTag(h); v.setFocusable(true); Lang.describe(v, "Highlight "+hex(h)); v.setOnClickListener(x->{ mark(); highlight=h; regenerate(); refreshHighlights(); }); highs.addView(v,margins(dp(40),dp(40),0,0,10,0)); highlightViews.add(v); }
        HorizontalScrollView hs=new HorizontalScrollView(context); hs.setHorizontalScrollBarEnabled(false); hs.addView(highs); modeBox.addView(hs);
        refreshHighlights();
        LinearLayout buttons=row();
        buttons.addView(button("Surprise me",false,this::surprise),new LinearLayout.LayoutParams(0,-2,1));
        View gap=new View(context); buttons.addView(gap,lp(dp(10),1));
        buttons.addView(button("Fine-tune colors",false,()->{ quick=false; modes(); scroll.post(()->scroll.smoothScrollTo(0,0)); }),new LinearLayout.LayoutParams(0,-2,1));
        modeBox.addView(buttons,margins(-1,-2,0,24,0,0));
        if(original!=null) { TextView reset=action("Start over",14,"Start over from the original colors",()->{ mark(); colors=original.clone(); preview.setColors(colors); edit0(); }); reset.setTextColor(color(TEXT2)); modeBox.addView(reset,margins(-1,-2,0,8,0,0)); }
    }
    private void edit0() { float[] bg=ThemeStore.hsv(colors[0]); seed=colors[6]; highlight=colors[8]; depth=ThemeStore.clamp((bg[2]-0.015f)/0.21f); tint=ThemeStore.clamp(bg[1]/0.6f); contrast=0.5f; modes(); }
    private void refreshSeeds() { for(View v:seedViews) { int s=(Integer)v.getTag(); v.setBackground(circle(s,s==seed?color(TEXT):0)); v.setSelected(s==seed); } }
    private void refreshHighlights() {
        for(View v:highlightViews) { int h=(Integer)v.getTag(); boolean on=h==highlight;
            if(h==0) { GradientDrawable d=shape(color(RAISED),20); if(on) d.setStroke(dp(3),color(TEXT)); v.setBackground(d); } else v.setBackground(circle(h,on?color(TEXT):0)); v.setSelected(on); }
    }
    private void regenerate() { colors=ThemeStore.generate(seed,depth,tint,contrast,highlight); preview.setColors(colors); }
    private void surprise() {
        mark(); Random r=new Random();
        seed=ThemeStore.color(r.nextInt(360),0.25f+r.nextFloat()*0.6f,0.85f+r.nextFloat()*0.15f);
        depth=r.nextFloat()*0.8f; tint=0.2f+r.nextFloat()*0.8f; contrast=0.3f+r.nextFloat()*0.7f;
        highlight=r.nextInt(3)==0?0:HIGHLIGHTS[r.nextInt(HIGHLIGHTS.length)];
        regenerate(); modes();
    }
    private void slider(String title, String low, String high, float value, Consumer<Float> changed) {
        heading(modeBox,title);
        SeekBar bar=new SeekBar(context); bar.setMax(100); bar.setProgress(Math.round(value*100)); Lang.describe(bar, title); style(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){ public void onStartTrackingTouch(SeekBar b){mark();} public void onStopTrackingTouch(SeekBar b){} public void onProgressChanged(SeekBar b,int n,boolean user){ if(user) changed.accept(n/100f); } });
        modeBox.addView(bar,lp(-1,dp(36)));
        LinearLayout ends=row(); TextView a=label(low,12,false,color(MUTED)); TextView b=label(high,12,false,color(MUTED)); b.setGravity(Gravity.END);
        ends.addView(a,new LinearLayout.LayoutParams(0,-2,1)); ends.addView(b,new LinearLayout.LayoutParams(0,-2,1)); ends.setPadding(dp(16),0,dp(16),0); modeBox.addView(ends);
    }
    private SeekBar hueSlider(float value, Consumer<Integer> changed) {
        SeekBar hue=new SeekBar(context); hue.setMax(359); hue.setProgress(Math.round(value)); Lang.describe(hue, "Hue");
        GradientDrawable rainbow=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xffff0000,0xffffff00,0xff00ff00,0xff00ffff,0xff0000ff,0xffff00ff,0xffff0000}); rainbow.setCornerRadius(dp(8));
        hue.setProgressDrawable(rainbow); hue.setProgressTintList(null); hue.setThumbTintList(ColorStateList.valueOf(color(TEXT)));
        hue.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){ public void onStartTrackingTouch(SeekBar b){mark();} public void onStopTrackingTouch(SeekBar b){} public void onProgressChanged(SeekBar b,int n,boolean user){ if(user) changed.accept(n); } });
        return hue;
    }

    private void fullControls() {
        LinearLayout chips=row(); chips.setPadding(0,dp(12),0,dp(4));
        for(int i=0;i<colors.length;i++) {
            final int r=i; LinearLayout chip=row(); chip.setPadding(dp(8),0,dp(14),0); chip.setFocusable(true); Lang.describe(chip, ThemeStore.ROLES[i]);
            View d=new View(context); d.setBackground(circle(colors[i],0)); chip.addView(d,margins(dp(22),dp(22),0,0,8,0)); roleDots.add(d);
            chip.addView(label(ThemeStore.ROLES[i],13,true,color(TEXT)));
            chip.setOnClickListener(v->{ role=r; syncRole(true); });
            chips.addView(chip,margins(-2,dp(40),0,0,8,0)); roleChips.add(chip);
        }
        chipScroll=new HorizontalScrollView(context); chipScroll.setHorizontalScrollBarEnabled(false); chipScroll.addView(chips); modeBox.addView(chipScroll);
        roleTitle=label("",19,true,color(TEXT)); roleTitle.setPadding(0,dp(14),0,dp(4)); modeBox.addView(roleTitle);
        roleUse=label("",13,false,color(MUTED)); modeBox.addView(roleUse);
        LinearLayout check=row(); check.setPadding(0,dp(6),0,0);
        roleContrast=label("",13,true,color(TEXT2)); check.addView(roleContrast,new LinearLayout.LayoutParams(0,-2,1));
        fixButton=action("Make readable",13,"Adjust this color so it's easy to read",this::fix); fixButton.setTextColor(color(ACCENT)); fixButton.setPadding(dp(12),0,dp(4),0); check.addView(fixButton,lp(-2,dp(44)));
        modeBox.addView(check);
        picker=new ThemePicker(context,colors[role],c->setRole(c,1)); picker.setOnStart(this::mark);
        modeBox.addView(picker,margins(-1,dp(190),0,6,0,0));
        hueBar=hueSlider(picker.hue(),n->picker.setComponent(0,n)); modeBox.addView(hueBar,lp(-1,dp(40)));
        LinearLayout hexRow=row();
        TextView hexLabel=label("Hex",13,true,color(TEXT2)); hexRow.addView(hexLabel,margins(-2,-2,0,0,12,0));
        hexInput=new EditText(context); hexInput.setSingleLine(true); hexInput.setTypeface(Typeface.MONOSPACE); hexInput.setTextColor(color(TEXT)); hexInput.setTextSize(16); Lang.describe(hexInput, "Hex color, six digits");
        hexInput.setBackground(shape(color(SOFT),12)); hexInput.setPadding(dp(14),dp(10),dp(14),dp(10)); hexInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        hexInput.addTextChangedListener(new android.text.TextWatcher(){ public void beforeTextChanged(CharSequence s,int a,int b,int c){} public void afterTextChanged(android.text.Editable e){}
            public void onTextChanged(CharSequence s,int a,int b,int c){ if(syncing) return; try { int v=ThemeStore.parse(s.toString()); if(v!=colors[role]) { mark(); setRole(v,2); } } catch(Exception ignored) {} } });
        hexRow.addView(hexInput,new LinearLayout.LayoutParams(0,-2,1));
        modeBox.addView(hexRow,margins(-1,-2,0,8,0,0));
        LinearLayout precision=column(); precision.setVisibility(View.GONE);
        TextView more=action("More color controls",14,"More color controls",()->{}); more.setTextColor(color(ACCENT)); more.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        more.setOnClickListener(v->{ boolean show=precision.getVisibility()!=View.VISIBLE; precision.setVisibility(show?View.VISIBLE:View.GONE); Lang.setText(more, show?"Fewer color controls":"More color controls"); });
        modeBox.addView(more,margins(-1,-2,0,6,0,0));
        satBar=precise(precision,"Saturation",1); valueBar=precise(precision,"Brightness",2); modeBox.addView(precision);
        heading(modeBox,"Lighter or darker");
        LinearLayout shades=row();
        for(int k=-4;k<=4;k++) { View v=new View(context); v.setFocusable(true); v.setOnClickListener(x->{ mark(); setRole((Integer)x.getTag(),0); }); shades.addView(v,new LinearLayout.LayoutParams(0,dp(40),1)); shadeViews.add(v); }
        modeBox.addView(shades);
        heading(modeBox,"Reuse a color from this theme");
        LinearLayout reuse=row();
        for(int i=0;i<colors.length;i++) { final int from=i; View v=new View(context); v.setFocusable(true); Lang.describe(v, "Use "+ThemeStore.ROLES[i]+" color"); v.setOnClickListener(x->{ mark(); setRole(colors[from],0); }); reuse.addView(v,margins(0,dp(32),0,0,6,0)); ((LinearLayout.LayoutParams)v.getLayoutParams()).weight=1; paletteViews.add(v); }
        modeBox.addView(reuse);
        if(original!=null) { TextView reset=action("Reset this color",14,"Reset this color",()->{ mark(); setRole(original[role],0); }); reset.setTextColor(color(TEXT2)); modeBox.addView(reset,margins(-1,-2,0,14,0,0)); }
        syncRole(false);
        revealChip();
    }
    private SeekBar precise(LinearLayout parent, String title, int component) {
        TextView t=label(title,13,false,color(TEXT2)); t.setPadding(0,dp(10),0,dp(4)); parent.addView(t);
        SeekBar bar=new SeekBar(context); bar.setMax(100); Lang.describe(bar, title); style(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){ public void onStartTrackingTouch(SeekBar b){mark();} public void onStopTrackingTouch(SeekBar b){} public void onProgressChanged(SeekBar b,int n,boolean user){ if(user) picker.setComponent(component,n/100f); } });
        parent.addView(bar,lp(-1,dp(44))); return bar;
    }
    private void syncRole(boolean reveal) {
        if(picker==null) return;
        for(int i=0;i<roleChips.size();i++) { GradientDrawable d=shape(color(i==role?SOFT:SURFACE),20); if(i==role) d.setStroke(dp(2),color(ACCENT)); roleChips.get(i).setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff),d,null)); roleChips.get(i).setSelected(i==role); }
        Lang.setText(roleTitle, ThemeStore.ROLES[role]); Lang.setText(roleUse, ThemeStore.USES[role]);
        picker.setColor(colors[role]); refreshColor(0);
        preview.setFocus(role);
        if(reveal) { revealChip(); scroll.post(()->scroll.smoothScrollTo(0,0)); }
    }
    private void revealChip() {
        View chip=roleChips.get(role); Runnable go=()->chipScroll.smoothScrollTo(Math.max(0,chip.getLeft()-dp(24)),0);
        if(chip.getWidth()>0) chipScroll.post(go); else afterLayout(chip,go);
    }
    private void setRole(int c, int source) {
        colors[role]=c; preview.setColors(colors);
        if(source!=1) picker.setColor(c);
        refreshColor(source);
    }
    private void refreshColor(int source) {
        int c=colors[role];
        syncing=true;
        hueBar.setProgress(Math.round(picker.hue())); satBar.setProgress(Math.round(picker.saturation()*100)); valueBar.setProgress(Math.round(picker.brightness()*100));
        if(source!=2) hexInput.setText(hex(c));
        syncing=false;
        roleDots.get(role).setBackground(circle(c,0));
        for(int i=0;i<shadeViews.size();i++) { int s=ThemeStore.shade(c,i-4); View v=shadeViews.get(i); v.setTag(s); Lang.describe(v, (i<4?"Darker ":i>4?"Lighter ":"Current ")+hex(s)); GradientDrawable d=new GradientDrawable(); d.setColor(s);
            float rad=dp(12); d.setCornerRadii(i==0?new float[]{rad,rad,0,0,0,0,rad,rad}:i==shadeViews.size()-1?new float[]{0,0,rad,rad,rad,rad,0,0}:new float[8]); if(i==4) d.setStroke(dp(2),color(TEXT)); v.setBackground(d); }
        for(int i=0;i<paletteViews.size();i++) paletteViews.get(i).setBackground(circleSquare(colors[i]));
        double[] check=check();
        boolean ok=check[0]>=check[1];
        Lang.setText(roleContrast, String.format(java.util.Locale.ROOT,"%s · %.1f:1",ok?"✓ Easy to see":"⚠ Hard to see",check[0]));
        roleContrast.setTextColor(ok?color(TEXT2):color(HIGH)); fixButton.setVisibility(ok?View.GONE:View.VISIBLE);
    }
    private Drawable circleSquare(int c) { GradientDrawable d=shape(c,10); d.setStroke(dp(1),0x40ffffff); return d; }
    private int against() {
        if(role<=3||role==7) return role==7?colors[0]:colors[4];
        return ThemeStore.contrast(colors[role],colors[0])<ThemeStore.contrast(colors[role],colors[1])?colors[0]:colors[1];
    }
    private double[] check() {
        double target=role==4?4.5:role==7?1.3:role<=3?4.5:3;
        return new double[]{ThemeStore.contrast(colors[role],against()),target};
    }
    private void fix() { mark(); double[] k=check(); setRole(ThemeStore.readable(colors[role],against(),k[1]+0.2),0); }

    static final class PaletteIcon extends Drawable {
        private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final int color;
        PaletteIcon(int color){this.color=color;}
        public int getIntrinsicWidth(){return 24;}
        public int getIntrinsicHeight(){return 24;}
        public void draw(android.graphics.Canvas canvas){
            android.graphics.Rect b=getBounds();canvas.save();canvas.translate(b.left,b.top);canvas.scale(b.width()/24f,b.height()/24f);
            paint.setColor(color);paint.setStrokeWidth(1.7f);paint.setStyle(android.graphics.Paint.Style.STROKE);paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            android.graphics.Path p=new android.graphics.Path();p.moveTo(21,11);p.cubicTo(21,5.5f,16.5f,2.5f,12,2.5f);p.cubicTo(6.5f,2.5f,2.5f,6.7f,2.5f,12);p.cubicTo(2.5f,17.5f,6.7f,21.5f,12,21.5f);p.cubicTo(15,21.5f,15,19,13.8f,17.7f);p.cubicTo(12.5f,16,14,14.5f,16,14.5f);p.cubicTo(19.5f,14.5f,21,13.7f,21,11);canvas.drawPath(p,paint);
            paint.setStyle(android.graphics.Paint.Style.FILL);for(float[] dot:new float[][]{{7,10},{10,6.8f},{14.5f,7},{17.5f,10.5f}})canvas.drawCircle(dot[0],dot[1],1.2f,paint);canvas.restore();
        }
        public void setAlpha(int alpha){paint.setAlpha(alpha);}
        public void setColorFilter(android.graphics.ColorFilter filter){paint.setColorFilter(filter);}
        public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }
}
