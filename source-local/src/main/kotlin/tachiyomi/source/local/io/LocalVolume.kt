package tachiyomi.source.local.io

data class LocalVolume(val series: String, val number: Int)

private val volumeSuffix = Regex(
    """(?i)(?:vol(?:ume)?[. _-]*|\bv[. _-]*|第\s*)([0-9]+)\s*(?:卷|巻|冊|册)?$""",
)

fun localVolume(stem: String): LocalVolume? {
    val name = stem.trimEnd(' ', ']', '】', ')', '）')
    val match = volumeSuffix.find(name) ?: return null
    val number = match.groupValues[1].toIntOrNull() ?: return null
    val series = name.take(match.range.first).trimEnd(' ', '-', '_', '.', '[', '【', '(', '（')
    return LocalVolume(series, number)
}
