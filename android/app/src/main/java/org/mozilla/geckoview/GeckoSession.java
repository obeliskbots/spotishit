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

package org.mozilla.geckoview;

/** Session handle that connects the player to the web engine.
 */
import android.content.Context;
import com.music.spotui.webengine.EngineSession;
import java.util.List;

public class GeckoSession {
    public interface EngineFactory {
        EngineSession create(GeckoSession session, Context context);
    }
    public interface ProgressDelegate {
        default void onPageStart(GeckoSession session, String url) {
        }

        default void onPageStop(GeckoSession session, boolean success) {
        }
    }

    public interface NavigationDelegate {
        int TARGET_WINDOW_NONE = 0;
        int TARGET_WINDOW_CURRENT = 1;
        int TARGET_WINDOW_NEW = 2;

        class LoadRequest {
            public final String uri;
            public final String triggerUri;
            public final int target;
            public final boolean isRedirect;
            public final boolean hasUserGesture;
            public final boolean isDirectNavigation;

            public LoadRequest(String uri, String triggerUri, int target, boolean isRedirect, boolean hasUserGesture, boolean isDirectNavigation) {
                this.uri = uri;
                this.triggerUri = triggerUri;
                this.target = target;
                this.isRedirect = isRedirect;
                this.hasUserGesture = hasUserGesture;
                this.isDirectNavigation = isDirectNavigation;
            }
        }

        default GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest request) {
            return null;
        }

        default void onLocationChange(GeckoSession session, String url, List<PermissionDelegate.ContentPermission> permissions, Boolean hasUserGesture) {
        }
    }

    public interface PermissionDelegate {
        int PERMISSION_GEOLOCATION = 0;
        int PERMISSION_DESKTOP_NOTIFICATION = 1;
        int PERMISSION_PERSISTENT_STORAGE = 2;
        int PERMISSION_XR = 3;
        int PERMISSION_AUTOPLAY_INAUDIBLE = 4;
        int PERMISSION_AUTOPLAY_AUDIBLE = 5;
        int PERMISSION_MEDIA_KEY_SYSTEM_ACCESS = 6;

        class ContentPermission {
            public static final int VALUE_ALLOW = 1;
            public static final int VALUE_DENY = 2;
            public static final int VALUE_PROMPT = 3;

            public final String uri;
            public final int permission;
            public final int value;

            public ContentPermission(String uri, int permission, int value) {
                this.uri = uri;
                this.permission = permission;
                this.value = value;
            }
        }

        default GeckoResult<Integer> onContentPermissionRequest(GeckoSession session, ContentPermission permission) {
            return null;
        }
    }

    private final GeckoSessionSettings settings;
    private final WebExtension.SessionController extensions = new WebExtension.SessionController();
    private ProgressDelegate progressDelegate;
    private NavigationDelegate navigationDelegate;
    private PermissionDelegate permissionDelegate;
    private MediaSession.Delegate mediaDelegate;
    private static volatile EngineFactory engineFactory;
    private EngineSession engine;
    private GeckoView host;
    private boolean open;

    public GeckoSession(GeckoSessionSettings settings) {
        this.settings = settings == null ? new GeckoSessionSettings.Builder().build() : settings;
    }

    public GeckoSessionSettings getSettings() {
        return settings;
    }

    public void open(GeckoRuntime runtime) {
        if (open) {
            return;
        }
        EngineFactory factory = engineFactory;
        if (factory == null) return;
        EngineSession created = factory.create(this, runtime.getContext());
        try {
            created.create();
        } catch (RuntimeException | Error failure) {
            created.destroy();
            throw failure;
        }
        engine = created;
        open = true;
        if (host != null) {
            engine.attach(host);
        }
    }

    /** Installs the engine factory supplied by an approved in-process plugin. */
    public static void setEngineFactory(EngineFactory factory) {
        engineFactory = factory;
    }

    public void close() {
        open = false;
        EngineSession value = engine;
        engine = null;
        if (value != null) {
            value.destroy();
        }
    }

    public boolean isOpen() {
        return open;
    }

    public void loadUri(String uri) {
        if (engine != null) {
            engine.load(uri);
        }
    }

    public void reload() {
        if (engine != null) {
            engine.reload();
        }
    }

    public void setFocused(boolean focused) {
        if (engine != null) {
            engine.setFocused(focused);
        }
    }

    public void setActive(boolean active) {
        if (engine != null) {
            engine.setActive(active);
        }
    }

    public void setPriorityHint(int hint) {
        if (engine != null) {
            engine.setPriority(hint);
        }
    }

    public void setProgressDelegate(ProgressDelegate delegate) {
        progressDelegate = delegate;
    }

    public ProgressDelegate getProgressDelegate() {
        return progressDelegate;
    }

    public void setNavigationDelegate(NavigationDelegate delegate) {
        navigationDelegate = delegate;
    }

    public NavigationDelegate getNavigationDelegate() {
        return navigationDelegate;
    }

    public void setPermissionDelegate(PermissionDelegate delegate) {
        permissionDelegate = delegate;
    }

    public PermissionDelegate getPermissionDelegate() {
        return permissionDelegate;
    }

    public void setMediaSessionDelegate(MediaSession.Delegate delegate) {
        mediaDelegate = delegate;
    }

    public MediaSession.Delegate getMediaSessionDelegate() {
        return mediaDelegate;
    }

    public WebExtension.SessionController getWebExtensionController() {
        return extensions;
    }

    public EngineSession engine() {
        return engine;
    }

    public void attachHost(GeckoView view) {
        host = view;
        if (engine != null) {
            engine.attach(view);
        }
    }

    public void detachHost(GeckoView view) {
        if (host == view) {
            host = null;
        }
        if (engine != null) {
            engine.detach(view);
        }
    }

    public Context hostContext() {
        return host == null ? null : host.getContext();
    }
}
