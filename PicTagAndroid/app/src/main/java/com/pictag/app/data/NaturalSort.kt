package com.pictag.app.data

/**
 * Natural alphanumeric filename comparator (`p1 < p2 < p10`, `第2话 < 第10话`),
 * with fullwidth digit normalization (`０..９` -> `0..9`) and overflow-free big-number comparison.
 */
object NaturalSort {
    val FilenameComparator: Comparator<String> = Comparator { a, b -> compare(a, b) }

    fun compare(rawA: String, rawB: String): Int {
        val lenA = rawA.length
        val lenB = rawB.length
        var ia = 0
        var ib = 0

        while (ia < lenA && ib < lenB) {
            val ca = normalizeDigit(rawA[ia])
            val cb = normalizeDigit(rawB[ib])
            val aIsDigit = ca in '0'..'9'
            val bIsDigit = cb in '0'..'9'

            if (aIsDigit && bIsDigit) {
                val endA = scanDigitsEnd(rawA, ia, lenA)
                val endB = scanDigitsEnd(rawB, ib, lenB)

                val nzA = skipLeadingZeros(rawA, ia, endA)
                val nzB = skipLeadingZeros(rawB, ib, endB)
                val sigLenA = endA - nzA
                val sigLenB = endB - nzB

                if (sigLenA != sigLenB) {
                    return sigLenA.compareTo(sigLenB)
                }
                for (k in 0 until sigLenA) {
                    val da = normalizeDigit(rawA[nzA + k])
                    val db = normalizeDigit(rawB[nzB + k])
                    if (da != db) return da.compareTo(db)
                }
                // Equal numeric magnitude: fewer leading zeros comes first ("1" before "01").
                val rawChunkLenA = endA - ia
                val rawChunkLenB = endB - ib
                if (rawChunkLenA != rawChunkLenB) {
                    return rawChunkLenA.compareTo(rawChunkLenB)
                }
                ia = endA
                ib = endB
            } else if (aIsDigit != bIsDigit) {
                return if (aIsDigit) -1 else 1
            } else {
                val lowerA = ca.lowercaseChar()
                val lowerB = cb.lowercaseChar()
                if (lowerA != lowerB) return lowerA.compareTo(lowerB)
                ia++
                ib++
            }
        }
        if (ia < lenA || ib < lenB) {
            return (lenA - ia).compareTo(lenB - ib)
        }
        return rawA.compareTo(rawB)
    }

    private fun normalizeDigit(c: Char): Char =
        if (c in '\uFF10'..'\uFF19') ('0'.code + (c.code - '\uFF10'.code)).toChar() else c

    private fun scanDigitsEnd(s: String, start: Int, limit: Int): Int {
        var i = start
        while (i < limit) {
            val c = normalizeDigit(s[i])
            if (c !in '0'..'9') break
            i++
        }
        return i
    }

    private fun skipLeadingZeros(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && normalizeDigit(s[i]) == '0') {
            i++
        }
        return i
    }
}
