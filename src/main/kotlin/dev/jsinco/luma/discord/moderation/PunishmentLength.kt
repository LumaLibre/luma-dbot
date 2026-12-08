package dev.jsinco.luma.discord.moderation

import java.time.Duration

sealed interface PunishmentLength {
    fun describe(): String

    data object Permanent : PunishmentLength {
        override fun describe() = "permanently"
    }

    data class Timed(val duration: Duration) : PunishmentLength {
        override fun describe() = "for ${format(duration)}"
    }

    companion object {
        const val USAGE_HINT = "`30m`, `2h`, `7d`, `1w`, `1d12h` or `perm`"

        private val PERMANENT_WORDS = setOf("perm", "permanent", "forever", "inf")
        private val FULL = Regex("^(?:\\d+(?:mo|[smhdwy]))+$")
        private val PART = Regex("(\\d+)(mo|[smhdwy])")

        fun parse(input: String): PunishmentLength? {
            val s = input.lowercase()
            if (s in PERMANENT_WORDS) {
                return Permanent
            }
            if (!FULL.matches(s)) {
                return null
            }

            return try {
                var total = Duration.ZERO
                for (match in PART.findAll(s)) {
                    val n = match.groupValues[1].toLong()
                    total = total.plus(
                        when (match.groupValues[2]) {
                            "s" -> Duration.ofSeconds(n)
                            "m" -> Duration.ofMinutes(n)
                            "h" -> Duration.ofHours(n)
                            "d" -> Duration.ofDays(n)
                            "w" -> Duration.ofDays(Math.multiplyExact(n, 7L))
                            "mo" -> Duration.ofDays(Math.multiplyExact(n, 30L))
                            "y" -> Duration.ofDays(Math.multiplyExact(n, 365L))
                            else -> return null
                        }
                    )
                }
                if (total.isZero) {
                    null
                } else {
                    Timed(total)
                }
            } catch (e: ArithmeticException) {
                null
            } catch (e: NumberFormatException) {
                null
            }
        }

        fun format(duration: Duration): String {
            var secs = duration.seconds
            val parts = mutableListOf<String>()
            for ((unit, size) in listOf("y" to 31_536_000L, "w" to 604_800L, "d" to 86_400L, "h" to 3_600L, "m" to 60L, "s" to 1L)) {
                if (secs >= size) {
                    parts += "${secs / size}$unit"
                    secs %= size
                }
            }
            return parts.joinToString(" ")
        }
    }
}
