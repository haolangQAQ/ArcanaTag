package com.pictag.app.data

/**
 * Every hash within the radius differs by at most one bit in at least one band.
 * Only anchor hashes need indexing because joining a group requires an anchor match.
 */
internal class VisualNearCandidateIndex(private val radius: Int, capacity: Int) {
    private val bandCount = radius / 2 + 1
    private val useBuckets = radius <= 14
    private val bands = if (useBuckets) List(bandCount) { HashMap<Long, MutableList<Int>>() } else emptyList()
    private val anchors = ArrayList<Int>()
    private val seen = IntArray(capacity) { -1 }

    fun add(hash: Long, anchor: Int) {
        if (!useBuckets) {
            anchors += anchor
            return
        }
        for ((band, buckets) in bands.withIndex()) {
            val bits = bandBits(band)
            buckets.getOrPut(bandValue(hash, band, bits)) { ArrayList() }.add(anchor)
        }
    }

    fun possibleAnchors(hash: Long, query: Int): List<Int> {
        if (!useBuckets) return anchors
        val matches = ArrayList<Int>()
        for ((band, buckets) in bands.withIndex()) {
            val bits = bandBits(band)
            val key = bandValue(hash, band, bits)
            addMatches(buckets[key], query, matches)
            if (radius == 0) continue
            for (bit in 0 until bits) {
                addMatches(buckets[key xor (1L shl bit)], query, matches)
            }
        }
        return matches
    }

    private fun bandBits(band: Int): Int =
        (band + 1) * PerceptualHash.VALID_BITS / bandCount - band * PerceptualHash.VALID_BITS / bandCount

    private fun bandValue(hash: Long, band: Int, bits: Int): Long =
        (hash ushr (band * PerceptualHash.VALID_BITS / bandCount)) and ((1L shl bits) - 1)

    private fun addMatches(bucket: List<Int>?, query: Int, into: MutableList<Int>) {
        for (anchor in bucket.orEmpty()) {
            if (seen[anchor] == query) continue
            seen[anchor] = query
            into += anchor
        }
    }
}
