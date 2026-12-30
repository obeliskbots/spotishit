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
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

public final class ProtectedBrowser {
    private static final String OWNER = "com.music.spotui.di.SpotifyWebPlayer";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ProtectedBrowserPolicy POLICY = new ProtectedBrowserPolicy();
    private static final Set<View> WATCHED = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    private ProtectedBrowser() {
    }

    public static void open() {
        POLICY.open();
    }

    public static boolean allowShow() {
        return POLICY.allowShow();
    }

    public static void desktop(Object obj) {
        if (obj == null) {
            return;
        }
        try {
            Object objInvoke = obj.getClass().getMethod("getSettings").invoke(obj);
            if (((Number) objInvoke.getClass().getMethod("getUserAgentMode").invoke(objInvoke)).intValue() != 1) {
                objInvoke.getClass().getMethod("setUserAgentMode", Integer.TYPE).invoke(objInvoke, 1);
            }
            if (((Number) objInvoke.getClass().getMethod("getViewportMode").invoke(objInvoke)).intValue() != 1) {
                objInvoke.getClass().getMethod("setViewportMode", Integer.TYPE).invoke(objInvoke, 1);
            }
            set("mobileLoginViewport", false);
        } catch (Throwable thCaught) {
            Log.w("SpotishitBrowser", "desktop pin unavailable=" + thCaught.getClass().getSimpleName());
        }
    }

