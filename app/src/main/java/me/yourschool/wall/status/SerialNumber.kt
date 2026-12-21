package me.yourschool.wall.status

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * M5: Serial number = CATEGORY_PREFIX + yyyyMMdd + SEQ [ + -SUB ]
 *
 * Example: TB20251220-007, TB20251220-007-2 (resubmit/revision).
 *
 * Used for:
 *   - In-text marker (so readers can reference a post)
 *   - In-image watermark (anti-theft attribution)
 *   - Status ledger key
 */
data class SerialNumber(val full: String, val prefix: String, val date: String, val seq: Int, val sub: Int) {

    override fun toString(): String = full

    fun nextSub(existing: Set<String>): SerialNumber {
        var s = sub
        while (true) {
            s += 1
            val candidate = build(prefix, date, seq, if (s == 0) 0 else s)
            if (candidate !in existing) return parse(candidate)
        }
    }

    companion object {
        private val fmtDay = SimpleDateFormat("yyyyMMdd", Locale.US)

        fun generate(category: String, existing: Set<String>): SerialNumber {
            val prefix = normalizePrefix(category)
            val date = fmtDay.format(Date())
            var seq = 1
            while (true) {
                val candidate = build(prefix, date, seq, 0)
                if (candidate !in existing) return parse(candidate)
                seq++
                if (seq > 999) error("Daily sequence overflow for $prefix/$date")
            }
        }

        fun parse(s: String): SerialNumber {
            val m = Regex("^([A-Z]+)(\\d{8})-(\\d{3})(?:-(\\d+))?$").find(s)
                ?: throw IllegalArgumentException("Bad serial: $s")
            return SerialNumber(
                full = s,
                prefix = m.groupValues[1],
                date = m.groupValues[2],
                seq = m.groupValues[3].toInt(),
                sub = m.groupValues[4].toIntOrNull() ?: 0
            )
        }

        private fun build(prefix: String, date: String, seq: Int, sub: Int): String {
            val base = "%s%s-%03d".format(prefix, date, seq)
            return if (sub == 0) base else "$base-$sub"
        }

        private fun normalizePrefix(category: String): String {
            val map = mapOf(
                "表白" to "TB", "告白" to "TB",
                "失物" to "SW", "招领" to "SW",
                "二手" to "ES", "闲置" to "ES",
                "咨询" to "ZX", "提问" to "ZX",
                "活动" to "HD", "社团" to "ST",
                "吐槽" to "TC", "树洞" to "SD",
                "通知" to "TZ", "寻人" to "XR",
            )
            val upper = category.uppercase().take(2)
            for ((k, v) in map) if (category.contains(k)) return v
            return if (upper.all { it.isLetterOrDigit() } && upper.isNotEmpty()) upper else "GN"
        }
    }
}
