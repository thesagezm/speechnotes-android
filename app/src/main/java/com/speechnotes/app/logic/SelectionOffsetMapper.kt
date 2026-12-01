package com.speechnotes.app.logic

/**
 * Maps a selection made in a RENDERED surface onto the same place in the
 * text the SPEECH engine reads.
 *
 * Ported from speechnotes-ios's `Packages/SpeechLogic/SelectionOffsetMapper.swift`
 * (the iOS reference) — the algorithm is kept identical so the two
 * platforms resolve the same passage to the same offset.
 *
 * Why this exists: the reader surfaces and the engine do not read the same
 * string. The web reader hands over the DOM's own block text (soft wrapped
 * lines, tabs, non-breaking spaces, entities already decoded), while the
 * engine reads the chapter's EXTRACTED — and sanitised — text. The two
 * carry the same words but never the same bytes, so "start reading here"
 * cannot be a byte offset copied across.
 *
 * The mapper therefore normalises whitespace on BOTH sides while recording
 * where every normalised character came from, finds the block inside the
 * speech text, adds the intra-block offset, and maps the result back onto
 * the ORIGINAL speech offset. Whitespace is the only difference it can
 * bridge safely: it never reorders, drops or rewrites a word.
 */
object SelectionOffsetMapper {

    /**
     * The speech offset of a selection's START.
     *
     * @param blockText the text of the block the selection sits in (the
     *   paragraph / list item / DOM element the selection belongs to).
     * @param blockOffset the selection's start, as a UTF-16 offset into
     *   [blockText].
     * @param speechText the text the engine will speak.
     * @return the matching UTF-16 offset into [speechText], or null when
     *   the block cannot be found in it (the caller then falls back to
     *   searching the SELECTED text alone).
     */
    fun speechOffset(blockText: String, blockOffset: Int, speechText: String): Int? {
        if (blockOffset < 0 || blockOffset > blockText.length) return null
        val block = Normalized(blockText)
        val speech = Normalized(speechText)
        if (block.text.isEmpty() || speech.text.isEmpty()) return null
        val match = speech.text.indexOf(block.text)
        if (match < 0) return null
        val matchStart = match
        // The intra-block offset indexes the ORIGINAL block text; the
        // normalised text is what was searched, so the offset has to be
        // translated first (whitespace runs collapse, and a collapsed run
        // still occupies one position).
        val inner = block.normalizedIndexAtOrAfter(blockOffset)
        val target = matchStart + inner
        if (target < 0 || target >= speech.map.size) return null
        return speech.map[target]
    }

    /**
     * The speech offset of a selected passage — the fallback for when the
     * CONTAINING block cannot be found in the speech text (a deck's shape
     * text, a PDF page's extracted prose, a block the extraction re-flowed).
     *
     * @param selectedText the selected passage.
     * @param speechText the text the engine will speak.
     * @return the matching UTF-16 offset into [speechText], or null when
     *   the passage does not occur in it.
     */
    fun speechOffset(selectedText: String, speechText: String): Int? {
        val selection = Normalized(selectedText)
        val speech = Normalized(speechText)
        if (selection.text.isEmpty() || speech.text.isEmpty()) return null
        val match = speech.text.indexOf(selection.text)
        if (match < 0) return null
        return speech.map[match]
    }

    // MARK: - Normalisation

    /**
     * A whitespace-normalised string plus, for every normalised character,
     * the UTF-16 offset it came from.
     *
     * The rules: every run of whitespace becomes ONE space, leading and
     * trailing whitespace disappears, and nothing else is touched. The map
     * has one extra trailing entry (the original's length) so an offset
     * that sits at the very end of a block still resolves.
     */
    private class Normalized(original: String) {
        val text: String
        /** `map[i]` = the UTF-16 offset in the ORIGINAL string of the i-th
         * normalised character; `map[text.length]` = the original's length. */
        val map: IntArray

        init {
            val characters = StringBuilder()
            val offsets = ArrayList<Int>()
            var cursor = 0
            var pendingSpace = false
            var spaceOrigin = 0
            var emittedAny = false
            var index = 0
            while (index < original.length) {
                val character = original[index]
                val start = cursor
                cursor++
                if (character.isWhitespace()) {
                    // A run of whitespace collapses into ONE space; the run
                    // carries no content, so it is anchored at the run's
                    // FIRST character — that keeps every later character's
                    // offset equal to its original one.
                    if (emittedAny && !pendingSpace) {
                        pendingSpace = true
                        spaceOrigin = start
                    }
                    index++
                    continue
                }
                if (pendingSpace) {
                    characters.append(' ')
                    offsets.add(spaceOrigin)
                    pendingSpace = false
                }
                characters.append(character)
                offsets.add(start)
                emittedAny = true
                index++
            }
            text = characters.toString()
            map = IntArray(offsets.size + 1)
            for (i in offsets.indices) map[i] = offsets[i]
            map[offsets.size] = original.length
        }

        /**
         * The index of the first normalised character that starts at or
         * after the original UTF-16 [offset]. Binary search — [map] is
         * non-decreasing.
         */
        fun normalizedIndexAtOrAfter(offset: Int): Int {
            if (offset <= 0) return 0
            var low = 0
            var high = map.size - 1
            while (low < high) {
                val mid = (low + high) / 2
                if (map[mid] < offset) {
                    low = mid + 1
                } else {
                    high = mid
                }
            }
            return low
        }
    }
}
