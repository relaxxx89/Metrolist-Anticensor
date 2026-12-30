package meow.nyx.spotlib

internal expect fun hmacSha1(
    key: ByteArray,
    data: ByteArray,
): ByteArray
