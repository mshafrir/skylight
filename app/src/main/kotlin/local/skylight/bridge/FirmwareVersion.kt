package local.skylight.bridge

internal data class FirmwareVersion(val railVersion: String, val builtAt: String?)

private val railVersionField = Regex("""\{RAIL:([0-9]+(?:\.[0-9]+){2,3})\}""")
private val buildTimeField =
    Regex("""\{Built:([A-Z][a-z]{2} {1,2}\d{1,2} \d{4} \d\d:\d\d:\d\d)\}""")

internal fun decodeFirmwareVersion(line: String): FirmwareVersion? {
    val response = line.trim().substringAfter("{{(getVersion)}", missingDelimiterValue = "")
    if (!response.endsWith("}}")) return null
    val version = railVersionField.find(response)?.groupValues?.get(1) ?: return null
    val builtAt = buildTimeField.find(response)?.groupValues?.get(1)
    return FirmwareVersion(version, builtAt)
}