    public static void install(final Activity activity) {
        if (activity == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() { @Override public void run() { install(activity); } });
            return;
        }
        if (activity.isFinishing() || activity.isDestroyed()) return;
        try {
            View decorView = activity.getWindow().getDecorView();
            if (decorView instanceof ViewGroup) {
                ViewGroup viewGroup = (ViewGroup) decorView;
                TextView textView = (TextView) field("returnToAppControl");
                if (textView != null && textView.getParent() != viewGroup) {
                    if (textView.getParent() instanceof ViewGroup) {
                        ((ViewGroup) textView.getParent()).removeView(textView);
                    }
                    textView = null;
                }
                if (textView == null) {
                    textView = new TextView(activity);
                    Lang.setText(textView, "← Return to Spotishit");
                    textView.setTextSize(14.0f);
                    textView.setTextColor(-16777216);
                    textView.setTypeface(Typeface.DEFAULT, 1);
                    textView.setGravity(17);
                    textView.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
                    GradientDrawable gradientDrawable = new GradientDrawable();
                    gradientDrawable.setColor(Color.rgb(29, 185, 84));
                    gradientDrawable.setCornerRadius(dp(activity, 20));
                    textView.setBackground(gradientDrawable);
                    FrameLayout.LayoutParams layoutParams = new FrameLayout.LayoutParams(-2, -2, 51);
                    layoutParams.leftMargin = dp(activity, 12);
                    layoutParams.topMargin = dp(activity, 36);
                    viewGroup.addView(textView, layoutParams);
                    set("returnToAppControl", textView);
                }
                Lang.describe(textView, "Return to Spotishit");
                textView.setMinHeight(dp(activity, 48));
                textView.setElevation(dp(activity, 100));
                textView.setEnabled(true);
                textView.setClickable(true);
                textView.setFocusable(true);
                textView.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public final void onClick(View view) {
                        ProtectedBrowser.dismiss();
                    }
                });
                textView.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                    @Override
                    public final WindowInsets onApplyWindowInsets(View view, WindowInsets windowInsets) {
                        return ProtectedBrowser.lambda$install$1(activity, view, windowInsets);
                    }
                });
                textView.requestApplyInsets();
                View view = (View) field("geckoView");
                if (view != null && WATCHED.add(view)) {
                    view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                        @Override public void onLayoutChange(View current, int l, int t, int r, int b,
                                int ol, int ot, int oright, int ob) {
                            if (current.isAttachedToWindow()) sync();
                        }
                    });
                }
                sync();
            }
        } catch (Throwable thCaught) {
            Log.w("SpotishitBrowser", "return control unavailable=" + thCaught.getClass().getSimpleName());
        }
    }

    static /* synthetic */ WindowInsets lambda$install$1(Activity activity, View view, WindowInsets windowInsets) {
        ViewGroup.LayoutParams layoutParams = view.getLayoutParams();
        if (layoutParams instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams layoutParams2 = (FrameLayout.LayoutParams) layoutParams;
            int systemWindowInsetTop = windowInsets.getSystemWindowInsetTop() + dp(activity, 8);
            if (layoutParams2.topMargin != systemWindowInsetTop) {
                layoutParams2.topMargin = systemWindowInsetTop;
                view.setLayoutParams(layoutParams2);
            }
        }
        return windowInsets;
    }

    public static void sync() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public final void run() {
                    ProtectedBrowser.sync();
                }
            });
            return;
        }
        try {
            View view = (View) field("geckoView");
            TextView textView = (TextView) field("returnToAppControl");
            boolean zVisible = POLICY.visible(Boolean.TRUE.equals(field("browserVisible")));
            int i = 0;
            if (!zVisible) {
                set("browserVisible", false);
            }
            if (view != null) {
                float fHiddenOffset = zVisible ? 0.0f : ProtectedBrowserPolicy.hiddenOffset(view.getResources().getDisplayMetrics().widthPixels, view.getWidth());
                if (view.getTranslationX() != fHiddenOffset) {
                    view.setTranslationX(fHiddenOffset);
                }
                if (zVisible) {
                    if (view.getParent() instanceof ViewGroup) {
                        ViewGroup viewGroup = (ViewGroup) view.getParent();
                        int childCount = viewGroup.getChildCount();
                        int i2 = childCount - 1;
                        if (textView != null && textView.getParent() == viewGroup) {
                            i2 = childCount - 2;
                        }
                        if (viewGroup.indexOfChild(view) != i2) {
                            view.bringToFront();
                        }
                    }
                } else if (view.hasFocus()) {
                    view.clearFocus();
                }
            }
            if (textView != null) {
                if (!zVisible) {
                    i = 8;
                }
                textView.setVisibility(i);
                if (zVisible) {
                    textView.setEnabled(true);
                    if (textView.getParent() instanceof ViewGroup) {
                        ViewGroup viewGroup2 = (ViewGroup) textView.getParent();
                        if (viewGroup2.indexOfChild(textView) != viewGroup2.getChildCount() - 1) {
                            textView.bringToFront();
                        }
                    }
                }
            }
            if (zVisible) {
                desktop(field("geckoSession"));
            }
        } catch (Throwable thCaught) {
            Log.w("SpotishitBrowser", "surface sync unavailable=" + thCaught.getClass().getSimpleName());
        }
    }

    public static boolean dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            java.util.concurrent.FutureTask<Boolean> task =
                    new java.util.concurrent.FutureTask<>(ProtectedBrowser::dismissOnMain);
            if (!MAIN.post(task)) return false;
            try {
                return task.get(1500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failed) {
                return false;
            } finally {
                if (!task.isDone()) {
                    task.cancel(false);
                    MAIN.removeCallbacks(task);
                }
            }
        }
        return dismissOnMain();
    }

    private static boolean dismissOnMain() {
        try {
            View view = (View) field("geckoView");
            boolean z2 = Boolean.TRUE.equals(field("browserVisible")) || Boolean.TRUE.equals(field("browserShownForLogin")) || (view != null && view.getTranslationX() == 0.0f);
            try {
                POLICY.dismiss();
                set("browserVisible", false);
                set("browserShownForLogin", false);
                Object objField = field("geckoSession");
                desktop(objField);
                if (objField != null) {
                    objField.getClass().getMethod("setFocused", Boolean.TYPE).invoke(objField, false);
                }
                if (view != null) {
                    InputMethodManager inputMethodManager = (InputMethodManager) view.getContext().getSystemService("input_method");
                    if (inputMethodManager != null) {
                        inputMethodManager.hideSoftInputFromWindow(view.getWindowToken(), 0);
                    }
                    ProtectedDiagnostics.record(view.getContext(), "Firefox dismissed to app; desktop retained; no reload");
                }
                Class<?> cls = Class.forName(OWNER);
                Method declaredMethod = cls.getDeclaredMethod("setStatus", String.class, String.class);
                declaredMethod.setAccessible(true);
                declaredMethod.invoke(cls.getField("INSTANCE").get(null), "Firefox Spotify player in background", null);
            } catch (Throwable thCaught) {
                Log.w("SpotishitBrowser", "dismiss unavailable=" + thCaught.getClass().getSimpleName());
            } finally {
                sync();
            }
            View current = (View) field("geckoView");
            View button = (View) field("returnToAppControl");
            return z2 && !POLICY.allowShow()
                    && Boolean.FALSE.equals(field("browserVisible"))
                    && Boolean.FALSE.equals(field("browserShownForLogin"))
                    && (current == null || !current.isAttachedToWindow()
                        || current.getVisibility() != View.VISIBLE
                        || current.getTranslationX() >= ProtectedBrowserPolicy.hiddenOffset(
                                current.getResources().getDisplayMetrics().widthPixels, current.getWidth()))
                    && (button == null || !button.isAttachedToWindow() || button.getVisibility() != View.VISIBLE);
        } catch (Throwable error) {
            Log.w("SpotishitBrowser", "dismiss unavailable=" + error.getClass().getSimpleName());
            return false;
        }
    }

    private static int dp(Context context, int i) {
        return Math.round(i * context.getResources().getDisplayMetrics().density);
    }

    private static Object field(String str) throws Exception {
        Field declaredField = Class.forName(OWNER).getDeclaredField(str);
        declaredField.setAccessible(true);
        return declaredField.get(null);
    }

    private static void set(String str, Object obj) throws Exception {
        Field declaredField = Class.forName(OWNER).getDeclaredField(str);
        declaredField.setAccessible(true);
        declaredField.set(null, obj);
    }
}
