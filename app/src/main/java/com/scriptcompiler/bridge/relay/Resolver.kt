package com.scriptcompiler.bridge.relay

data class ResolvedMedia(val url: String, val headers: Map<String, String>, val protocol: String)

fun interface Resolver {
    fun resolve(pageUrl: String): ResolvedMedia
}

const val DEFAULT_PORT = 9876

const val YTDLP_FORMAT =
    "best[protocol^=http][protocol!*=dash][height<=?720][vcodec!=?none][acodec!=?none]" +
        "/best[height<=?720][vcodec!=?none][acodec!=?none]" +
        "/best[vcodec!=?none][acodec!=?none]"

val YTDLP_ARGS = listOf("--no-playlist", "--ies", "default,-generic", "-f", YTDLP_FORMAT)

const val RESOLVE_TIMEOUT_MS = 30_000L
