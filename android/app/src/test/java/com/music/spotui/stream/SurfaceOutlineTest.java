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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.content.Context;
import androidx.compose.foundation.shape.RoundedCornerShape;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.graphics.Shape;
import java.lang.ref.WeakReference;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The outline around the app's surfaces, which follows the shapes of {@link LookUi#round}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class SurfaceOutlineTest {
    /** The app's name for the raised surface, packed as Compose keeps a colour. */
    private static final long RAISED = (long) ThemeStore.DEFAULT[2] << 32;

    private final Context context = RuntimeEnvironment.getApplication();

    @After
    public void tearDown() {
        Looks.save(context, new Looks.Look("Classic"));
        LookUi.init(context);
    }

    /** Saves a look with outlined surfaces and [corners] times the usual radius. */
    private void show(float corners) {
        Looks.Look look = new Looks.Look("Outline");
        look.set(Looks.SURFACES, Looks.OUTLINED_SURFACES);
        look.set(Looks.CORNERS, corners);
        Looks.save(context, look);
        LookUi.init(context);
    }

    /** The number of parts that draw a surface of [shape]: its fill and its outline. */
    private static int parts(Shape shape) {
        long color = ThemeStore.packed(RAISED);
        return LookUi.bg(Modifier.Companion, color, shape)
                .foldIn(0, (count, part) -> count + 1);
    }

    @Test
    public void theOutlineStaysAfterTheShapesOfTheLookBeforeAreGone() throws Exception {
        show(1f);
        RoundedCornerShape before = LookUi.round(12);
        assertEquals(2, parts(before));

        // Another look and back again: the same radius with a new shape.
        show(1.5f);
        show(1f);
        RoundedCornerShape now = LookUi.round(12);
        assertNotSame(before, now);
        assertEquals(2, parts(now));

        WeakReference<Object> gone = new WeakReference<>(before);
        before = null;
        for (int i = 0; i < 50 && gone.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(gone.get());
        assertEquals(2, parts(now));
    }
}
