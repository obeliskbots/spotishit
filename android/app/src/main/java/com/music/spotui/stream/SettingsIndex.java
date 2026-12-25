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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The list of settings that the search field on the Settings home can find: every Settings page
 * and the rows inside them that people look for by name.
 *
 * <p>Titles and page names are the exact English strings the pages pass to Lang, so a result shows
 * the same words as the page and the opened page can point out the row by its heading. Keywords
 * hold other words for the same setting. {@code SettingsIndexTest} checks that every title and
 * page name still appears as a string in the app's sources and that every target is opened by
 * {@link SettingsHome}, so a renamed row or page fails the unit tests instead of silently going
 * missing from search. When a row is added to or renamed on a Settings page, update it here.
 *
 * <p>The class holds no Android code, so the list can be read by JVM unit tests.
 */
public final class SettingsIndex {
    private SettingsIndex() { }

    // Targets: the pages SettingsHome knows how to open for a result.
    public static final String APPEARANCE = "appearance", SOUND = "sound", PLAYBACK = "playback", CONTROLS = "controls",
            STORAGE = "storage", BATTERY = "battery", ACCOUNT = "account", ABOUT = "about", LANGUAGE = "language", EXTENSIONS = "extensions", TV = "tv",
            VIBES = "vibes", STYLE = "style", COLOURS = "colours", GLOW = "glow", SEEK_BAR = "seek-bar", DESIGNS = "designs", FONT = "font", LIBRARY = "library", MINI = "mini", APP_ICON = "app-icon",
            WIDGETS = "widgets", LOCK_SCREEN = "lock-screen", HOME_LAYOUT = "home-layout", NOW_LAYOUT = "now-layout",
            EQUALIZER = "equalizer", EQ_DEVICES = "equalizer-devices", HEADPHONES = "headphones",
            LEVELLING = "levelling", SPEED = "speed", BALANCE = "balance", EFFECTS = "effects", TRANSITIONS = "transitions",
            QUALITY = "quality", SOURCES = "sources", ORDER = "order", RULES = "rules", NEVER = "never",
            GESTURES = "gestures", NAVIGATION = "navigation", BACKUP = "backup", ACCOUNTS = "accounts", SYNC = "sync",
            REPLAY = "replay", SCROBBLING = "scrobbling", NEW_RELEASES = "new-releases", KEPT_DOWNLOADS = "kept-downloads",
            PODCASTS = "podcasts", MUSIC_FOLDER = "music-folder", DOWNLOAD_QUALITY = "download-quality",
            CATCHUP = "catchup", DATA_USE = "data-use", DRIVE = "drive", BEDTIME = "bedtime", HISTORY = "history";

    /** Every target above, for the unit test that checks SettingsHome opens each one. */
    static final String[] TARGETS = {APPEARANCE, SOUND, PLAYBACK, CONTROLS, STORAGE, BATTERY, ACCOUNT, ABOUT, LANGUAGE, EXTENSIONS, TV,
            VIBES, STYLE, COLOURS, GLOW, SEEK_BAR, DESIGNS, FONT, LIBRARY, MINI, APP_ICON, WIDGETS, LOCK_SCREEN, HOME_LAYOUT, NOW_LAYOUT, EQUALIZER, EQ_DEVICES, HEADPHONES, LEVELLING, SPEED, BALANCE,
            EFFECTS, TRANSITIONS, QUALITY, SOURCES, ORDER, RULES, NEVER, GESTURES, NAVIGATION, BACKUP, ACCOUNTS, SYNC, REPLAY, SCROBBLING, NEW_RELEASES, KEPT_DOWNLOADS,
            PODCASTS, MUSIC_FOLDER, DOWNLOAD_QUALITY, CATCHUP, DATA_USE, DRIVE, BEDTIME, HISTORY};

    /** Pages a few common words lead to, shown as suggestions when a query finds nothing. */
    static final String[] SUGGESTIONS = {"Equalizer", "Crossfade", "Widgets", "Themes", "Language", "Cache"};

    private static volatile List<SettingsSearch.Entry> entries;

    /** The searchable entries, in the order the pages show them. Built on first use. */
    public static List<SettingsSearch.Entry> entries() {
        List<SettingsSearch.Entry> ready = entries;
        if (ready == null) {
            ready = Collections.unmodifiableList(build());
            entries = ready;
        }
        return ready;
    }

    /** Collects entries with a shared page path. */
    private static final class Builder {
        final List<SettingsSearch.Entry> out = new ArrayList<>();

