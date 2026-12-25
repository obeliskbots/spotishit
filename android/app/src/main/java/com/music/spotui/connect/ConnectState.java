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
package com.music.spotui.connect;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRoute2Info;
import android.media.MediaRouter;
import android.media.MediaRouter2;
import android.media.RouteDiscoveryPreference;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.music.spotui.threads.Workers;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * Tracks local audio output routes (Bluetooth, wired, USB, phone) and active remote Connect
 * output so the mini-player glyph and device picker stay synchronized.
 */
public final class ConnectState {
    public static final int PHONE = 0;
    public static final int BLUETOOTH = 1;
    public static final int WIRED = 2;
    public static final int USB = 3;
    public static final int REMOTE = 4;

    static final String TAG = "SpotishitConnect";
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final ExecutorService WORK = Workers.pool("Spotishit-connect", 2);

    private static final List<WeakReference<Runnable>> LISTENERS = new ArrayList<>();
    private static Context app;
    private static AudioManager audio;
    private static MediaRouter router;
    private static volatile Output local = new Output(PHONE, "This phone", "");
    private static volatile Remote remote;
    static volatile String title = "";
    static volatile String singer = "";
    private static long remoteGeneration;
    private static String lastLogged = "";
    private static MediaRouter2 systemRouter;
    private static final Runnable REFRESH = ConnectState::refresh;

    private ConnectState() { }

    public static final class Output {
        public final int kind;
        public final String name;
        public final String detail;
        Output(int kind, String name, String detail) {
            this.kind = kind;
            this.name = name;
            this.detail = detail;
        }
        public boolean external() { return kind != PHONE; }
        String key() { return kind + "|" + name; }
    }

