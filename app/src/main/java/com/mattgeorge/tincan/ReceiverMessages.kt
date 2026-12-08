package com.mattgeorge.tincan

import org.json.JSONException
import org.json.JSONObject

/**
 * JSON messages on Tin Can's custom Cast channel ([NAMESPACE]), shared with receiver/index.html.
 *
 *   phone -> receiver  {"type":"metadata","title","artist","album","artDataUrl","artUrl"}
 *   phone -> receiver  {"type":"state","playing":true|false}
 *   receiver -> phone  {"type":"command","action":"play"|"pause"|"next"|"previous"}
 *   receiver -> phone  {"type":"stats","bufferSec":1.2,"playerState":"PLAYING","rate":1.0}  (debug)
 *
 * Missing metadata fields are sent as JSON null. Pure JVM (org.json), so it is unit-testable.
 */
object ReceiverMessages {
    const val NAMESPACE = "urn:x-cast:com.thereish.tincan"

    sealed interface Message

    data class Metadata(
        val title: String?,
        val artist: String?,
        val album: String?,
        val artDataUrl: String?,
        val artUrl: String?,
    ) : Message

    data class State(val playing: Boolean) : Message

    data class Command(val action: Action) : Message

    data class Stats(val bufferSec: Double?, val playerState: String?, val rate: Double?) : Message

    enum class Action(val wire: String) {
        PLAY("play"), PAUSE("pause"), NEXT("next"), PREVIOUS("previous");

        companion object {
            fun fromWire(s: String?): Action? = entries.firstOrNull { it.wire == s }
        }
    }

    fun encode(m: Message): String = when (m) {
        is Metadata -> JSONObject()
            .put("type", "metadata")
            .putNullable("title", m.title)
            .putNullable("artist", m.artist)
            .putNullable("album", m.album)
            .putNullable("artDataUrl", m.artDataUrl)
            .putNullable("artUrl", m.artUrl)
        is State -> JSONObject().put("type", "state").put("playing", m.playing)
        is Command -> JSONObject().put("type", "command").put("action", m.action.wire)
        is Stats -> JSONObject()
            .put("type", "stats")
            .putNullable("bufferSec", m.bufferSec)
            .putNullable("playerState", m.playerState)
            .putNullable("rate", m.rate)
    }.toString()

    /** Null for malformed JSON, an unknown type or a bad command. Never throws. */
    fun decode(json: String?): Message? {
        if (json.isNullOrBlank()) return null
        val o = try {
            JSONObject(json)
        } catch (_: JSONException) {
            return null
        }
        return when (o.optString("type")) {
            "metadata" -> Metadata(
                title = o.str("title"),
                artist = o.str("artist"),
                album = o.str("album"),
                artDataUrl = o.str("artDataUrl"),
                artUrl = o.str("artUrl"),
            )
            "state" -> if (o.opt("playing") is Boolean) State(o.getBoolean("playing")) else null
            "command" -> Action.fromWire(o.str("action"))?.let { Command(it) }
            "stats" -> Stats(o.num("bufferSec"), o.str("playerState"), o.num("rate"))
            else -> null
        }
    }

    private fun JSONObject.putNullable(key: String, value: Any?): JSONObject =
        put(key, value ?: JSONObject.NULL)

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else (opt(key) as? String)

    private fun JSONObject.num(key: String): Double? =
        if (isNull(key)) null else (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }
}
