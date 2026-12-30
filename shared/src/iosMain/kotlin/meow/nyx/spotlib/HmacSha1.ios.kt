package meow.nyx.spotlib

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.CC_SHA1_DIGEST_LENGTH
import platform.CoreCrypto.kCCHmacAlgSHA1

@OptIn(ExperimentalForeignApi::class)
internal actual fun hmacSha1(
    key: ByteArray,
    data: ByteArray,
): ByteArray {
    val result = ByteArray(CC_SHA1_DIGEST_LENGTH)
    key.usePinned { pinnedKey ->
        data.usePinned { pinnedData ->
            result.usePinned { pinnedResult ->
                CCHmac(
                    algorithm = kCCHmacAlgSHA1,
                    key = if (key.isEmpty()) null else pinnedKey.addressOf(0),
                    keyLength = key.size.toULong(),
                    data = if (data.isEmpty()) null else pinnedData.addressOf(0),
                    dataLength = data.size.toULong(),
                    macOut = pinnedResult.addressOf(0),
                )
            }
        }
    }
    return result
}
