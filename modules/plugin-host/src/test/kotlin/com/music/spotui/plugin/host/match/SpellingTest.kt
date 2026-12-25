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
package com.music.spotui.plugin.host.match

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks names and titles in different spellings and scripts, with pairs as two music services write them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpellingTest {

    private fun same(first: String, second: String) = assertTrue("$first = $second", Spelling.alike(first, second))

    private fun other(first: String, second: String) = assertFalse("$first is not $second", Spelling.alike(first, second))

    @Test
    fun namesInTwoRomanisationsAreTheSame() {
        same("Mohamad Eskandar", "Mohamad Iskandar")
        same("Hamid Al Shaeri", "Hamid El Shaeri")
        same("Majid Almohandis", "Majid al Muhandis")
        same("Kala Bhairava", "Kaala Bhairava")
        same("Essam Sasa", "عصام صاصا - Essam Saasa")
    }

    @Test
    fun namesInTwoScriptsAreTheSame() {
        same("Amr Gaber", "عمرو جابر")
        same("Aseel Hameem", "اصيل هميم")
        same("Shahd Barmada", "شهد برمدا")
        same("Hussain Al Jassmi", "حسين الجسمي")
        same("Khaled Selim", "خالد سليم")
        same("Stas Piekha", "Стас Пьеха")
        same("Lusia Chebotina", "Люся Чеботина")
        same("Vishal Mishra", "विशाल मिश्रा")
        same("Mohit Chauhan", "मोहित चौहान")
        same("Anirudh Ravichander", "అనిరుధ్ రవిచందర్")
    }

    @Test
    fun otherNamesAreNot() {
        other("Amr Gaber", "Amr Diab")
        other("Amr Gaber", "عمرو دياب")
        other("NewJeans", "angelchuu")
        other("Nourhanne", "Maya Yazbek")
        other("Jay Chou", "周杰倫")
        other("IU", "U2")
    }

    @Test
    fun titlesInTwoScriptsAreTheSame() {
        assertTrue(Spelling.isSameTitle("خليك معايا", "Khalik Ma'aya"))
        assertTrue(Spelling.isSameTitle("صحبي يا صحبي", "Sahby Ya Sahby"))
        assertTrue(Spelling.isSameTitle("Sare2li Omri", "سرق لي عمري"))
        assertTrue(Spelling.isSameTitle("Nasy - From The TV Series Ma Trah", "ناسي (من مسلسل ما تراه)"))
        assertTrue(Spelling.isSameTitle("Raanjhanaa (From \"Raanjhanaa\")", "रांझणा (फिल्म \"रांझणा\" से)"))
        assertFalse(Spelling.isSameTitle("Nour El Ein", "قصاد عيني"))
        assertFalse(Spelling.isSameTitle("Naach Re Patarki 2.0", "Nach Re Patarki"))
    }

    @Test
    fun aTitleMustMarkTheSameVersionAndLanguage() {
        assertFalse(Spelling.isSameTitle("Nour El Ein", "نور العين (ريمكس)"))
        assertTrue(Spelling.isSameTitle("Nour El Ein (Live)", "نور العين (مباشر)"))
        assertFalse(Spelling.isSameTitle("Aïcha - Version Mixte", "Aiysha"))
        assertFalse(Spelling.isSameTitle("Kaattuchembakam", "Kaattuchembakam (From \"Pallichattambi (Tamil)\")"))
    }
}
