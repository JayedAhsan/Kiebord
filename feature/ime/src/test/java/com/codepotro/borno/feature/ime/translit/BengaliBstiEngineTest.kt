package com.codepotro.borno.feature.ime.translit

import org.junit.Assert.assertEquals
import org.junit.Test

class BengaliBstiEngineTest {

    private fun simulateTypingRaw(sequence: List<String>, isTraditional: Boolean = false): String {
        var current = ""
        for (charStr in sequence) {
            current += charStr
            if (charStr == "র্" && isTraditional) {
                current = BengaliBstiEngine.applyRephReordering(current)
            } else {
                var idx = 0
                val isMacro = charStr.length > 1
                while (idx < charStr.length) {
                    val cp = charStr.codePointAt(idx)
                    current = BengaliBstiEngine.applyBstiRules(current, cp, isTraditional, isMacro)
                    idx += Character.charCount(cp)
                }
            }
        }
        return current
    }

    private fun simulateTyping(sequence: List<String>, isTraditional: Boolean = false): String {
        return BengaliBstiEngine.cleanPending(simulateTypingRaw(sequence, isTraditional))
    }

    @Test
    fun testHasantaPlusKarIndependentVowelsBothModes() {
        val pairs = listOf(
            listOf("্", "া") to "আ",
            listOf("্", "ি") to "ই",
            listOf("্", "ী") to "ঈ",
            listOf("্", "ু") to "উ",
            listOf("্", "ূ") to "ঊ",
            listOf("্", "ৃ") to "ঋ",
            listOf("্", "ে") to "এ",
            listOf("্", "ৈ") to "ঐ",
            listOf("্", "ো") to "ও",
            listOf("্", "ৌ") to "ঔ",
            listOf("্", "ৗ") to "ঔ"
        )

        for ((input, expected) in pairs) {
            assertEquals("Traditional: $input", expected, simulateTyping(input, isTraditional = true))
            assertEquals("Modern: $input", expected, simulateTyping(input, isTraditional = false))
        }
    }

    @Test
    fun testDoubleHasantaAndA() {
        assertEquals("্\u200C", simulateTyping(listOf("্", "্"), isTraditional = true))
        assertEquals("্\u200C", simulateTyping(listOf("্", "্"), isTraditional = false))

        assertEquals("আ", simulateTyping(listOf("অ", "া"), isTraditional = true))
        assertEquals("আ", simulateTyping(listOf("অ", "া"), isTraditional = false))
    }

    @Test
    fun testRaPlusJaPhala() {
        assertEquals("ব়্য", simulateTyping(listOf("র", "্য"), isTraditional = true))
        assertEquals("ব়্য", simulateTyping(listOf("র", "্য"), isTraditional = false))
        assertEquals("ব়্যে", simulateTyping(listOf("ে", "র", "্য"), isTraditional = true))
        assertEquals("ব়্যাব", simulateTyping(listOf("র", "া", "্য", "ব"), isTraditional = true))
        assertEquals("ব়্যাঁ", simulateTyping(listOf("র", "া", "ঁ", "্য"), isTraditional = true))
        assertEquals("পর্যায়", simulateTyping(listOf("প", "র", "্", "য", "া", "য়"), isTraditional = true))
        assertEquals("সূর্যে", simulateTyping(listOf("স", "ূ", "ে", "য", "র্"), isTraditional = true))
        assertEquals("ব়েল", simulateTyping(listOf("ে", "ব়", "ল"), isTraditional = true))
        assertEquals("র\u200D্যে", simulateTyping(listOf("ে", "র\u200D্য"), isTraditional = true))
    }

    @Test
    fun testTraditionalPreKarReordering() {
        // Typing 'ki': ি then ক -> কি
        assertEquals("কি", simulateTyping(listOf("ি", "ক"), isTraditional = true))
        // Typing 'ke': ে then ক -> কে
        assertEquals("কে", simulateTyping(listOf("ে", "ক"), isTraditional = true))
        // Typing 'koi': ৈ then ক -> কৈ
        assertEquals("কৈ", simulateTyping(listOf("ৈ", "ক"), isTraditional = true))

        // In Modern mode, typing ি then ক stays িক
        assertEquals("িক", simulateTyping(listOf("ি", "ক"), isTraditional = false))
    }

    @Test
    fun testDualKarCombination() {
        // Typing 'ko': ে then ক then া -> কো
        assertEquals("কো", simulateTyping(listOf("ে", "ক", "া"), isTraditional = true))
        // Typing 'kou': ে then ক then ৗ -> কৌ
        assertEquals("কৌ", simulateTyping(listOf("ে", "ক", "ৗ"), isTraditional = true))
        assertEquals("কৈ", simulateTyping(listOf("ৈ", "ক"), isTraditional = true))
        assertEquals("খোঁজ", simulateTyping(listOf("ে", "খ", "া", "ঁ", "জ"), isTraditional = true))
        assertEquals("খোঁজ", simulateTyping(listOf("ে", "খ", "ঁ", "া", "জ"), isTraditional = true))
        assertEquals("খোঁজ", simulateTyping(listOf("ো", "খ", "ঁ", "জ"), isTraditional = true))
        assertEquals("পৌঁছে", simulateTyping(listOf("ে", "প", "ঁ", "ৗ", "ে", "ছ"), isTraditional = true))
    }

