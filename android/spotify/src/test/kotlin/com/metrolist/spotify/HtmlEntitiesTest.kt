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

import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlEntitiesTest {
    @Test
    fun namedAndNumberedReferencesAreRead() {
        assertEquals("\uD83C\uDFA7 \"Tom & Jerry\u2019s\" it's", HtmlEntities.decode("&#x1f3a7; &#34;Tom &amp; Jerry&rsquo;s&quot; it&#39;s"))
        assertEquals("a b", HtmlEntities.decode("a&nbsp;b"))
        assertEquals("a b", HtmlEntities.decode("a&#160;b"))
    }

    @Test
    fun otherTextStaysAsItIs() {
        assertEquals("R&B; Q&A &unknown; &#9999999; &#0;", HtmlEntities.decode("R&B; Q&A &unknown; &#9999999; &#0;"))
        // A reference is read once: text that writes about HTML keeps its meaning.
        assertEquals("&lt;", HtmlEntities.decode("&amp;lt;"))
    }
}
