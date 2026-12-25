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

package com.music.spotui;

import android.app.Application;
import android.content.Context;
import java.lang.reflect.Method;

/** The application context for code that has no context of its own. */
public final class AppContext {
    private static volatile Method currentApplication;

    private AppContext() {
    }

    /**
     * Returns the running application, or null before it exists. Android's own record is read
     * because {@code MyApplication.instance} is not set yet while content providers start; it is a
     * hidden system method, so it has to be called by name.
     */
    public static Context get() {
        try {
            Method method = currentApplication;
            if (method == null) {
                method = Class.forName("android.app.ActivityThread").getMethod("currentApplication");
                currentApplication = method;
            }
            return (Application) method.invoke(null);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }
}
