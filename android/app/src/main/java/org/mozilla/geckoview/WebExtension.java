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

/** Web extension model and message, port and tab delegate types.
 */
import com.music.spotui.webengine.EngineSession;
import org.json.JSONObject;

public class WebExtension {
    public interface MessageDelegate {
        default void onConnect(Port port) {
        }

        default GeckoResult<Object> onMessage(String nativeApp, Object message, MessageSender sender) {
            return null;
        }
    }

    public interface PortDelegate {
        default void onPortMessage(Object message, Port port) {
        }

        default void onDisconnect(Port port) {
        }
    }

    public interface SessionTabDelegate {
        default GeckoResult<AllowOrDeny> onUpdateTab(WebExtension extension, GeckoSession session, UpdateTabDetails details) {
            return null;
        }

        default GeckoResult<AllowOrDeny> onCloseTab(WebExtension extension, GeckoSession session) {
            return null;
        }
    }

    public static class UpdateTabDetails {
        public final Boolean active;
        public final Boolean autoDiscardable;
        public final Boolean highlighted;
        public final Boolean muted;
        public final Boolean pinned;
        public final String url;

        public UpdateTabDetails(Boolean muted, String url) {
            this.active = null;
            this.autoDiscardable = null;
            this.highlighted = null;
            this.muted = muted;
            this.pinned = null;
            this.url = url;
        }
    }

    public static class PermissionPromptResponse {
        public final Boolean isPermissionsGranted;
        public final Boolean isPrivateModeGranted;
        public final Boolean isTechnicalAndInteractionDataGranted;

        public PermissionPromptResponse(Boolean permissions, Boolean privateMode, Boolean technicalData) {
            this.isPermissionsGranted = permissions;
            this.isPrivateModeGranted = privateMode;
            this.isTechnicalAndInteractionDataGranted = technicalData;
        }
    }

    public static class MetaData {
        public final String version;
        public final boolean enabled;

        public MetaData(String version, boolean enabled) {
            this.version = version;
            this.enabled = enabled;
        }
    }

    public static class MessageSender {
        public static final int ENV_TYPE_EXTENSION = 1;
        public static final int ENV_TYPE_CONTENT_SCRIPT = 2;

        public final WebExtension webExtension;
        public final GeckoSession session;
        public final String url;
        public final int environmentType;

        public MessageSender(WebExtension webExtension, GeckoSession session, String url, int environmentType) {
            this.webExtension = webExtension;
            this.session = session;
            this.url = url;
            this.environmentType = environmentType;
        }

        public boolean isTopLevel() {
            return true;
        }
    }

    public static class Port {
        public final String name;
        private final int id;
        private final EngineSession engine;
        private PortDelegate delegate;
        private boolean closed;

        public Port(String name, int id, EngineSession engine) {
            this.name = name;
            this.id = id;
            this.engine = engine;
        }

        public int getId() {
            return id;
        }

        public void setDelegate(PortDelegate value) {
            delegate = value;
        }

        public PortDelegate getDelegate() {
            return delegate;
        }

        public boolean isClosed() {
            return closed;
        }

        public void postMessage(JSONObject message) {
            if (closed || message == null) {
                return;
            }
            engine.deliverToPage(id, message);
        }

        public void disconnect() {
            if (closed) {
                return;
            }
            closed = true;
            engine.disconnectPage(id);
        }

        public void remoteClosed() {
            if (closed) {
                return;
            }
            closed = true;
            PortDelegate value = delegate;
            if (value != null) {
                value.onDisconnect(this);
            }
        }
    }

    public static class SessionController {
        private WebExtension bridge;
        private MessageDelegate messageDelegate;
        private final java.util.Map<String, MessageDelegate> messageDelegates = new java.util.HashMap<>();
        private SessionTabDelegate tabDelegate;
        private final java.util.Map<String, SessionTabDelegate> tabDelegates = new java.util.HashMap<>();

        public void setMessageDelegate(WebExtension extension, MessageDelegate delegate, String nativeApp) {
            bridge = extension;
            messageDelegate = delegate;
            if (extension != null) messageDelegates.put(extension.id, delegate);
        }

        public void setTabDelegate(WebExtension extension, SessionTabDelegate delegate) {
            tabDelegate = delegate;
            if (extension != null) tabDelegates.put(extension.id, delegate);
        }

        public MessageDelegate getMessageDelegate() {
            return messageDelegate;
        }

        public MessageDelegate getMessageDelegate(WebExtension extension) {
            if (extension != null && messageDelegates.containsKey(extension.id)) return messageDelegates.get(extension.id);
            return messageDelegate;
        }

        public SessionTabDelegate getTabDelegate() {
            return tabDelegate;
        }

        public SessionTabDelegate getTabDelegate(WebExtension extension) {
            if (extension != null && tabDelegates.containsKey(extension.id)) return tabDelegates.get(extension.id);
            return tabDelegate;
        }

        public WebExtension getExtension() {
            return bridge;
        }
    }

    public final String id;
    public final MetaData metaData;
    private MessageDelegate runtimeDelegate;

    public WebExtension(String id, String version, boolean enabled) {
        this.id = id;
        this.metaData = new MetaData(version, enabled);
    }

    public void setMessageDelegate(MessageDelegate delegate, String nativeApp) {
        runtimeDelegate = delegate;
    }

    public MessageDelegate getMessageDelegate() {
        return runtimeDelegate;
    }
}
