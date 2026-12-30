package com.metrolist.shared.uncensor

import kotlinx.cinterop.BetaInteropApi
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.precomposedStringWithCompatibilityMapping

@OptIn(BetaInteropApi::class)
internal actual fun normalizeUnicodeCompatibility(text: String): String =
    NSString.create(string = text).precomposedStringWithCompatibilityMapping
