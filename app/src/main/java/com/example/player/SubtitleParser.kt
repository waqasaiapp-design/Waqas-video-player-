package com.example.player

import android.content.Context
import android.net.Uri
import com.example.data.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

object SubtitleParser {

    suspend fun parseUri(context: Context, uri: Uri, fileName: String? = null): List<SubtitleCue> =
        withContext(Dispatchers.IO) {
            runCatching {
                val inputStream = context.contentResolver.openInputStream(uri) ?: return@withContext emptyList()
                val text = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8)).use { it.readText() }
                    .removePrefix("\uFEFF")
                val ext = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
                when {
                    ext == "ass" || ext == "ssa" || text.contains("[Script Info]", ignoreCase = true) ->
                        parseAssSsa(text)
                    ext == "vtt" || text.trimStart().startsWith("WEBVTT", ignoreCase = true) ->
                        parseSrtOrVtt(text)
                    else -> parseSrtOrVtt(text)
                }
            }.getOrDefault(emptyList())
        }

    private fun parseSrtOrVtt(raw: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val blocks = normalized.split(Regex("\n\\s*\n"))
        val timeRegex = Regex("""(\d{1,2}:)?\d{2}:\d{2}[.,]\d{2,3}\s*-->\s*(\d{1,2}:)?\d{2}:\d{2}[.,]\d{2,3}""")

        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val timeLineIndex = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (timeLineIndex == -1) continue
            val timeLine = lines[timeLineIndex]
            val parts = timeLine.split("-->")
            if (parts.size < 2) continue
            val startMs = parseTimestampMs(parts[0].trim().substringBefore(' '))
            val endMs = parseTimestampMs(parts[1].trim().substringBefore(' '))
            if (endMs <= startMs) continue
            val cueText = lines.drop(timeLineIndex + 1)
                .joinToString("\n")
                .replace(Regex("<[^>]*>"), "")
                .trim()
            if (cueText.isNotEmpty()) {
                cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = cueText))
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseAssSsa(raw: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        var inEvents = false
        var startIdx = 1
        var endIdx = 2
        var textIdx = 9

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.equals("[Events]", ignoreCase = true)) {
                inEvents = true
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                inEvents = false
                continue
            }
            if (!inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                val cols = line.substringAfter(':').split(',').map { it.trim().lowercase() }
                cols.indexOf("start").takeIf { it >= 0 }?.let { startIdx = it }
                cols.indexOf("end").takeIf { it >= 0 }?.let { endIdx = it }
                cols.indexOf("text").takeIf { it >= 0 }?.let { textIdx = it }
            } else if (line.startsWith("Dialogue:", ignoreCase = true)) {
                val payload = line.substringAfter(':').trimStart()
                val fields = payload.split(',', limit = textIdx + 1)
                if (fields.size <= textIdx) continue
                val startMs = parseAssTimestampMs(fields[startIdx].trim())
                val endMs = parseAssTimestampMs(fields[endIdx].trim())
                if (endMs <= startMs) continue
                val cleaned = fields[textIdx]
                    .replace(Regex("""\{[^}]*\}"""), "")
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .replace("\\h", " ")
                    .trim()
                if (cleaned.isNotEmpty()) {
                    cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = cleaned))
                }
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimestampMs(token: String): Long {
        val normalized = token.replace(',', '.')
        val parts = normalized.split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: 0L
                val m = parts[1].toLongOrNull() ?: 0L
                val secParts = parts[2].split('.')
                val s = secParts[0].toLongOrNull() ?: 0L
                val ms = (secParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLongOrNull()) ?: 0L
                h * 3_600_000L + m * 60_000L + s * 1_000L + ms
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: 0L
                val secParts = parts[1].split('.')
                val s = secParts[0].toLongOrNull() ?: 0L
                val ms = (secParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLongOrNull()) ?: 0L
                m * 60_000L + s * 1_000L + ms
            }
            else -> 0L
        }
    }

    private fun parseAssTimestampMs(token: String): Long {
        val parts = token.split(':')
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: 0L
        val m = parts[1].toLongOrNull() ?: 0L
        val secParts = parts[2].split('.')
        val s = secParts[0].toLongOrNull() ?: 0L
        val cs = (secParts.getOrNull(1)?.padEnd(2, '0')?.take(2)?.toLongOrNull()) ?: 0L
        return h * 3_600_000L + m * 60_000L + s * 1_000L + cs * 10L
    }

    fun findActiveCue(cues: List<SubtitleCue>, positionMs: Long, delayMs: Long): String? {
        if (cues.isEmpty()) return null
        val adjusted = positionMs - delayMs
        var low = 0
        var high = cues.lastIndex
        var match: SubtitleCue? = null
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cue = cues[mid]
            when {
                adjusted < cue.startMs -> high = mid - 1
                adjusted > cue.endMs -> low = mid + 1
                else -> {
                    match = cue
                    break
                }
            }
        }
        return match?.text
    }
}
