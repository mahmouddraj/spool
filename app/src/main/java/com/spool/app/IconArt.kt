package com.spool.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream

/** Draws simple 16x16 pixel icons (a number or letter on a coloured tile) for tracks with no good library match. */
object IconArt {
    class Rendered(val png: ByteArray, val preview: ImageBitmap)

    // 3x5 pixel font
    private val FONT: Map<Char, List<String>> = mapOf(
        '0' to listOf("###", "#.#", "#.#", "#.#", "###"),
        '1' to listOf(".#.", "##.", ".#.", ".#.", "###"),
        '2' to listOf("###", "..#", "###", "#..", "###"),
        '3' to listOf("###", "..#", "###", "..#", "###"),
        '4' to listOf("#.#", "#.#", "###", "..#", "..#"),
        '5' to listOf("###", "#..", "###", "..#", "###"),
        '6' to listOf("###", "#..", "###", "#.#", "###"),
        '7' to listOf("###", "..#", "..#", ".#.", ".#."),
        '8' to listOf("###", "#.#", "###", "#.#", "###"),
        '9' to listOf("###", "#.#", "###", "..#", "###"),
        'A' to listOf(".#.", "#.#", "###", "#.#", "#.#"),
        'B' to listOf("##.", "#.#", "##.", "#.#", "##."),
        'C' to listOf(".##", "#..", "#..", "#..", ".##"),
        'D' to listOf("##.", "#.#", "#.#", "#.#", "##."),
        'E' to listOf("###", "#..", "##.", "#..", "###"),
        'F' to listOf("###", "#..", "##.", "#..", "#.."),
        'G' to listOf(".##", "#..", "#.#", "#.#", ".##"),
        'H' to listOf("#.#", "#.#", "###", "#.#", "#.#"),
        'I' to listOf("###", ".#.", ".#.", ".#.", "###"),
        'J' to listOf("..#", "..#", "..#", "#.#", ".#."),
        'K' to listOf("#.#", "#.#", "##.", "#.#", "#.#"),
        'L' to listOf("#..", "#..", "#..", "#..", "###"),
        'M' to listOf("#.#", "###", "###", "#.#", "#.#"),
        'N' to listOf("##.", "#.#", "#.#", "#.#", "#.#"),
        'O' to listOf(".#.", "#.#", "#.#", "#.#", ".#."),
        'P' to listOf("##.", "#.#", "##.", "#..", "#.."),
        'Q' to listOf(".#.", "#.#", "#.#", "##.", ".##"),
        'R' to listOf("##.", "#.#", "##.", "#.#", "#.#"),
        'S' to listOf(".##", "#..", ".#.", "..#", "##."),
        'T' to listOf("###", ".#.", ".#.", ".#.", ".#."),
        'U' to listOf("#.#", "#.#", "#.#", "#.#", "###"),
        'V' to listOf("#.#", "#.#", "#.#", "#.#", ".#."),
        'W' to listOf("#.#", "#.#", "###", "###", "#.#"),
        'X' to listOf("#.#", "#.#", ".#.", "#.#", "#.#"),
        'Y' to listOf("#.#", "#.#", ".#.", ".#.", ".#."),
        'Z' to listOf("###", "..#", ".#.", "#..", "###"),
        '!' to listOf(".#.", ".#.", ".#.", "...", ".#."),
        '?' to listOf("###", "..#", ".##", "...", ".#."),
        '+' to listOf("...", ".#.", "###", ".#.", "..."),
        '-' to listOf("...", "...", "###", "...", "...")
    )

    private val PALETTE = intArrayOf(
        0xEF5350, 0xFB8C00, 0xFDD835, 0x66BB6A, 0x26A69A, 0x42A5F5, 0x7E57C2, 0xEC407A
    )

    fun supports(c: Char) = c.uppercaseChar() in FONT

    /** Renders 1 to 3 characters (letters, digits, ! ? + -) onto a coloured 16x16 tile. */
    fun render(text: String, colorSeed: Int): Rendered {
        val chars = text.uppercase().filter { it in FONT }.take(3)
        if (chars.isEmpty()) error("Use letters or numbers for an icon")
        val bg = 0xFF000000.toInt() or PALETTE[Math.floorMod(colorSeed, PALETTE.size)]
        val lum = (0.299 * ((bg shr 16) and 255) + 0.587 * ((bg shr 8) and 255) + 0.114 * (bg and 255))
        val fg = if (lum > 170) 0xFF222222.toInt() else 0xFFFFFFFF.toInt()

        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0 until 16) for (x in 0 until 16) bmp.setPixel(x, y, bg)
        // Rounded pixel corners
        for ((x, y) in listOf(0 to 0, 1 to 0, 0 to 1, 15 to 0, 14 to 0, 15 to 1, 0 to 15, 1 to 15, 0 to 14, 15 to 15, 14 to 15, 15 to 14)) {
            bmp.setPixel(x, y, 0)
        }

        val sc = when (chars.length) { 1 -> 3; 2 -> 2; else -> 1 }
        val gap = if (chars.length > 1) sc else 0
        val w = chars.length * 3 * sc + (chars.length - 1) * gap
        val h = 5 * sc
        val x0 = (16 - w) / 2
        val y0 = (16 - h) / 2
        for ((ci, ch) in chars.withIndex()) {
            val rows = FONT.getValue(ch)
            val cx = x0 + ci * (3 * sc + gap)
            for (r in 0 until 5) for (c in 0 until 3) {
                if (rows[r][c] != '#') continue
                for (dy in 0 until sc) for (dx in 0 until sc) bmp.setPixel(cx + c * sc + dx, y0 + r * sc + dy, fg)
            }
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Rendered(out.toByteArray(), bmp.asImageBitmap())
    }

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
        "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )
    private val ORDINALS = mapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6,
        "seventh" to 7, "eighth" to 8, "ninth" to 9, "tenth" to 10, "eleventh" to 11, "twelfth" to 12
    )

    private fun wordsToInt(words: List<String>): Int? {
        if (words.isEmpty()) return null
        var total = 0
        for (w in words) {
            total += when {
                w in ORDINALS -> ORDINALS.getValue(w)
                w in TENS -> TENS.getValue(w)
                ONES.indexOf(w) >= 0 -> ONES.indexOf(w)
                else -> return null
            }
        }
        return total.takeIf { it in 1..100 }
    }

    /** The number in titles like "Chapter 3", "Part Two", "Track 07" or "04 - Song", if there is one. */
    fun numberIn(title: String): Int? {
        val t = title.trim().lowercase()
        Regex("^(?:chapter|part|book|track|episode|day|lesson|story|song|page)\\s*(\\d{1,3})\\b").find(t)
            ?.let { return it.groupValues[1].toInt().takeIf { n -> n in 1..100 } }
        Regex("^(?:chapter|part|book|track|episode|day|lesson|story|song|page)\\s+([a-z]+(?:[ -][a-z]+)?)").find(t)
            ?.let { m -> wordsToInt(m.groupValues[1].split(' ', '-')) ?.let { return it } }
        return null
    }
}