        /** A page: [title] opens [target], reached through [path]. */
        Builder page(String title, String target, String keywords, String... path) {
            out.add(new SettingsSearch.Entry(title, path, target, null, keywords));
            return this;
        }

        /** A row named [title] on the page [target], reached through [path]; the page points it out. */
        Builder row(String title, String target, String keywords, String... path) {
            out.add(new SettingsSearch.Entry(title, path, target, title, keywords));
            return this;
        }
    }

    private static List<SettingsSearch.Entry> build() {
        Builder b = new Builder();
        String appearance = "Appearance", sound = "Sound", playback = "Playback", controls = "Controls",
                storage = "Data and storage", account = "Account", about = "About";

        // The Settings home and the pages reached from the profile menu.
        b.page(appearance, APPEARANCE, "look design customise personalise interface ui");
        b.page("Battery", BATTERY, "battery saver power saving extreme amoled smooth lag slow phone heat hot energy");
        b.page(sound, SOUND, "audio music output");
        b.page(playback, PLAYBACK, "streaming play music");
        b.page(controls, CONTROLS, "buttons gestures");
        b.page(storage, STORAGE, "storage space disk memory downloads cache offline");
        b.page(account, ACCOUNT, "spotify profile login sign in");
        b.page("Language", LANGUAGE, "translate translation locale region english idioma sprache langue lingua taal język dil язык мова "
                + "español deutsch français português italiano nederlands polski svenska türkçe русский українська العربية हिन्दी "
                + "indonesia filipino tiếng việt ไทย 日本語 한국어 中文");
        b.page(about, ABOUT, "version info information website github open source licence license");
        b.page("Extensions", EXTENSIONS, "plugins add-ons addons sources install store");
        b.page("Listening history", HISTORY, "recently played recent songs plays stats statistics top");
        b.page("Spotishit TV", TV, "television cast casting android tv pair big screen");

        // Appearance.
        // Designs, colours, fonts, bars, effects, Your Library and Now Playing are all edited in Customize.
        b.page("Customize", VIBES, "themes theme vibe vibes snow snowfall christmas xmas winter holiday holidays festive seasonal halloween spooky party disco neon "
                + "valentine sakura fun particles decorations lights confetti animations falling effects snowy player bar "
                + "hanging garland fairy lights lanterns baubles icicles bats pumpkins tinsel bunting look appearance customise personalize editor", appearance);
        String[] customize = {appearance, "Customize"};
        b.row("Designs", DESIGNS, "premade design ready made look preset og spotify original classic liquid glass synthwave sakura arcade terminal", customize);
        b.row("Colours", COLOURS, "colour color palette accent tint hex code picker colour scheme catppuccin dracula nord midnight iris theme file import export code share make your own", customize);
        b.row("Font", FONT, "fonts typeface text size bigger smaller letters montserrat add your own ttf otf", customize);
        b.row("Library", LIBRARY, "your library grid list columns rows cards covers shape shelf title chips background", customize);
        b.row("Now Playing bar", MINI, "mini player song colour color glow cover colour pill snow", customize);
        b.row("Tab bar", STYLE, "looks look liquid glass bubblegum halo classic bubble shapes interface design tab bar corners", customize);
        b.row("Pure black", COLOURS, "background amoled dark mode dark theme black oled pure black night battery", customize);
        b.row("Glow", GLOW, "home glow colour color background gradient hue colour home header", customize);
        b.row("Seek bar", SEEK_BAR, "progress bar slider scrubber timeline skin skins winamp waveform", customize);
        b.page("App icon", APP_ICON, "launcher icon logo home screen icon", appearance);
        b.page("Widgets", WIDGETS, "home screen widget player widget cover widget lyrics widget", appearance);
        b.page("Lock screen", LOCK_SCREEN, "lockscreen wallpaper live wallpaper lock glow", appearance);
        b.row("Show the song on the lock screen", LOCK_SCREEN, "wallpaper live wallpaper now playing", appearance, "Lock screen");
        b.row("Show lyrics", LOCK_SCREEN, "lock screen lyrics", appearance, "Lock screen");
        b.row("Height on screen", LOCK_SCREEN, "lock screen lyrics position", appearance, "Lock screen");
        b.row("Largest text size", LOCK_SCREEN, "lock screen lyrics font size", appearance, "Lock screen");
        b.row("Space at the sides", LOCK_SCREEN, "lock screen margins", appearance, "Lock screen");
        b.row("Glow around sung words", LOCK_SCREEN, "lock screen lyrics glow", appearance, "Lock screen");
        b.row("Darken behind the text", LOCK_SCREEN, "lock screen dim", appearance, "Lock screen");
        b.row("Your background", LOCK_SCREEN, "wallpaper picture photo lock screen", appearance, "Lock screen");

        // Appearance > Layout: how Home and Now Playing are arranged. Lyrics options are on the
        // lyrics screen itself (its settings button), not in Settings.
        b.page("Home layout", HOME_LAYOUT, "home sections shortcuts reorder hide home page arrange order rearrange", appearance);
        b.row("Home greeting", HOME_LAYOUT, "good morning hello greeting", appearance, "Home layout");
        b.row("Show shortcut tiles", HOME_LAYOUT, "grid tiles shortcuts quick access", appearance, "Home layout");
        b.row("Liked Songs", HOME_LAYOUT, "home shortcut tile pin heart favourites favorites", appearance, "Home layout");
        b.row("Reset Home layout", HOME_LAYOUT, "restore default home", appearance, "Home layout");
        b.page("Now Playing layout", NOW_LAYOUT, "player cards reorder hide full screen player arrange", appearance);
        b.row("Moving cover video", NOW_LAYOUT, "canvas video animated cover looping video", appearance, "Now Playing layout");
        b.row("Lyrics under the cover", NOW_LAYOUT, "lyrics line current lyric under cover strip sung line", appearance, "Now Playing layout");
        b.row("Source and quality", NOW_LAYOUT, "red text source quality label badge bitrate codec lossless streamed hide", appearance, "Now Playing layout");
        b.row("Share and devices buttons", NOW_LAYOUT, "share connect devices", appearance, "Now Playing layout");
        b.row("Song meaning button", NOW_LAYOUT, "genius meaning lyrics explained annotations light bulb", appearance, "Now Playing layout");
        b.row("About the artist", NOW_LAYOUT, "artist bio biography", appearance, "Now Playing layout");
        b.row("Credits", NOW_LAYOUT, "songwriters producers", appearance, "Now Playing layout");
        b.row("Reset Now Playing layout", NOW_LAYOUT, "restore default player", appearance, "Now Playing layout");

        // Sound.
        b.page("Equalizer", EQUALIZER, "eq equaliser bass treble presets frequencies graphic equalizer curve", sound);
        String[] equalizer = {sound, "Equalizer"};
        b.row("Presets", EQUALIZER, "eq presets rock pop", equalizer);
        b.page("Headphones", HEADPHONES, "autoeq headphone earbuds correction profile target harman", equalizer);
        b.row("Save as my preset", EQUALIZER, "eq custom preset", equalizer);
        b.row("Bass boost", EQUALIZER, "bass more bass", equalizer);
        b.row("Overall level", EQUALIZER, "preamp gain volume", equalizer);
        b.row("Adjust each band", EQUALIZER, "eq bands sliders frequencies", equalizer);
        b.row("Reset equalizer", EQUALIZER, "flat eq", equalizer);
        b.page("Equalizer devices", EQ_DEVICES, "headphones bluetooth car speaker per device eq", equalizer);
        b.row("Separate equalizer for each device", EQ_DEVICES, "per device headphones car", sound, "Equalizer", "Equalizer devices");
        b.page("Volume levelling", LEVELLING, "normalise normalisation loudness replay gain same volume", sound);
        String[] levelling = {sound, "Volume levelling"};
        b.row("Each song", LEVELLING, "track levelling", levelling);
        b.row("Whole albums", LEVELLING, "album levelling", levelling);
        b.row("Loudness", LEVELLING, "quiet normal loud", levelling);
        b.row("Forget measured volumes", LEVELLING, "reset levelling", levelling);
        // Speed and pitch and Sound effects open from the Speed and pitch card in Now Playing, not from the Sound
        // page; search still finds them and opens the full page.
        String nowPlaying = "Now Playing";
        b.page("Speed and pitch", SPEED, "tempo playback speed nightcore slowed sped up faster slower semitones", nowPlaying);
        String[] speed = {nowPlaying, "Speed and pitch"};
        b.row("Pitch follows speed", SPEED, "record vinyl", speed);
        b.row("Pitch", SPEED, "semitones key", speed);
        b.row("Back to normal speed", SPEED, "reset speed", speed);
        b.page("Balance and mono", BALANCE, "left right stereo one earbud", sound);
        b.row("Mono audio", BALANCE, "mono one earbud hearing accessibility", sound, "Balance and mono");
        b.row("Left and right balance", BALANCE, "balance pan", sound, "Balance and mono");
        b.page("Sound effects", EFFECTS, "fx effects reverb slowed reverb nightcore 8d audio night mode", nowPlaying);
        String[] effects = {nowPlaying, "Sound effects"};
        b.row("Reverb", EFFECTS, "reverb echo hall room plate cathedral", effects);
        b.row("Reverb mix", EFFECTS, "reverb echo wet amount", effects);
        b.row("Decay", EFFECTS, "reverb room size tail length", effects);
        b.row("Pre-delay", EFFECTS, "reverb predelay gap", effects);
        b.row("Damping", EFFECTS, "reverb dark bright high frequencies", effects);
        b.row("Reverb width", EFFECTS, "reverb stereo spread", effects);
        b.row("Night mode", EFFECTS, "compressor dynamic range quiet", effects);
        b.row("Stereo width", EFFECTS, "wide narrow", effects);
        b.row("Speakers in a room", EFFECTS, "crossfeed", effects);
        b.row("Circling speed", EFFECTS, "8d audio pan rotate", effects);
        b.row("Vocal remover", EFFECTS, "karaoke instrumental remove vocals", effects);
        b.row("Extra bass", EFFECTS, "bass boost", effects);
        b.row("Warmth", EFFECTS, "drive saturation", effects);
        b.row("Muffle", EFFECTS, "low pass underwater", effects);
        b.row("Thin out the bass", EFFECTS, "high pass", effects);
        b.page("Crossfade and transitions", TRANSITIONS, "fade blend transition mix", sound);
        String[] transitions = {sound, "Crossfade and transitions"};
        b.row("Crossfade", TRANSITIONS, "fade blend overlap", transitions);
        b.row("Automix", TRANSITIONS, "dj mix smart transition beat blend intro outro", transitions);
        b.row("Only when shuffling", TRANSITIONS, "crossfade shuffle", transitions);
        b.row("Keep albums seamless", TRANSITIONS, "gapless album", transitions);
        b.row("Transition style", TRANSITIONS, "smart rise echo tape stop brake dj filter bass swap beat cut mix effect", transitions);
        b.row("Match tempo", TRANSITIONS, "bpm beat speed sync dj", transitions);
        b.row("Next transition", TRANSITIONS, "preview hear try", transitions);
        b.row("Fade curve", TRANSITIONS, "crossfade curve style", transitions);
        b.row("Skip silence", TRANSITIONS, "trim silence gaps quiet", transitions);
        b.row("Bit-perfect USB output", SOUND, "dac usb hi-res hifi audiophile exclusive sample rate resampling bitperfect", sound);
        b.row("Reset sound settings", SOUND, "restore default sound", sound);

        // Playback.
        b.row("Wi-Fi quality", QUALITY, "wifi wireless media quality audio quality streaming quality bitrate lossless flac hi res 320 kbps", playback);
        b.row("Mobile data quality", QUALITY, "cellular 4g 5g lte mobile media quality data saver bitrate", playback);
        b.page("Data use", DATA_USE, "data saver offline mode start offline limited plan metered mobile data airplane no internet", playback);
        b.page("Download quality", DOWNLOAD_QUALITY, "download quality offline saved files lossless flac 320 kbps download order", playback);
        b.row("Order", ORDER, "sources playback sources priority order source order provider order providers plugins extensions wifi mobile data turn off source", playback, "Wi-Fi quality");
        b.row("Find the best quality", DOWNLOAD_QUALITY, "best quality highest quality hi-res 24-bit flac lossless search every source download", playback, "Download quality");
        b.row("Follow my order exactly", ORDER, "strict order exact order first source parallel", playback, "Wi-Fi quality");
        b.row("Stream from Spotify", QUALITY, "direct spotify playback provider", playback);
        b.row("Spotify before other sources", QUALITY, "direct first", playback);
        b.page("Skip rules", RULES, "block blocked never play skip dislike ban", playback);
        b.page("Never play list", NEVER, "blocked songs blocked artists ban hide", playback, "Skip rules");
        b.row("Skip them for me", RULES, "auto skip automatic skip", playback, "Skip rules");
        b.row("Same artist again after", RULES, "artist gap shuffle repeat artist", playback, "Skip rules");
        b.row("Leave out recent songs", RULES, "recent fresher shuffle", playback, "Skip rules");
        b.row("Preload upcoming songs", PLAYBACK, "gapless prepare next buffer prefetch", playback);
        b.row("Skip unavailable tracks", PLAYBACK, "unplayable greyed out missing", playback);
        b.row("Cool down when the phone is hot", PLAYBACK, "thermal heat hot overheating temperature warm throttle battery", playback);
        b.row("Autoplay similar songs", PLAYBACK, "radio keep playing end of list recommendations", playback);
        b.row("Play alongside other audio", PLAYBACK, "mix audio focus duck other apps pause interrupt", playback);
        b.page("Podcasts", PODCASTS, "podcast episodes shows podcast speed settings");
        b.row("Podcast speed", PODCASTS, "episode speed faster slower talk", "Podcasts");
        b.row("Headset and car buttons skip", PODCASTS, "skip 15 seconds forward back rewind headphones bluetooth car", "Podcasts");
        b.row("Show captions", PODCASTS, "podcast captions transcript read along subtitles text", "Podcasts");
        b.row("Show comments", PODCASTS, "podcast comments replies listeners discussion", "Podcasts");
        b.row("Unplayed episodes first", PODCASTS, "sort order episodes unplayed unheard", "Podcasts");
        b.row("Mark new episodes", PODCASTS, "new episodes badge unread latest", "Podcasts");
        b.row("Skip inserted ads", PODCASTS, "podcast ads adverts advertisement inserted dynamic skip block", "Podcasts");
        b.row("Compare with a second copy", PODCASTS, "podcast ads second copy compare wifi download", "Podcasts");
        b.row("Skip sponsor segments", PODCASTS, "sponsorblock sponsor ads adverts advertisement skip segments", "Podcasts");
        b.row("Sponsor reads", PODCASTS, "sponsorblock sponsor ad read paid promotion", "Podcasts");
        b.row("Self-promotion", PODCASTS, "sponsorblock selfpromo merch patreon own products", "Podcasts");
        b.row("Intros and outros", PODCASTS, "sponsorblock intro outro opening credits ending", "Podcasts");
        b.row("Calls to subscribe", PODCASTS, "sponsorblock interaction reminder subscribe rate review follow", "Podcasts");

        // Controls.
        b.page("Gestures and buttons", GESTURES, "swipe tap hold headset earbuds bluetooth button media buttons notification buttons", controls);
        String[] gestures = {controls, "Gestures and buttons"};
        b.row("Now Playing cover", GESTURES, "cover gestures swipe", gestures);
        b.row("Swipe left on the cover", GESTURES, "gesture", gestures);
        b.row("Swipe right on the cover", GESTURES, "gesture", gestures);
        b.row("Double tap the cover", GESTURES, "gesture double click", gestures);
        b.row("Press and hold the cover", GESTURES, "long press gesture", gestures);
        b.row("Mini player", GESTURES, "mini player gestures swipe", gestures);
        b.row("Headset or earbud button", GESTURES, "headphones bluetooth earbuds remote press twice", gestures);
        b.row("Notification and lock screen", GESTURES, "media notification buttons lock screen buttons", gestures);
        b.row("Reset gestures and buttons", GESTURES, "restore default controls", gestures);
        b.page("Navigation", NAVIGATION, "tabs bottom bar tab bar start page startup", controls);
        b.row("Tabs in the bar", NAVIGATION, "bottom bar tabs reorder", controls, "Navigation");
        b.row("Open Spotishit on", NAVIGATION, "start tab start page launch", controls, "Navigation");
        b.row("Reset navigation", NAVIGATION, "restore default tabs", controls, "Navigation");
        b.row("Vibration", CONTROLS, "haptic feedback touch vibrate buzz tap", controls);
        b.row("Quick Settings tile", CONTROLS, "quick settings tile notification shade pull down play pause shortcut", controls);
        b.row("Notifications", CONTROLS, "notification permission allow messages alerts", controls);

        // Data and storage.
        b.page("Backup and restore", BACKUP, "export import save settings transfer copy code new phone", storage);
        b.row("Back up automatically", BACKUP, "cloud automatic daily backup file", storage, "Backup and restore");
        b.row("Auto-download after play", STORAGE, "download automatically offline save", storage);
        b.row("Wait for slow extensions", STORAGE, "download timeout slow extension lossless patience longer", storage);
        b.row("Cache songs on this phone", STORAGE, "persistent cache disk cache spotify cache offline", storage);
        b.row("Storage", STORAGE, "cache size clear cache storage space user data", storage);
        b.row("Battery saver", BATTERY, "battery power saving mode low power smooth slow phone", "Battery");
        b.row("Background use", BATTERY, "background permission allow unrestricted optimization stops playing screen off", "Battery");
        b.row("Extreme", BATTERY, "amoled black extreme battery mode smoothest", "Battery");
        b.row("Follow Android's battery saver", BATTERY, "system power saving samsung low battery automatic", "Battery");
        b.row("Let the screen sleep", BATTERY, "keep screen on awake lyrics idle display timeout", "Battery");
        b.row("Storage limit", STORAGE, "cache limit size maximum data saver space", storage);
        b.row("Smart caching", STORAGE, "prefetch predictive cache ahead", storage);
        b.row("Keep favourites whole on Wi-Fi", STORAGE, "favorites offline cache", storage);
        b.row("Whole songs on mobile data", STORAGE, "cache mobile data", storage);
        b.page("Storage location", MUSIC_FOLDER, "music download folder location path directory sd card move downloads", storage);
        b.row("Move existing downloads here", MUSIC_FOLDER, "move downloads folder", storage, "Storage location");
        b.page("Downloaded playlists", KEPT_DOWNLOADS, "keep downloaded sync offline playlists auto download new songs liked songs", storage);
        String[] kept = {storage, "Downloaded playlists"};
        b.row("Download new songs automatically", KEPT_DOWNLOADS, "auto download sync playlists offline new songs", kept);
        b.row("Only on Wi-Fi", KEPT_DOWNLOADS, "mobile data cellular metered downloads sync", kept);
        b.row("Sync now", KEPT_DOWNLOADS, "refresh downloaded playlists update offline", kept);
        b.page("Replay", REPLAY, "year in review wrapped stats statistics top songs top artists minutes listening history", account);
        b.row("Open Replay", REPLAY, "year in review wrapped my stats top songs", account, "Replay");
        b.row("Artist genres", REPLAY, "genre chart last.fm lastfm tags", account, "Replay");
        b.row("Clear Replay history", REPLAY, "delete reset listening stats statistics", account, "Replay");

        // Account.
        b.row("Spotify", ACCOUNT, "music sources spotify library", account);
        b.row("Local", ACCOUNT, "local files music files on this phone offline", account);
        b.row("Spotify accounts", ACCOUNTS, "extra accounts add account multiple accounts", account);
        b.row("Spotify Catchup", CATCHUP, "offline plane flight airplane weak connection missed plays catch up send later count plays history stats", account);
        b.page("Spotify Sync", SYNC, "connect devices count plays history stats scrobble", account);
        b.row("Spotify Connect", SYNC, "connect devices cast", account, "Spotify Sync");
        b.row("Count plays on Spotify", SYNC, "history stats listening play count", account, "Spotify Sync");
        b.row("Leave out advertisements", SYNC, "ads adverts advertising block ad blocker trackers count plays web player", account, "Spotify Sync");
        b.page("Google Drive", DRIVE, "cloud backup back up restore sync settings playlists keys songs new phone", account);
        String[] drive = {account, "Google Drive"};
        b.row("Keep slow-loading songs", DRIVE, "cloud songs cache google", drive);
        b.row("Restore", DRIVE, "backup restore settings new phone google", drive);
        b.row("Bedtime", BEDTIME, "night sleep schedule wake up google drive catchup upload", account);
        b.page("Scrobbling", SCROBBLING, "scrobble scrobbler last.fm lastfm listenbrainz listening history now playing", account);
        String[] scrobbling = {account, "Scrobbling"};
        b.row("Sign in to Last.fm", SCROBBLING, "lastfm last.fm account connect", scrobbling);
        b.row("Add your ListenBrainz token", SCROBBLING, "listenbrainz token connect", scrobbling);
        b.row("Now playing", SCROBBLING, "now playing status profile", scrobbling);
        b.row("Waiting to be sent", SCROBBLING, "queue pending offline send now", scrobbling);
        b.page("New releases", NEW_RELEASES, "new music release radar notifications notify followed artists albums singles", account);
        String[] releases = {account, "New releases"};
        b.row("Notify me about new releases", NEW_RELEASES, "notifications alerts new album single ep followed artists", releases);
        b.row("Check now", NEW_RELEASES, "check new releases refresh", releases);
        b.row("Log out", ACCOUNT, "sign out logout", account);

        // About.
        b.row("Website", ABOUT, "obeliskbots", about);
        b.row("GitHub", ABOUT, "source code open source", about);
        b.row("Discord", ABOUT, "community server chat support", about);
        b.row("Share log", ABOUT, "debug logs diagnostics bug report troubleshooting", about);
        return b.out;
    }
}