    @Test
    fun testConjunctContinuationWithPreKar() {
        // ক + ি + ্ + ল -> ক্লি
        assertEquals("ক্লি", simulateTyping(listOf("ক", "ি", "্", "ল"), isTraditional = true))
        assertEquals("ক্লি", simulateTyping(listOf("ি", "ক", "্", "ল"), isTraditional = true))
        assertEquals("বৈশিষ্ট্যে", simulateTyping(listOf("ৈ", "ব", "ি", "শ", "ে", "ষ", "্", "ট", "্য"), isTraditional = true))
        assertEquals("অস্তিত্বের", simulateTyping(listOf("অ", "ি", "স", "্", "ত", "ে", "ত", "্", "ব", "র"), isTraditional = true))
        assertEquals("চাঁদ্রে", simulateTyping(listOf("চ", "া", "ঁ", "ে", "দ", "্র"), isTraditional = true))
    }

    @Test
    fun testParkedPreKarWithZwsp() {
        assertEquals("কে\u200Bি", simulateTypingRaw(listOf("ে", "ক", "ি"), isTraditional = true))
        assertEquals("কেলি", simulateTyping(listOf("ে", "ক", "ি", "ল"), isTraditional = true))
        assertEquals("বেশি", simulateTyping(listOf("ে", "ব", "ি", "শ"), isTraditional = true))
        assertEquals("দেশি", simulateTyping(listOf("ে", "দ", "ি", "শ"), isTraditional = true))
        assertEquals("দেখি", simulateTyping(listOf("ে", "দ", "ি", "খ"), isTraditional = true))
        assertEquals("ইংরেজি", simulateTyping(listOf("ই", "ং", "ে", "র", "ি", "জ"), isTraditional = true))
        assertEquals("কোনো", simulateTyping(listOf("ো", "ক", "ো", "ন"), isTraditional = true))
        assertEquals("ক্\u200Cমি", simulateTyping(listOf("ক", "্", "্", "ি", "ম"), isTraditional = true))
        assertEquals("৫টি", simulateTyping(listOf("৫", "ি", "ট"), isTraditional = true))
        // Typing 'keli': কে + ি + ল -> কে + (parked ি) + ল -> কেলি
        assertEquals("কেলি", simulateTyping(listOf("ক", "ে", "ি", "ল"), isTraditional = true))
    }

    @Test
    fun testChanderAndPreKarAfterChandrabindu() {
        assertEquals("চাঁ\u200Bে", simulateTypingRaw(listOf("চ", "া", "ঁ", "ে"), isTraditional = true))
        assertEquals("চাঁদের", simulateTyping(listOf("চ", "া", "ঁ", "ে", "দ", "র"), isTraditional = true))
        assertEquals("চাঁদের", simulateTyping(listOf("চ", "ঁ", "া", "ে", "দ", "র"), isTraditional = true))
        assertEquals("চাঁদের", simulateTyping(listOf("চ", "া", "ঁ", "দ", "ে", "র"), isTraditional = false))

        assertEquals("হাঁসি", simulateTyping(listOf("হ", "া", "ঁ", "ি", "স"), isTraditional = true))
        assertEquals("বাঁশের", simulateTyping(listOf("ব", "া", "ঁ", "ে", "শ", "র"), isTraditional = true))
        assertEquals("খুঁজি", simulateTyping(listOf("খ", "ু", "ঁ", "ি", "জ"), isTraditional = true))
        assertEquals("গেঁয়ো", simulateTyping(listOf("ে", "গ", "ঁ", "ো", "য়"), isTraditional = true))
        assertEquals("পেঁপে", simulateTyping(listOf("ে", "প", "ঁ", "ে", "প"), isTraditional = true))
        assertEquals("পৌঁছে", simulateTyping(listOf("ৌ", "প", "ঁ", "ে", "ছ"), isTraditional = true))
        assertEquals("আঁকি", simulateTyping(listOf("আ", "ঁ", "ি", "ক"), isTraditional = true))
        assertEquals("আঁকে", simulateTyping(listOf("আ", "ঁ", "ে", "ক"), isTraditional = true))
        assertEquals("উঁকি", simulateTyping(listOf("উ", "ঁ", "ি", "ক"), isTraditional = true))
        assertEquals("চঁদে", simulateTyping(listOf("চ", "ঁ", "ে", "দ"), isTraditional = true))
    }

    @Test
    fun testRephReordering() {
        // ক + র্ -> র্ক
        assertEquals("র্ক", simulateTyping(listOf("ক", "র্"), isTraditional = true))
        // কি + র্ -> র্কি
        assertEquals("র্কি", simulateTyping(listOf("ি", "ক", "র্"), isTraditional = true))
        // ভা + র্ -> র্ভা
        assertEquals("র্ভা", simulateTyping(listOf("ভ", "া", "র্"), isTraditional = true))
        assertEquals("কর্মে", simulateTyping(listOf("ক", "ে", "ম", "র্"), isTraditional = true))
        assertEquals("নির্মিত", simulateTyping(listOf("ি", "ন", "ি", "ম", "র্", "ত"), isTraditional = true))
        assertEquals("কীর্তি", simulateTyping(listOf("ক", "ী", "ি", "ত", "র্"), isTraditional = true))
    }

    @Test
    fun testChandrabinduReordering() {
        // ঁ + া -> া + ঁ
        assertEquals("াঁ", simulateTyping(listOf("ঁ", "া"), isTraditional = true))
        assertEquals("পুঁ", simulateTyping(listOf("প", "ঁ", "ু"), isTraditional = true))
        // ঁ + ্য -> ্য + ঁ
        assertEquals("্যঁ", simulateTyping(listOf("ঁ", "্য"), isTraditional = true))
        assertEquals("হ্যাঁ", simulateTyping(listOf("হ", "্য", "া", "ঁ"), isTraditional = true))
        assertEquals("হ্যাঁ", simulateTyping(listOf("হ", "ঁ", "্য", "া"), isTraditional = true))
        assertEquals("হ্যাঁ", simulateTyping(listOf("হ", "া", "ঁ", "্য"), isTraditional = true))
    }
}
