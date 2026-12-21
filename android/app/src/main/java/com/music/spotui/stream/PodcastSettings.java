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

import android.content.Context;
import android.widget.LinearLayout;

import com.music.spotui.podcast.InsertedAds;
import com.music.spotui.podcast.PodcastExtras;
import com.music.spotui.podcast.SponsorSegments;
import com.music.spotui.podcast.SponsorSkip;

/**
 * The podcast settings page: the speed used for every podcast episode, what headset and car
 * buttons do while an episode plays, how show pages order and mark episodes, whether inserted
 * advertisements are skipped, and which sponsor segments are skipped. It opens from the podcast player menu, from
 * the settings button on a show page and from Settings search (`SettingsHome.openPodcastSettings`); it is no longer
 * listed on the Playback page.
 */
final class PodcastSettings {
    private PodcastSettings() { }

    static final String TITLE = "Podcasts";

    /** The speeds offered for podcasts. */
    private static final float[] SPEEDS = {0.8f, 1f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2f};

    static void page(Context c, SoundSettings.Host host, String parent) {
        host.open(TITLE, parent, () -> {
            LinearLayout content = host.content();
            Runnable redo = () -> TuneUi.again(host, () -> page(c, host, parent));
            SoundSettings.hero(c, content, SoundIcons.MIC, "Podcasts",
                    "How episodes play, kept apart from your music.");

            SoundSettings.group(c, content, "Podcast speed");
            float current = SoundFx.podcastSpeed(c)[0];
            String[] speedNames = new String[SPEEDS.length];
            int selected = -1;
            for (int i = 0; i < SPEEDS.length; i++) {
                speedNames[i] = SoundSettings.speedText(SPEEDS[i]);
                if (Math.abs(SPEEDS[i] - current) < 0.001f) selected = i;
            }
            SoundSettings.chips(c, content, speedNames, selected, index -> {
                SoundFx.setPodcastSpeed(c, SPEEDS[index]);
                redo.run();
            }, null);
            if (selected < 0) {
                SoundSettings.hint(c, content, Lang.t("Now {}, set in Now Playing.").replace("{}", SoundSettings.speedText(current)));
            }
            SoundSettings.hint(c, content, "Every episode plays at this speed. Music keeps its own speed, and a speed you save "
                    + "for one episode in Now Playing is used for that episode.");

            SoundSettings.group(c, content, "Buttons");
            boolean skips = PodcastExtras.headsetSkips(c);
            SoundSettings.switchRow(c, content, SoundIcons.HEADPHONES, "Headset and car buttons skip",
                    "While an episode plays, next and previous move within it instead of changing episodes", skips, (b, value) -> {
                        PodcastExtras.setHeadsetSkips(c, value);
                        b.post(redo);
                    });
            // The lengths are also used by the back and forward buttons in Now Playing, so they
            // are offered whether or not the headset buttons skip.
            lengths(c, content, "Back button skips", PodcastExtras.skipBackMs(c), ms -> { PodcastExtras.setSkipBackMs(c, ms); redo.run(); });
            lengths(c, content, "Forward button skips", PodcastExtras.skipForwardMs(c), ms -> { PodcastExtras.setSkipForwardMs(c, ms); redo.run(); });

            SoundSettings.group(c, content, "Now Playing");
            SoundSettings.switchRow(c, content, SoundIcons.LYRICS, "Show captions",
                    "The episode's read-along transcript in place of the cover, when the episode has one",
                    PodcastExtras.showCaptions(c), (b, value) -> PodcastExtras.setShowCaptions(c, value));
            SoundSettings.switchRow(c, content, SoundIcons.TEXT_SIZE, "Show comments",
                    "Listener comments under the player, when the show allows them",
                    PodcastExtras.showComments(c), (b, value) -> PodcastExtras.setShowComments(c, value));
            SoundSettings.hint(c, content, "Captions, chapters and comments come from the signed-in account's episode data and "
                    + "need a connection. Chapters are read from the times in the description when an episode has none of its own.");

            SoundSettings.group(c, content, "Show pages");
            SoundSettings.switchRow(c, content, SoundIcons.PLAYLIST, "Unplayed episodes first",
                    "Episodes in progress, then new and unplayed ones, then played ones", PodcastExtras.unplayedFirst(c),
                    (b, value) -> PodcastExtras.setUnplayedFirst(c, value));
            SoundSettings.switchRow(c, content, SoundIcons.STAR, "Mark new episodes",
                    "Show New on episodes released since you last opened the show", PodcastExtras.newMarks(c),
                    (b, value) -> PodcastExtras.setNewMarks(c, value));

            SoundSettings.group(c, content, "Inserted ads");
            SoundSettings.switchRow(c, content, SoundIcons.SPARK, "Play the catalog copy",
                    "Plays the episode file stored by the catalog, which has no ads added by the podcast host and keeps captions in time. Uses Direct",
                    com.music.spotui.podcast.Podcasts.serviceCopyEnabled(c),
                    (b, value) -> com.music.spotui.podcast.Podcasts.setServiceCopyEnabled(c, value));
            boolean adsOn = InsertedAds.enabled(c);
            SoundSettings.switchRow(c, content, SoundIcons.BLOCK, "Skip inserted ads",
                    "Finds the ads a podcast host adds to an episode file and moves past them, with Undo", adsOn, (b, value) -> {
                        InsertedAds.setEnabled(c, value);
                        if (value) SponsorSkip.track(c);
                        b.post(redo);
                    });
            if (adsOn) {
                SoundSettings.switchRow(c, content, SoundIcons.WIFI, "Compare with a second copy",
                        "On Wi-Fi, downloads a new episode once more to find ads not seen before. Uses extra data",
                        InsertedAds.compareEnabled(c), (b, value) -> InsertedAds.setCompareEnabled(c, value));
            }
            SoundSettings.hint(c, content, "Podcast hosts add ads to an episode file when it is downloaded, and they change from "
                    + "one download to the next while the episode stays the same. Spotishit compares the file with episodes you "
                    + "played before and, on Wi-Fi, with a second copy, and remembers each ad it finds so it is recognised in "
                    + "later episodes. On mobile data it only reads what the player already downloaded. Ads the hosts read "
                    + "themselves are part of the recording; sponsor segments below cover those.");

            SoundSettings.group(c, content, "Sponsor segments");
            boolean sponsorOn = SponsorSkip.enabled(c);
            SoundSettings.switchRow(c, content, SoundIcons.FORWARD, "Skip sponsor segments",
                    "Moves past parts of an episode that listeners marked on SponsorBlock, with Undo", sponsorOn, (b, value) -> {
                        SponsorSkip.setEnabled(c, value);
                        b.post(redo);
                    });
            if (sponsorOn) {
                category(c, content, SoundIcons.STAR, "Sponsor reads", "Paid promotions read in the episode", SponsorSegments.SPONSOR);
                category(c, content, SoundIcons.HEART, "Self-promotion", "The show's own products, merchandise and memberships", SponsorSegments.SELF_PROMO);
                category(c, content, SoundIcons.PLAY, "Intros and outros", "Opening and closing segments", SponsorSegments.INTRO);
                category(c, content, SoundIcons.BELL, "Calls to subscribe", "Reminders to follow, rate or subscribe", SponsorSegments.INTERACTION);
            }
            SoundSettings.hint(c, content, "Segments come from the community list at sponsor.ajay.app. Only the first four "
                    + "characters of a hash of the episode's id are sent, so the server cannot tell which episode plays. "
                    + "Segments are used only when the audio has the same length as the recording they were marked on.");
        });
    }

    /** A switch for one kind of sponsor segment. */
    private static void category(Context c, LinearLayout content, int icon, String heading, String detail, String category) {
        SoundSettings.switchRow(c, content, icon, heading, detail, SponsorSkip.categoryOn(c, category),
                (b, value) -> SponsorSkip.setCategoryOn(c, category, value));
    }

    private interface Length { void set(long ms); }

    /** A small heading and a row of skip lengths. */
    private static void lengths(Context c, LinearLayout content, String heading, long selectedMs, Length pick) {
        SoundSettings.group(c, content, heading);
        String[] names = new String[PodcastExtras.SKIP_CHOICES.length];
        int selected = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = Lang.t("{} seconds").replace("{}", String.valueOf(PodcastExtras.SKIP_CHOICES[i] / 1000));
            if (PodcastExtras.SKIP_CHOICES[i] == selectedMs) selected = i;
        }
        SoundSettings.chips(c, content, names, selected, index -> pick.set(PodcastExtras.SKIP_CHOICES[index]), null);
    }
}
