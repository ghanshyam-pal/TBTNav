package com.example.tbtnav

import android.app.Notification
import android.os.Bundle
import java.util.Calendar
import kotlin.math.roundToInt

data class ParsedMapsNav(
    val iconId: Int,
    val distanceMeters: Int,
    val etaMinutes: Int,
    val remainingMeters: Int?, // null when Maps notification only shows Arrival Time
    val roundaboutExit: Int,
    val actionTitle: String,
    val roadName: String,
    val rawSubText: String,
    val isArrived: Boolean,
    val isRerouting: Boolean
)

object GoogleMapsParser {

    private val DIST_REGEX = Regex("(\\d+(?:[.,]\\d+)?)\\s*(km|m|ft|mi)\\b", RegexOption.IGNORE_CASE)
    private val HR_MIN_REGEX = Regex("(?:(\\d+)\\s*(?:hr|h)\\s*)?(\\d+)\\s*min", RegexOption.IGNORE_CASE)
    private val HR_ONLY_REGEX = Regex("(\\d+)\\s*(?:hr|h)\\b", RegexOption.IGNORE_CASE)

    // Matches 12h ("9:25 PM", "09:25 pm", "9:25\u202FPM") and 24h ("21:25") arrival times
    private val CLOCK_12H_REGEX = Regex("\\b(1[0-2]|0?[1-9]):([0-5]\\d)\\s*([ap]\\.?m\\.?)\\b", RegexOption.IGNORE_CASE)
    private val CLOCK_24H_REGEX = Regex("(?:eta|arrival|arrive[^\\d]*)?\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b", RegexOption.IGNORE_CASE)

    private val EXIT_ORDINAL_REGEX = Regex("(\\d+)(?:st|nd|rd|th)\\s+exit", RegexOption.IGNORE_CASE)
    private val EXIT_NUM_REGEX = Regex("exit\\s+(\\d+)", RegexOption.IGNORE_CASE)

