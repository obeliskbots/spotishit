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

import android.content.Context;
import android.view.View;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function2;

final class DeskHost {
    interface Body {
        void compose(Object composer) throws Throwable;
    }

    private static Method theme;
    private static Class<?> composeView;
    private static Method setContent;

    private DeskHost() {
    }

    static View view(Context c, final Body body) throws Exception {
        if (composeView == null) {
            composeView = Class.forName("androidx.compose.ui.platform.ComposeView");
            setContent = composeView.getMethod("setContent", Function2.class);
            theme = DeskKit.method(Class.forName("com.music.spotui.ui.theme.ThemeKt"), "SpotuiTheme", 6);
        }
        View v = (View) composeView.getConstructor(Context.class).newInstance(c);
        final Restartable inner = new Restartable(body);
        Function2<Object, Object, Object> outer = new Function2<Object, Object, Object>() {
            public Object invoke(Object composer, Object changed) {
                call(theme, null, Boolean.FALSE, Boolean.FALSE, inner, composer, Integer.valueOf(0), Integer.valueOf(3));
                return DeskKit.unit();
            }
        };
        setContent.invoke(v, outer);
        return v;
    }

    static void android(final kotlin.jvm.functions.Function1<Object, Object> factory, final kotlin.jvm.functions.Function1<Object, Object> update, Object composer) {
        Object modifier = DeskKit.field(null, "androidx.compose.ui.Modifier", "Companion");
        modifier = DeskKit.statik("androidx.compose.foundation.layout.SizeKt", "fillMaxWidth$default", modifier, Float.valueOf(0f), Integer.valueOf(1), null);
        Method method = composable("androidx.compose.ui.viewinterop.AndroidView_androidKt", "AndroidView", 6);
        call(method, null, factory, modifier, update, composer, Integer.valueOf(0), Integer.valueOf(0));
    }

    static Object call(Method m, Object target, Object... args) {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw unchecked(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static RuntimeException unchecked(Throwable t) {
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        if (t instanceof Error) {
            throw (Error) t;
        }
        return new IllegalStateException(t);
    }

    static Method composable(String owner, String name, int count) {
        try {
            return DeskKit.method(Class.forName(owner), name, count);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static Function0<Object> action(final Runnable r) {
        return new Function0<Object>() {
            public Object invoke() {
                try {
                    r.run();
                } catch (Throwable error) {
                    android.util.Log.w(Desk.TAG, "action failed", error);
                }
                return DeskKit.unit();
            }
        };
    }

    static final class Restartable implements Function2<Object, Object, Object> {
        private static final int KEY = 0x5d35c0de;
        private final Body body;
        private Method start;
        private Method end;
        private Method update;

        Restartable(Body body) {
            this.body = body;
        }

        public Object invoke(Object composer, Object changed) {
            try {
                if (start == null) {
                    start = DeskKit.method(composer.getClass(), "startRestartGroup", 1);
                    end = DeskKit.method(composer.getClass(), "endRestartGroup", 0);
                }
                Object c = start.invoke(composer, Integer.valueOf(KEY));
                body.compose(c);
                Object scope = end.invoke(c);
                if (scope != null) {
                    if (update == null) {
                        update = DeskKit.method(scope.getClass(), "updateScope", 1);
                    }
                    update.invoke(scope, this);
                }
            } catch (InvocationTargetException e) {
                throw unchecked(e.getCause());
            } catch (Throwable t) {
                throw unchecked(t);
            }
            return DeskKit.unit();
        }
    }
}
