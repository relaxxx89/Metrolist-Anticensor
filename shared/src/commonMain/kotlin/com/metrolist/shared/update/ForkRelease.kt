package com.metrolist.shared.update

const val AUR_PACKAGE_NAME = "metrolist-anticensor-bin"
const val AUR_PACKAGE_URL = "https://aur.archlinux.org/packages/$AUR_PACKAGE_NAME"

data class AurPackageVersion(
    val base: String,
    val pkgrel: Int,
)

private val AUR_VERSION_PATTERN =
    Regex("^v?((?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*))\\+aur\\.([1-9]\\d*)$")

fun parseAurPackageVersion(value: String): AurPackageVersion? {
    val match = AUR_VERSION_PATTERN.matchEntire(value) ?: return null
    val base = match.groupValues[1]
    if (ReleaseVersion.parse(base) == null) return null
    return AurPackageVersion(base, match.groupValues[2].toIntOrNull() ?: return null)
}

fun isAurPackageVersion(value: String): Boolean = parseAurPackageVersion(value) != null

/**
 * Compares GitHub release candidates with an installed fork version. Same-base build numbers only break ties when
 * both sides carry one, so a plain base never replaces a numbered install.
 */
fun compareForkReleaseVersions(
    candidate: String,
    current: String,
): Int {
    val candidateVersion = ReleaseVersion.parse(candidate) ?: return 0
    val currentVersion = ReleaseVersion.parse(current) ?: return 0
    val baseComparison = candidateVersion.copy(build = 0).compareTo(currentVersion.copy(build = 0))
    if (baseComparison != 0) return baseComparison
    val candidateBuild = candidateVersion.build.takeIf { it > 0 }
    val currentBuild = currentVersion.build.takeIf { it > 0 }
    return when {
        candidateBuild == null -> if (currentBuild == null) 0 else -1
        currentBuild == null -> 0
        else -> candidateBuild.compareTo(currentBuild)
    }
}
