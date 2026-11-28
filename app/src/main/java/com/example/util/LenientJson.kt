package com.example.util

import kotlinx.serialization.json.Json

val LenientJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
    encodeDefaults = true
}
