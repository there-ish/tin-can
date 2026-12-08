package com.mattgeorge.tincan

import com.mattgeorge.tincan.ReceiverMessages.Action
import com.mattgeorge.tincan.ReceiverMessages.Command
import com.mattgeorge.tincan.ReceiverMessages.Metadata
import com.mattgeorge.tincan.ReceiverMessages.State
import com.mattgeorge.tincan.ReceiverMessages.Stats
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverMessagesTest {

    @Test
    fun `metadata encodes every field the receiver reads`() {
        val json = JSONObject(
            ReceiverMessages.encode(
                Metadata("Song", "Artist", "Album", "data:image/jpeg;base64,AAAA", "http://10.0.0.2:8080/art.jpg?v=1a2b3c4d"),
            ),
        )
        assertEquals("metadata", json.getString("type"))
        assertEquals("Song", json.getString("title"))
        assertEquals("Artist", json.getString("artist"))
        assertEquals("Album", json.getString("album"))
        assertEquals("data:image/jpeg;base64,AAAA", json.getString("artDataUrl"))
        assertEquals("http://10.0.0.2:8080/art.jpg?v=1a2b3c4d", json.getString("artUrl"))
    }

    @Test
    fun `missing metadata fields are explicit nulls`() {
        val json = JSONObject(ReceiverMessages.encode(Metadata("Song", null, null, null, null)))
        for (k in listOf("artist", "album", "artDataUrl", "artUrl")) {
            assertTrue("$k present", json.has(k))
            assertTrue("$k null", json.isNull(k))
        }
    }

    @Test
    fun `metadata round trips, including quotes and unicode`() {
        val m = Metadata("He said \"hi\" \\ ok", "Sigur Rós – 日本", null, null, "http://x/art.jpg?v=1&a=2")
        assertEquals(m, ReceiverMessages.decode(ReceiverMessages.encode(m)))
    }

    @Test
    fun `state encodes as a boolean`() {
        val json = JSONObject(ReceiverMessages.encode(State(false)))
        assertEquals("state", json.getString("type"))
        assertFalse(json.getBoolean("playing"))
        assertEquals(State(true), ReceiverMessages.decode("""{"type":"state","playing":true}"""))
    }

    @Test
    fun `commands from the receiver decode`() {
        assertEquals(Command(Action.PLAY), ReceiverMessages.decode("""{"type":"command","action":"play"}"""))
        assertEquals(Command(Action.PAUSE), ReceiverMessages.decode("""{"type":"command","action":"pause"}"""))
        assertEquals(Command(Action.NEXT), ReceiverMessages.decode("""{"type":"command","action":"next"}"""))
        assertEquals(Command(Action.PREVIOUS), ReceiverMessages.decode("""{"type":"command","action":"previous"}"""))
    }

    @Test
    fun `commands round trip`() {
        for (a in Action.entries) {
            val json = ReceiverMessages.encode(Command(a))
            assertEquals(a.wire, JSONObject(json).getString("action"))
            assertEquals(Command(a), ReceiverMessages.decode(json))
        }
    }

    @Test
    fun `stats decode with nulls and numbers`() {
        assertEquals(
            Stats(1.25, "PLAYING", 1.0),
            ReceiverMessages.decode("""{"type":"stats","bufferSec":1.25,"playerState":"PLAYING","rate":1}"""),
        )
        assertEquals(Stats(null, null, null), ReceiverMessages.decode("""{"type":"stats","bufferSec":null}"""))
    }

    @Test
    fun `bad input decodes to null and never throws`() {
        val bad = listOf(
            null, "", "   ", "not json", "[1,2]", "{}",
            """{"type":"command","action":"rewind"}""",
            """{"type":"command"}""",
            """{"type":"state","playing":"yes"}""",
            """{"type":"state"}""",
            """{"type":"launch-missiles"}""",
            """{"type":"metadata",""",
        )
        for (s in bad) assertNull("for $s", ReceiverMessages.decode(s))
    }

    @Test
    fun `unexpected field types are treated as missing`() {
        val m = ReceiverMessages.decode("""{"type":"metadata","title":42,"artist":"A"}""")
        assertEquals(Metadata(null, "A", null, null, null), m)
    }

    @Test
    fun `namespace matches the receiver page`() {
        assertEquals("urn:x-cast:com.thereish.tincan", ReceiverMessages.NAMESPACE)
    }
}
