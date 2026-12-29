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

package com.music.spotui.lyrics;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.Surface;
import com.music.spotui.ui.components.BackdropSteps;
import com.music.spotui.ui.components.FramePace;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Draws the moving backdrop with OpenGL into the texture of a {@link SpicyBackdrop}, on a thread of
 * its own. Used where the system has no {@code RuntimeShader} for {@link SpicyCanvas}.
 */
final class SpicyGpu {
    private static final String LOG_TAG = "SpicyRenderer";

    /** How long the OpenGL context is kept after the backdrop was hidden. */
    private static final long SUSPEND_DELAY_MS = 3000;

    /** How long a new cover takes to replace the one before. */
    private static final long COVER_CHANGE_MS = 700;

    /** The shortest time between frames while neither a beat nor a new cover moves the picture. */
    private static final long CALM_FRAME_MS = 50;

    /** The drift speed above which the picture follows a beat. */
    private static final float BEAT_SPEED = 1.05f;

    /** Two triangles that fill the picture, as x and y of each corner. */
    private static final float[] CORNERS = {-1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1};

    private final HandlerThread thread = new HandlerThread("SpicyGpu");
    private final Handler work;
    private final Surface surface;

    /** Milliseconds between frames while a beat moves the picture or the cover changes; never less than 50 otherwise. */
    private final long frameMs;

    /** Milliseconds between two refreshes of the display. */
    private final long refreshMs;

    private final FloatBuffer corners =
            ByteBuffer.allocateDirect(CORNERS.length * Float.BYTES)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer();

    /** Places the frames on the steps that the other animations of the app follow too. */
    private final FramePace pace = new FramePace();

    private final Choreographer.FrameCallback frame = time -> draw();
    private final Runnable suspend = this::suspendWhileHidden;

    // The OpenGL context and the shader program. They exist while the backdrop is shown, and belong
    // to the thread.
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private int program;
    private int positionAttribute;
    private int previousCoverUniform;
    private int currentCoverUniform;
    private int timeUniform;
    private int blendUniform;
    private int resolutionUniform;

    /** The textures of the cover before and of the one shown now. */
    private final int[] textures = new int[2];

    private final int[] width = new int[1];
    private final int[] height = new int[1];

    // What the thread draws.
    private SpicyArt.Entry current;
    private long lastFrameAt;
    private long coverChangedAt;
    private float time;
    private float speed = .1f;

    // What the main thread asks for.
    private volatile SpicyArt.Entry next;
    private volatile boolean active;
    private volatile boolean closed;
    private volatile boolean playing;
    private volatile float targetSpeed = .1f;

    /** Whether a cover was handed to the graphics, so that frames show a picture. */
    volatile boolean hasImage;

    SpicyGpu(SurfaceTexture texture, int width, int height, long frameMs, float refreshRate) {
        this.frameMs = frameMs;
        refreshMs = Math.round(1000 / Math.max(30, refreshRate));
        texture.setDefaultBufferSize(width, height);
        surface = new Surface(texture);
        corners.put(CORNERS).position(0);
        thread.start();
        work = new Handler(thread.getLooper());
        work.post(this::start);
    }

    /** Shows {@code entry}; a cover before it is blended over. */
    void image(SpicyArt.Entry entry) {
        next = entry;
        if (!closed) work.post(this::draw);
    }

    /** Sets whether the backdrop is seen, whether it moves, and the drift speed it moves towards. */
    void state(boolean visible, boolean playing, float targetSpeed) {
        boolean changed = active != visible || this.playing != playing;
        this.playing = playing;
        this.targetSpeed = targetSpeed;
        active = visible;
        if (changed && !closed) work.post(this::applyState);
    }

    void release() {
        if (closed) return;
        closed = true;
        active = false;
        work.removeCallbacksAndMessages(null);
        work.post(this::end);
    }

    private void start() {
        try {
            createContext();
            draw();
            work.postDelayed(suspend, SUSPEND_DELAY_MS);
        } catch (Throwable error) {
            Log.e(LOG_TAG, "GPU initialization failed", error);
            release();
        }
    }

    private void applyState() {
        Choreographer.getInstance().removeFrameCallback(frame);
        pace.restart();
        work.removeCallbacks(suspend);
        lastFrameAt = 0;
        if (active) {
            try {
                if (program == 0 && !closed) createContext();
            } catch (Throwable error) {
                android.util.Log.w("Spotishit", "lyrics backdrop context not created", error);
                release();
                return;
            }
            draw();
        } else {
            work.postDelayed(suspend, SUSPEND_DELAY_MS);
        }
    }

    private void suspendWhileHidden() {
        if (!active && !closed) destroyContext();
    }

    private void end() {
        destroyContext();
        surface.release();
        current = null;
        next = null;
        thread.quitSafely();
    }