    fun parse(notification: Notification): ParsedMapsNav? {
        val extras: Bundle = notification.extras ?: return null

        val title = normalizeSpaces(extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        val text = normalizeSpaces(extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        val bigText = normalizeSpaces(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
        val subText = normalizeSpaces(extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        val summaryText = normalizeSpaces(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString())

        val metaFooter = listOf(subText, summaryText).filter { it.isNotEmpty() }.joinToString(" · ")
        val combined = "$title | $text | $metaFooter"
        if (title.isEmpty() && text.isEmpty()) return null

        val looksLikeNav = metaFooter.contains("min", ignoreCase = true) ||
                metaFooter.contains("km", ignoreCase = true) ||
                CLOCK_12H_REGEX.containsMatchIn(metaFooter) ||
                DIST_REGEX.containsMatchIn(title) ||
                DIST_REGEX.containsMatchIn(text) ||
                combined.contains("rerouting", ignoreCase = true) ||
                combined.contains("destination", ignoreCase = true)

        if (!looksLikeNav && (notification.flags and Notification.FLAG_ONGOING_EVENT) == 0) {
            return null
        }

        val turnDistMeters = extractFirstDistanceMeters(title)
            ?: extractFirstDistanceMeters(text)
            ?: 0

        val instructionText = when {
            bigText.isNotBlank() && !bigText.equals(title, ignoreCase = true) -> bigText
            text.isNotBlank() -> text
            else -> title
        }.replace("\n", " ").trim()

        val fullDirectionText = "$title $instructionText".trim()

        val isRerouting = fullDirectionText.contains("rerouting", ignoreCase = true) ||
                fullDirectionText.contains("recalculating", ignoreCase = true)

        val isArrived = fullDirectionText.contains("destination", ignoreCase = true) &&
                (fullDirectionText.contains("arrive", ignoreCase = true) ||
                        fullDirectionText.contains("on the left", ignoreCase = true) ||
                        fullDirectionText.contains("on the right", ignoreCase = true) ||
                        turnDistMeters <= 15)

        val exitNum = extractRoundaboutExit(fullDirectionText)
        val iconId = mapDirectionToRiztaIcon(fullDirectionText, exitNum, isArrived, isRerouting)

        // 1. ETA Time: Primary = (Arrival Clock Time - Current Time), Fallback = "X hr Y min" duration
        val etaMinutes = computeMinutesFromArrivalClock(metaFooter)
            ?: computeMinutesFromArrivalClock(combined)
            ?: extractDurationMinutes(metaFooter)

        // 2. Remaining Distance: Look in subText/summaryText first (never blindly copy turnDistMeters unless arrived)
        val remainingMeters: Int? = extractFirstDistanceMeters(metaFooter)
            ?: if (isArrived) 0 else null

        val roadName = extractRoadSummary(instructionText)

        return ParsedMapsNav(
            iconId = iconId,
            distanceMeters = turnDistMeters,
            etaMinutes = if (isArrived) 0 else etaMinutes,
            remainingMeters = remainingMeters,
            roundaboutExit = exitNum,
            actionTitle = instructionText.ifEmpty { title },
            roadName = roadName,
            rawSubText = metaFooter,
            isArrived = isArrived,
            isRerouting = isRerouting
        )
    }

    /**
     * Subtracts (Arrival Time - Current Device Time) in minutes.
     * Handles AM/PM, 24-hour clock, and midnight wrap-around (e.g. 11:50 PM -> 12:15 AM = 25 min).
     */
    private fun computeMinutesFromArrivalClock(source: String): Int? {
        if (source.isBlank()) return null

        var targetHour24: Int? = null
        var targetMin: Int? = null

        val m12 = CLOCK_12H_REGEX.find(source)
        if (m12 != null) {
            val rawHr = m12.groupValues[1].toIntOrNull() ?: return null
            val min = m12.groupValues[2].toIntOrNull() ?: return null
            val ampm = m12.groupValues[3].lowercase().replace(".", "")
            targetHour24 = when {
                ampm == "pm" && rawHr < 12 -> rawHr + 12
                ampm == "am" && rawHr == 12 -> 0
                else -> rawHr
            }
            targetMin = min
        } else {
            val m24 = CLOCK_24H_REGEX.find(source)
            if (m24 != null) {
                targetHour24 = m24.groupValues[1].toIntOrNull()
                targetMin = m24.groupValues[2].toIntOrNull()
            }
        }

        if (targetHour24 == null || targetMin == null) return null

        val now = Calendar.getInstance()
        val nowTotalMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val arrivalTotalMinutes = targetHour24 * 60 + targetMin

        var diffMinutes = arrivalTotalMinutes - nowTotalMinutes
        // Handle midnight rollover (e.g., riding at 23:45 with arrival at 00:10 -> +25 mins)
        if (diffMinutes < -10) {
            diffMinutes += 24 * 60
        }
        return diffMinutes.coerceAtLeast(0)
    }

    private fun normalizeSpaces(input: String?): String =
        input?.replace('\u202F', ' ')?.replace('\u00A0', ' ')?.trim().orEmpty()

    fun mapDirectionToRiztaIcon(
        raw: String,
        exitNumber: Int,
        isArrived: Boolean,
        isRerouting: Boolean
    ): Int {
        val s = raw.lowercase()
        if (isRerouting) return 3
        if (isArrived) return 2

        if (s.contains("roundabout") || s.contains("rotary") || s.contains("traffic circle") || exitNumber > 0) {
            return when {
                s.contains("left") || exitNumber == 1 -> 13
                s.contains("right") || exitNumber >= 3 -> 14
                s.contains("straight") || exitNumber == 2 -> 12
                else -> 12
            }
        }

        if (s.contains("u-turn") || s.contains("u turn") || s.contains("make a u")) {
            return if (s.contains("left")) 15 else 16
        }

        if (s.contains("merge")) return 25

        if (s.contains("ramp") || s.contains("take exit") || s.contains("exit onto") || s.contains("slip road")) {
            return if (s.contains("right")) 24 else 23
        }

        if (s.contains("fork") || s.contains("keep left") || s.contains("keep right")) {
            return if (s.contains("right")) 22 else 21
        }

        if (s.contains("sharp left") || s.contains("sharply left") || s.contains("hard left")) return 19
        if (s.contains("sharp right") || s.contains("sharply right") || s.contains("hard right")) return 20

        if (s.contains("slight left") || s.contains("slightly left") || s.contains("bear left")) return 17
        if (s.contains("slight right") || s.contains("slightly right") || s.contains("bear right")) return 18

        if (s.contains("left")) return 10
        if (s.contains("right")) return 11

        return 9
    }

    private fun extractRoundaboutExit(text: String): Int {
        EXIT_ORDINAL_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        EXIT_NUM_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return 0
    }

    private fun extractFirstDistanceMeters(text: String): Int? {
        val m = DIST_REGEX.find(text) ?: return null
        val num = m.groupValues[1].replace(",", ".").toDoubleOrNull() ?: return null
        val unit = m.groupValues[2].lowercase()
        return when (unit) {
            "km" -> (num * 1000.0).roundToInt()
            "m" -> num.roundToInt()
            "mi" -> (num * 1609.34).roundToInt()
            "ft" -> (num * 0.3048).roundToInt()
            else -> num.roundToInt()
        }
    }

    private fun extractDurationMinutes(subText: String): Int {
        HR_MIN_REGEX.find(subText)?.let { m ->
            val hrs = m.groupValues[1].toIntOrNull() ?: 0
            val mins = m.groupValues[2].toIntOrNull() ?: 0
            return hrs * 60 + mins
        }
        HR_ONLY_REGEX.find(subText)?.let { m ->
            val hrs = m.groupValues[1].toIntOrNull() ?: 0
            return hrs * 60
        }
        return 0
    }

    private fun extractRoadSummary(instruction: String): String {
        val ontoIdx = instruction.indexOf(" onto ", ignoreCase = true)
        if (ontoIdx >= 0) return instruction.substring(ontoIdx + 6).trim()
        val towardIdx = instruction.indexOf(" toward ", ignoreCase = true)
        if (towardIdx >= 0) return instruction.substring(towardIdx + 8).trim()
        return instruction.take(26).trim()
    }
}