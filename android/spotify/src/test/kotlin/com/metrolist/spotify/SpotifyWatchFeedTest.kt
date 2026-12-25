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

package com.metrolist.spotify

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads answers of the preview feed service, built here field by field as the service sends them. */
class SpotifyWatchFeedTest {
    private fun m(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()

    private fun any(type: String, value: ByteArray) = m {
        string(1, "type.googleapis.com/spotify.watchfeed.component.item.v1.$type")
        bytes(2, value)
    }

    private fun picture(name: String) = m { bytes(1, m { string(1, "https://i.scdn.co/image/$name") }) }

    private fun clip(name: String) = m {
        string(1, "https://p.scdn.co/mp3-preview/")
        string(2, name)
    }

    private fun tag(id: String, title: String) = any("Hashtag", m { string(1, id); string(2, title) })

    private fun song(id: String, content: ByteArray, creators: ByteArray) = any(
        "WatchFeedTwoColumnsLayout",
        m {
            string(1, "item-$id")
            bytes(2, content)
            bytes(4, any("CreatorRowComponent", creators))
            bytes(4, any("HashtagRowComponent", m { bytes(1, tag("t1", "#emo")); bytes(1, tag("t2", "#modern rock")) }))
            bytes(5, any("TrackContextMenuButtonComponent", m {
                bytes(1, m { string(1, "spotify:track:$id") })
                bytes(2, m {
                    string(1, "spotify:album:a")
                    string(2, "The Album")
                    bytes(3, m { string(1, "https://i.scdn.co/image/cover") })
                })
            }))
            bytes(6, any("BoxedEntityRowComponentV2", m { string(1, "The Song"); string(2, "One, Two") }))
            string(8, "spotify:track:$id")
        },
    )

    private val first = "3zOYmiNOuyDL0ClxJcEJ0T"
    private val second = "4HCOHRCSQelz2GPX8iTamO"

    @Test
    fun readsSongsWithTheirArtistsTagsClipAndCanvas() {
        val withCanvas = any("CanvasContent", m {
            string(1, "spotify:track:$first")
            bytes(2, m { string(1, "https://canvaz.scdn.co/a.cnvs.mp4") })
            bytes(3, clip("aaaa"))
        })
        val oneArtist = m {
            string(1, "spotify:artist:artist1")
            bytes(2, picture("one"))
            string(3, "One")
            string(4, "3.5M followers")
        }
        val withoutCanvas = any("TrackPreviewContent", m {
            string(1, "spotify:track:$second")
            bytes(2, clip("bbbb"))
            bytes(3, m { string(1, "https://i.scdn.co/image/track") })
        })
        val twoArtists = m {
            string(1, "spotify:artist:artist1")
            string(1, "spotify:artist:artist2")
            bytes(2, picture("one"))
            bytes(2, picture("two"))
            string(3, "One, Two")
            bytes(6, m {
                bytes(2, any("SingleColumnBottomSheetComponent", m {
                    for ((id, name) in listOf("artist1" to "One", "artist2" to "Two")) {
                        bytes(2, any("CreatorFollowRowComponent", m {
                            string(1, "spotify:artist:$id")
                            bytes(2, picture(name.lowercase()))
                            string(3, name)
                            string(4, "$name followers")
                        }))
                    }
                }))
            })
        }
        val page = SpotifyWatchFeed.parse(m {
            bytes(2, song(first, withCanvas, oneArtist))
            bytes(2, song(second, withoutCanvas, twoArtists))
            string(8, "spotify:playlist:p")
            bytes(100, m { bytes(2, byteArrayOf(8, 30, 24, 30)) })
        })

        assertEquals(listOf(first, second), page.items.map { it.trackId })
        assertArrayEquals(byteArrayOf(8, 30, 24, 30), page.next)
        val a = page.items[0]
        assertEquals("The Song", a.title)
        assertEquals("One, Two", a.artistLine)
        assertEquals("The Album", a.album)
        assertEquals("https://i.scdn.co/image/cover", a.cover)
        assertEquals("https://p.scdn.co/mp3-preview/aaaa", a.clip)
        assertEquals("https://canvaz.scdn.co/a.cnvs.mp4", a.canvas)
        assertEquals(listOf(SpotifyWatchFeed.Artist("artist1", "One", "https://i.scdn.co/image/one", "3.5M followers")), a.artists)
        assertEquals(listOf("#emo", "#modern rock"), a.tags.map { it.title })
        val b = page.items[1]
        assertEquals("", b.canvas)
        assertEquals(listOf("artist1", "artist2"), b.artists.map { it.id })
        assertEquals(listOf("One followers", "Two followers"), b.artists.map { it.followers })
    }

    @Test
    fun namesTheNeighbouringTagsOfATagFeed() {
        val header = any("FeedHeaderComponent", m {
            bytes(6, any("PivotingHeaderBodyComponent", m {
                for (title in listOf("#happy pop", "#phonk", "#alternative")) bytes(1, any("TextHeaderBodyComponent", m { string(2, title) }))
            }))
        })
        val page = SpotifyWatchFeed.parse(m {
            bytes(1, header)
            bytes(99, m {
                string(1, "spotify:watch-feed:discovery-feed:id1?isAssociatedFeed=true")
                string(1, "spotify:watch-feed:discovery-feed:id2?isAssociatedFeed=true")
            })
        })
        assertEquals(listOf("id1" to "#phonk", "id2" to "#alternative"), page.tags.map { it.id to it.title })
        assertNull(page.next)
    }

    @Test
    fun leavesOutSongsWithoutAClipAndSurvivesABrokenAnswer() {
        val noClip = any("CanvasContent", m { string(1, "spotify:track:$first") })
        val answer = m { bytes(2, song(first, noClip, m { string(1, "spotify:artist:x") })) }
        assertTrue(SpotifyWatchFeed.parse(answer).items.isEmpty())
        for (length in answer.indices) SpotifyWatchFeed.parse(answer.copyOf(length))
        System.getenv("WATCH_FEED_SAMPLE")?.let { path ->
            val page = SpotifyWatchFeed.parse(java.io.File(path).readBytes())
            println("sample: ${page.items.size} songs, next=${page.next?.size}, tags=${page.tags}")
            page.items.take(6).forEach { println("  $it") }
        }
    }
}
