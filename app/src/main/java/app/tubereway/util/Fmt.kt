package app.tubereway.util

/** Small Persian-facing formatting helpers (digits, view counts, relative time). Pure, so unit-tested. */
object Fmt {
    private val FA = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    /** Latin digits in [s] rewritten as Persian digits; everything else is left as-is. */
    fun faDigits(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in '0'..'9') FA[c - '0'] else c)
    }

    fun faNum(n: Long): String = faDigits(n.toString())

    /** A compact view-count label, e.g. «۱٫۲ میلیون بازدید», «۳۴ هزار بازدید», «۸۵۰ بازدید». 0 → "". */
    fun views(n: Long): String {
        if (n <= 0) return ""
        val body = when {
            n >= 1_000_000 -> oneDecimal(n, 1_000_000) + " میلیون"
            n >= 1_000 -> oneDecimal(n, 1_000) + " هزار"
            else -> faNum(n)
        }
        return "$body بازدید"
    }

    /** n/unit to one decimal, trimming a trailing «٫۰», in Persian digits (۱۰۰۰۰۰۰ → «۱», ۱۲۰۰۰۰۰ → «۱٫۲»). */
    private fun oneDecimal(n: Long, unit: Long): String {
        val whole = n / unit
        val tenth = (n % unit) * 10 / unit
        return if (tenth == 0L) faNum(whole) else "${faNum(whole)}٫${faNum(tenth)}"
    }

    /** A short «چند وقت پیش» from a past epoch-millis, or "" if unknown/future. */
    fun ago(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val d = nowMs - epochMs
        if (epochMs <= 0 || d < 0) return ""
        val min = d / 60_000
        val hr = d / 3_600_000
        val day = d / 86_400_000
        return when {
            min < 1 -> "همین حالا"
            hr < 1 -> "${faNum(min)} دقیقه پیش"
            day < 1 -> "${faNum(hr)} ساعت پیش"
            day < 7 -> "${faNum(day)} روز پیش"
            day < 30 -> "${faNum(day / 7)} هفته پیش"
            day < 365 -> "${faNum(day / 30)} ماه پیش"
            else -> "${faNum(day / 365)} سال پیش"
        }
    }
}
