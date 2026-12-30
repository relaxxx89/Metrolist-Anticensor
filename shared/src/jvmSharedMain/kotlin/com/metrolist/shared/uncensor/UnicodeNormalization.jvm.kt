package com.metrolist.shared.uncensor

import java.text.Normalizer

internal actual fun normalizeUnicodeCompatibility(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
