package com.aliceincradle.launcher.logging

/**
 * Masks sensitive credentials, OSS signatures, Cloudflare tokens, and auth headers
 * before logs are persisted or exported.
 */
object LogSanitizer {
    private val queryParamRegex = Regex(
        """(?i)([?&](?:x-oss-signature|x-oss-credential|x-oss-security-token|__cf_chl_tk|__cf_chl_rt_tk|cf_clearance|token|access_token|auth|signature)=)([^&\s"']+)"""
    )
    private val headerOrKeyValueRegex = Regex(
        """(?i)((?:authorization|cookie|set-cookie|x-oss-security-token|cf_clearance|access_token|token)\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s,;]+)""",
        RegexOption.IGNORE_CASE
    )
    private val bearerRegex = Regex("""(?i)(bearer\s+)[A-Za-z0-9._\-+/=]+""")

    fun sanitize(input: String): String {
        if (input.isEmpty()) return input
        var out = queryParamRegex.replace(input) { "${it.groupValues[1]}***" }
        out = bearerRegex.replace(out) { "${it.groupValues[1]}***" }
        out = headerOrKeyValueRegex.replace(out) { "${it.groupValues[1]}***" }
        return out
    }
}