    static final class Remote {
        final String id;
        final String name;
        final String type;
        final long since;
        Remote(String id, String name, String type) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.since = System.currentTimeMillis();
        }
    }

    static final class Device {
        final AudioDeviceInfo info;
        final int kind;
        final String name;
        Device(AudioDeviceInfo info, int kind, String name) {
            this.info = info;
            this.kind = kind;
            this.name = name;
        }
    }

    public static void init(Context context) {
        if (app != null || context == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Context copy = context.getApplicationContext();
            MAIN.post(() -> init(copy));
            return;
        }
        app = context.getApplicationContext();
        try {
            audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (audio != null) {
                audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
                    @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { refreshSoon(); }
                    @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { refreshSoon(); }
                }, MAIN);
            }
        } catch (Throwable error) {
            Log.w(TAG, "audio callback unavailable " + error.getClass().getSimpleName());
        }
        try {
            router = (MediaRouter) app.getSystemService(Context.MEDIA_ROUTER_SERVICE);
            if (router != null) {
                router.addCallback(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, new MediaRouter.SimpleCallback() {
                    @Override public void onRouteSelected(MediaRouter r, int type, MediaRouter.RouteInfo info) { refreshSoon(); }
                    @Override public void onRouteUnselected(MediaRouter r, int type, MediaRouter.RouteInfo info) { refreshSoon(); }
                    @Override public void onRouteChanged(MediaRouter r, MediaRouter.RouteInfo info) { refreshSoon(); }
                    @Override public void onRouteAdded(MediaRouter r, MediaRouter.RouteInfo info) { refreshSoon(); }
                    @Override public void onRouteRemoved(MediaRouter r, MediaRouter.RouteInfo info) { refreshSoon(); }
                });
            }
        } catch (Throwable error) {
            Log.w(TAG, "route callback unavailable " + error.getClass().getSimpleName());
        }
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                systemRouter = MediaRouter2.getInstance(app);
                systemRouter.registerControllerCallback(MAIN::post, new MediaRouter2.ControllerCallback() {
                    @Override public void onControllerUpdated(MediaRouter2.RoutingController controller) { refreshSoon(); }
                });
                systemRouter.registerRouteCallback(
                    MAIN::post,
                    new MediaRouter2.RouteCallback() {
                        @Override public void onRoutesUpdated(List<MediaRoute2Info> routes) { refreshSoon(); }
                    },
                    new RouteDiscoveryPreference.Builder(Collections.singletonList(MediaRoute2Info.FEATURE_LIVE_AUDIO), false).build()
                );
            } catch (Throwable error) {
                Log.w(TAG, "system route callback unavailable " + error.getClass().getSimpleName());
            }
        }
        refresh();
    }

    static void listen(Runnable listener) {
        synchronized (LISTENERS) { LISTENERS.add(new WeakReference<>(listener)); }
    }

    static void unlisten(Runnable listener) {
        synchronized (LISTENERS) {
            for (Iterator<WeakReference<Runnable>> it = LISTENERS.iterator(); it.hasNext(); ) {
                Runnable value = it.next().get();
                if (value == null || value == listener) it.remove();
            }
        }
    }

    static void notifyListeners() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(ConnectState::notifyListeners);
            return;
        }
        List<Runnable> copy = new ArrayList<>();
        synchronized (LISTENERS) {
            for (Iterator<WeakReference<Runnable>> it = LISTENERS.iterator(); it.hasNext(); ) {
                Runnable value = it.next().get();
                if (value == null) it.remove(); else copy.add(value);
            }
        }
        for (Runnable listener : copy) {
            try { listener.run(); } catch (Throwable ignored) { }
        }
    }

    static void refreshSoon() {
        MAIN.removeCallbacks(REFRESH);
        refresh();
        MAIN.postDelayed(REFRESH, 250);
    }

    public static Output output() {
        Remote active = remote;
        if (active != null) return new Output(REMOTE, active.name, active.type);
        return local;
    }

    static Output local() { return local; }

    static Remote remote() { return remote; }

    /** Whether the song plays, and its quality, as an open Connect sheet shows them. */
    private static boolean playing;
    private static String quality = "";

    /** Called on the main thread when the song, its quality or the play state changes; an open sheet follows. */
    static void updateNowPlaying(String songTitle, String songSinger, boolean nowPlaying, String nowQuality) {
        String newTitle = songTitle == null ? "" : songTitle;
        String newSinger = songSinger == null ? "" : songSinger;
        String newQuality = nowQuality == null ? "" : nowQuality;
        if (newTitle.equals(title) && newSinger.equals(singer) && nowPlaying == playing && newQuality.equals(quality)) return;
        title = newTitle;
        singer = newSinger;
        playing = nowPlaying;
        quality = newQuality;
        notifyListeners();
    }

    static int kindOf(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case 23:
            case 26:
            case 27:
            case 30:
                return BLUETOOTH;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_LINE_ANALOG:
            case AudioDeviceInfo.TYPE_AUX_LINE:
                return WIRED;
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY:
            case AudioDeviceInfo.TYPE_DOCK:
                return USB;
            default:
                return PHONE;
        }
    }

    static String fallbackName(int kind) {
        return kind == BLUETOOTH ? "Bluetooth"
            : kind == WIRED ? "Headphones"
            : kind == USB ? "USB audio"
            : "This phone";
    }

    static List<Device> devices() {
        List<Device> result = new ArrayList<>();
        if (audio == null) return result;
        try {
            for (AudioDeviceInfo info : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int kind = kindOf(info.getType());
                if (kind == PHONE) continue;
                CharSequence product = info.getProductName();
                String name = product == null ? "" : product.toString().trim();
                if (name.isEmpty() || name.equalsIgnoreCase(Build.MODEL)) name = fallbackName(kind);
                boolean duplicate = false;
                for (Device existing : result) {
                    if (existing.kind == kind && existing.name.equals(name)) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) result.add(new Device(info, kind, name));
            }
        } catch (Throwable ignored) { }
        return result;
    }

    static void refresh() {
        if (app == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(ConnectState::refresh);
            return;
        }
        List<Device> devices = devices();
        String routeName = "";
        int routeType = -1;
        try {
            if (router != null) {
                MediaRouter.RouteInfo selected = router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO);
                if (selected != null) {
                    CharSequence name = selected.getName(app);
                    routeName = name == null ? "" : name.toString().trim();
                    routeType = selected.getDeviceType();
                }
            }
        } catch (Throwable ignored) { }
        int systemType = -1;
        String systemName = "";
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                List<MediaRoute2Info> routes = systemRouter == null ? null : systemRouter.getSystemController().getSelectedRoutes();
                if (routes != null && !routes.isEmpty()) {
                    MediaRoute2Info route = routes.get(0);
                    systemType = route.getType();
                    CharSequence name = route.getName();
                    systemName = name == null ? "" : name.toString().trim();
                }
            } catch (Throwable ignored) { }
        }
        Output next = choose(devices, routeType, routeName, systemType, systemName);
        String trace = next.key() + " route=" + routeType + ":" + routeName + " system=" + systemType + ":" + systemName + " devices=" + devices.size();
        if (!trace.equals(lastLogged)) {
            lastLogged = trace;
            Log.d(TAG, "output " + trace);
        }
        boolean changed = !next.key().equals(local.key());
        local = next;
        if (changed) notifyListeners();
    }

    static Output choose(List<Device> devices, int routeType, String routeName, int systemType, String systemName) {
        int kind = PHONE;
        String name = "";
        if (systemType >= 0) {
            kind = kindOf(systemType);
            name = systemName;
        } else if (routeType == MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH) {
            for (Device device : devices) {
                if (device.kind == BLUETOOTH) {
                    kind = BLUETOOTH;
                    name = generic(routeName) ? device.name : routeName;
                    break;
                }
            }
        } else {
            for (Device device : devices) {
                if (device.kind == WIRED || device.kind == USB) {
                    kind = device.kind;
                    name = device.name;
                    break;
                }
            }
        }
        if (kind != PHONE) {
            boolean connected = false;
            for (Device device : devices) {
                if (device.kind == kind) {
                    connected = true;
                    if (generic(name)) name = device.name;
                    break;
                }
            }
            if (!connected) {
                kind = PHONE;
                name = "This phone";
            }
        }
        if (generic(name)) name = fallbackName(kind);
        if (kind == PHONE) name = "This phone";
        return new Output(kind, name, "");
    }

    private static boolean generic(String name) {
        if (name == null || name.isEmpty()) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("bluetooth") || lower.equals("phone") || lower.equals("device") || lower.equals("this phone");
    }

    static void setRemote(String id, String name, String type) {
        synchronized (ConnectState.class) {
            remote = new Remote(id, name, type);
            remoteGeneration++;
        }
        notifyListeners();
    }

    /**
     * Makes the Spotify device the listener picked the output. A speaker or a TV that was the
     * output is left first; it would otherwise keep receiving the phone's controls, and the picked
     * device would not be shown.
     */
    static void chooseRemote(String id, String name, String type) {
        Remote before = remote();
        if (before != null && (before.id.startsWith(com.music.spotui.tvsync.TvCast.OUTPUT_PREFIX)
            || before.id.startsWith(com.music.spotui.cast.SpeakerCast.OUTPUT_PREFIX))) {
            clearRemote(true);
        }
        setRemote(id, name, type);
        RemoteFollow.refresh();
    }

    /**
     * Makes a device that is not a Spotify Connect device (a paired Spotishit TV) the output, so
     * the picker and the mini-player glyph show it.
     */
    public static void setExternalRemote(String id, String name, String type) {
        setRemote(id, name, type);
    }

    /** Drops an output set by {@link #setExternalRemote} without sending anything to it. */
    public static void clearExternalRemote() {
        synchronized (ConnectState.class) {
            if (remote == null) return;
            remote = null;
            remoteGeneration++;
        }
        notifyListeners();
    }

    /** Raised at each account change, so a Connect transfer answered afterwards is not shown (M45). */
    private static volatile long accountMark;

    /** The account mark now, read before a transfer starts (see {@link #accountChanged}). */
    static long accountMark() {
        return accountMark;
    }

    /** True when the account changed since [mark] was read with {@link #accountMark}. */
    static boolean accountChanged(long mark) {
        return accountMark != mark;
    }

    /**
     * Forgets the Spotify Connect output of the account that was signed in, without sending a
     * command to the device, when the account data is retired (sign-in, sign-out, switch). A paired
     * Spotishit TV or a speaker chosen as output is not an account's device and stays (M45).
     */
    static void forgetAccountRemote() {
        boolean cleared = false;
        synchronized (ConnectState.class) {
            accountMark++;
            Remote previous = remote;
            if (previous != null
                    && !previous.id.startsWith(com.music.spotui.tvsync.TvCast.OUTPUT_PREFIX)
                    && !previous.id.startsWith(com.music.spotui.cast.SpeakerCast.OUTPUT_PREFIX)) {
                remote = null;
                remoteGeneration++;
                cleared = true;
            }
        }
        if (cleared) notifyListeners();
    }

    static void clearRemote(boolean pauseRemote) {
        Remote previous;
        synchronized (ConnectState.class) {
            previous = remote;
            remote = null;
            remoteGeneration++;
        }
        if (previous == null) return;
        notifyListeners();
        if (previous.id.startsWith(com.music.spotui.tvsync.TvCast.OUTPUT_PREFIX)) {
            com.music.spotui.tvsync.TvCast.INSTANCE.onOutputCleared(pauseRemote);
            return;
        }
        if (previous.id.startsWith(com.music.spotui.cast.SpeakerCast.OUTPUT_PREFIX)) {
            com.music.spotui.cast.SpeakerCast.INSTANCE.onOutputCleared(pauseRemote);
            return;
        }
        RemoteFollow.onOutputCleared();
        if (pauseRemote) {
            WORK.execute(() -> {
                try { ConnectManager.pauseRemote(previous.id); }
                catch (Throwable error) { Log.w(TAG, "remote pause failed " + error.getMessage()); }
            });
        }
    }

}
