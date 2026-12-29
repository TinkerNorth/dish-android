// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.update

// The app's shared version grammar and ordering: MAJOR.MINOR.PATCH parsed to an int triple and
// compared as a tuple. The updater uses strict `^\d+\.\d+\.\d+$` (no prefix, prerelease, or
// metadata), while capability/diagnostics checks also accept `MAJOR.MINOR` or `-prerelease`
// suffixes via [parseSemVerPrefix].
data class UpdateVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<UpdateVersion> {
    override fun compareTo(other: UpdateVersion): Int = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString(): String = "$major.$minor.$patch"
}

private val STRICT_VERSION = Regex("^([0-9]+)\\.([0-9]+)\\.([0-9]+)$")

// The build's own versionName is `git describe`: the tag, or the tag
// followed by "-<commits>-g<hash>" (and "-dirty") on a build past it.
// Such a build reports the tag's version, the one its versionCode is
// derived from, so a developer build is offered the same releases as
// the tag it came from.
private val DESCRIBED_BUILD = Regex("^([0-9]+\\.[0-9]+\\.[0-9]+)(?:-[0-9]+-g[0-9a-f]+)?(?:-dirty)?$")

// Strict `^\d+\.\d+\.\d+$`. Rejects anything else: empty parts,
// signs, spaces, prefixes, suffixes, or a component that overflows Int.
internal fun parseUpdateVersion(text: String): UpdateVersion? {
    val match = STRICT_VERSION.matchEntire(text) ?: return null
    val (a, b, c) = match.destructured
    val major = a.toIntOrNull()
    val minor = b.toIntOrNull()
    val patch = c.toIntOrNull()
    return if (major == null || minor == null || patch == null) null else UpdateVersion(major, minor, patch)
}

// Lenient numeric prefix (1..3 dot-separated non-negative integers, ignoring any `-prerelease`
// suffix, missing minor/patch padded with 0). Used when comparing remote Satellite server versions.
fun parseSemVerPrefix(text: String?): UpdateVersion? {
    val core = text?.substringBefore('-')?.takeIf(String::isNotEmpty) ?: return null
    val parts = core.split('.').map { it.toIntOrNull() }
    val valid = parts.isNotEmpty() && parts.size <= 3 && parts.all { it != null && it >= 0 }
    if (!valid) return null
    return UpdateVersion(
        major = parts[0] ?: return null,
        minor = parts.getOrNull(1) ?: 0,
        patch = parts.getOrNull(2) ?: 0,
    )
}

internal fun updateVersionOfBuild(versionName: String): UpdateVersion? =
    DESCRIBED_BUILD.matchEntire(versionName)?.let { parseUpdateVersion(it.groupValues[1]) }

fun isValidVersion(text: String): Boolean = parseUpdateVersion(text) != null

// True iff BOTH parse and candidate > baseline: malformed input can never rank
// above a real version.
fun isStrictlyNewer(
    candidate: String,
    baseline: String,
): Boolean {
    val c = parseUpdateVersion(candidate) ?: return false
    val b = parseUpdateVersion(baseline) ?: return false
    return c > b
}