    private void createContext() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            throw new IllegalStateException("EGL initialize");
        }
        EGLConfig config = chooseConfig();
        int[] contextAttributes = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT, contextAttributes, 0);
        window = EGL14.eglCreateWindowSurface(
                display, config, surface, new int[] {EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, window, window, context)) {
            throw new IllegalStateException("EGL surface");
        }
        createProgram();
        createTextures();
    }

    private EGLConfig chooseConfig() {
        int[] attributes = {
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0);
        if (count[0] == 0) throw new IllegalStateException("EGL config");
        return configs[0];
    }

    private void createProgram() {
        program = GLES20.glCreateProgram();
        int vertexShader = compile(GLES20.GL_VERTEX_SHADER, SpicyShaders.VERTEX);
        int fragmentShader = compile(GLES20.GL_FRAGMENT_SHADER, SpicyShaders.FRAGMENT);
        GLES20.glAttachShader(program, vertexShader);
        GLES20.glAttachShader(program, fragmentShader);
        GLES20.glLinkProgram(program);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
        GLES20.glDeleteShader(vertexShader);
        GLES20.glDeleteShader(fragmentShader);

        positionAttribute = GLES20.glGetAttribLocation(program, "a_position");
        previousCoverUniform = GLES20.glGetUniformLocation(program, "u_previous");
        currentCoverUniform = GLES20.glGetUniformLocation(program, "u_current");
        timeUniform = GLES20.glGetUniformLocation(program, "u_time");
        blendUniform = GLES20.glGetUniformLocation(program, "u_blend");
        resolutionUniform = GLES20.glGetUniformLocation(program, "u_resolution");
    }

    private static int compile(int kind, String source) {
        int shader = GLES20.glCreateShader(kind);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    private void createTextures() {
        GLES20.glGenTextures(2, textures, 0);
        for (int texture : textures) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
            setTextureParameter(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            setTextureParameter(GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            setTextureParameter(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            setTextureParameter(GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        }
    }

    private static void setTextureParameter(int name, int value) {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, name, value);
    }

    private void destroyContext() {
        if (display == EGL14.EGL_NO_DISPLAY) return;
        GLES20.glDeleteTextures(2, textures, 0);
        if (program != 0) GLES20.glDeleteProgram(program);
        EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window);
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
        EGL14.eglTerminate(display);
        EGL14.eglReleaseThread();
        display = EGL14.EGL_NO_DISPLAY;
        context = EGL14.EGL_NO_CONTEXT;
        window = EGL14.EGL_NO_SURFACE;
        program = 0;
        current = null;
        hasImage = false;
    }

    /** Draws a frame and asks for the next one while the picture moves. */
    private void draw() {
        if (closed || program == 0) return;
        Choreographer.getInstance().removeFrameCallback(frame);
        try {
            long now = SystemClock.uptimeMillis();
            takeNextCover(now);
            if (!hasImage) return;
            advance(now);
            drawFrame(now);
            if (active && !closed && (playing || coverChanging(now))) queueFrame();
        } catch (Throwable error) {
            if (!closed) Log.e(LOG_TAG, "GPU frame failed", error);
            release();
        }
    }

    private void takeNextCover(long now) {
        SpicyArt.Entry cover = next;
        if (cover == null || cover == current) return;
        int previousTexture = textures[0];
        textures[0] = textures[1];
        textures[1] = previousTexture;
        upload(textures[1], cover);
        if (current == null) {
            // There is no cover to blend over, so the first one is shown at once.
            upload(textures[0], cover);
            coverChangedAt = 0;
        } else {
            coverChangedAt = now;
        }
        current = cover;
        hasImage = true;
    }

    private static void upload(int texture, SpicyArt.Entry cover) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, cover.blurred, 0);
    }

    /** Moves the drift on by the time since the last frame, at a speed that nears its target. */
    private void advance(long now) {
        float seconds = lastFrameAt == 0 ? 0 : Math.min(.1f, (now - lastFrameAt) / 1000f);
        lastFrameAt = now;
        speed += (targetSpeed - speed) * (1 - (float) Math.exp(-seconds * 3));
        time += seconds * speed;
    }

    private void drawFrame(long now) {
        EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, width, 0);
        EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, height, 0);
        GLES20.glViewport(0, 0, width[0], height[0]);
        GLES20.glUseProgram(program);
        corners.position(0);
        GLES20.glVertexAttribPointer(positionAttribute, 2, GLES20.GL_FLOAT, false, 0, corners);
        GLES20.glEnableVertexAttribArray(positionAttribute);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0]);
        GLES20.glUniform1i(previousCoverUniform, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[1]);
        GLES20.glUniform1i(currentCoverUniform, 1);

        float blend = coverChangedAt == 0
                ? 1
                : Math.min(1, (now - coverChangedAt) / (float) COVER_CHANGE_MS);
        GLES20.glUniform1f(timeUniform, time);
        GLES20.glUniform1f(blendUniform, blend);
        GLES20.glUniform2f(resolutionUniform, width[0], height[0]);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6);
        EGL14.eglSwapBuffers(display, window);
    }

    private boolean coverChanging(long now) {
        return coverChangedAt != 0 && now - coverChangedAt < COVER_CHANGE_MS;
    }

    /**
     * Asks for the next frame. It is drawn one display refresh before its step: the window shows it with
     * the refresh after that, which is the one the other animations on the screen draw in.
     */
    private void queueFrame() {
        // Drawing took a part of the time until the step.
        long now = SystemClock.uptimeMillis();
        boolean moving = targetSpeed > BEAT_SPEED || coverChanging(now);
        long wait = pace.untilNext(now, moving ? frameMs : Math.max(frameMs, CALM_FRAME_MS));
        BackdropSteps.next(now + wait);
        Choreographer.getInstance().postFrameCallbackDelayed(frame, Math.max(0, wait - refreshMs));
    }
}
