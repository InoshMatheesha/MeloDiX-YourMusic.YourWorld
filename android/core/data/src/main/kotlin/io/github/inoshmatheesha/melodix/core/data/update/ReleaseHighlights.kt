package io.github.inoshmatheesha.melodix.core.data.update

/** What sort of change a line of the release notes is, from the heading it sits under. */
enum class ChangeKind { New, Improved, Faster, Fixed }

/** One change, as one short line ("Going back slides like an iPhone"). */
data class ReleaseChange(val kind: ChangeKind, val text: String)

/**
 * Turns a release's Markdown notes into a short list of changes, the way the Windows
 * app does: one line per point (its bold lead, or else its first sentence), sorted by
 * the heading above it (New, Improved, Faster, Fixed). Paragraphs, pictures and the
 * install and checksum part at the end are left out, so the Updates page never shows
 * the whole notes.
 */
object ReleaseHighlights {

    fun from(markdown: String): List<ReleaseChange> {
        var kind = ChangeKind.New
        val out = mutableListOf<ReleaseChange>()
        for (raw in markdown.replace("\r\n", "\n").lines()) {
            val line = raw.trim()
            // A rule line starts the download page part (checksums).
            if (line.length > 2 && line.all { it == '-' }) break
            if (line.isEmpty() || line.startsWith("<img") || line.startsWith("![")) continue
            val heading = line.trimStart('#')
            if (heading.length < line.length && heading.startsWith(" ")) {
                val title = heading.trim()
                if (isInstallPart(title)) break
                kind = kindOf(title)
                continue
            }
            val item = line.removePrefix("- ").removePrefix("* ")
            if (item.length == line.length) continue // a paragraph
            val lead = lead(item)
            if (lead.isNotEmpty()) out += ReleaseChange(kind, lead)
        }
        return out.ifEmpty { listOf(ReleaseChange(ChangeKind.Improved, FALLBACK)) }
    }

    internal fun kindOf(heading: String): ChangeKind {
        val h = heading.lowercase()
        return when {
            "fix" in h -> ChangeKind.Fixed
            listOf("fast", "speed", "perform", "quick").any { it in h } -> ChangeKind.Faster
            listOf("improv", "better", "change", "polish").any { it in h } -> ChangeKind.Improved
            else -> ChangeKind.New
        }
    }

    /** "Install", "Download", "Checksums": how to get the file, not what changed. */
    private fun isInstallPart(heading: String): Boolean {
        val h = heading.lowercase()
        return listOf("install", "download", "checksum", "sha-256", "verify").any { it in h }
    }

    /** The bold start of a point ("**Faster search.** More words…" → "Faster search"), or its first sentence. */
    private fun lead(item: String): String {
        val bold = item.removePrefix("**").takeIf { it.length < item.length }?.substringBefore("**", missingDelimiterValue = "")
        val text = bold?.takeIf { it.isNotBlank() } ?: item.substringBefore(". ")
        return text
            .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
            .replace("*", "")
            .replace("`", "")
            .trim()
            .trimEnd('.', ':')
            .trim('"')
            .trim()
    }

    private const val FALLBACK = "Bug fixes and improvements"
}
