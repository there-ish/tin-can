package com.mattgeorge.tincan

/**
 * ADTS (Audio Data Transport Stream) header builder. Pure Kotlin, no Android deps,
 * so it is covered by a plain JVM unit test.
 *
 * MediaCodec's AAC encoder emits raw AAC access units. A raw AAC stream has no framing,
 * so each unit gets a 7-byte ADTS header (no CRC) to make a self-synchronising
 * `audio/aac` stream that a client can join at any frame boundary.
 *
 * Layout (bits):
 *   syncword(12)=0xFFF  id(1)=0 (MPEG-4)  layer(2)=0  protection_absent(1)=1
 *   profile(2)=audioObjectType-1  sf_index(4)  private(1)=0  channel_cfg(3)
 *   original(1)=0  home(1)=0  copyright_id(1)=0  copyright_start(1)=0
 *   frame_length(13) (header + payload)  buffer_fullness(11)=0x7FF (VBR)
 *   raw_data_blocks(2)=0 (one AAC frame per ADTS frame)
 */
object Adts {
    const val HEADER_SIZE = 7

    /** MPEG-4 audio object type for AAC-LC. */
    const val AOT_AAC_LC = 2

    /** Largest value the 13-bit frame_length field can hold. */
    const val MAX_FRAME_LENGTH = 0x1FFF

    private val SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350,
    )

    /** ADTS sampling_frequency_index for [sampleRate]; throws if the rate has no index. */
    fun sampleRateIndex(sampleRate: Int): Int {
        val index = SAMPLE_RATES.indexOf(sampleRate)
        require(index >= 0) { "No ADTS sampling frequency index for $sampleRate Hz" }
        return index
    }

    /**
     * Builds the 7-byte ADTS header for one AAC frame of [payloadLength] bytes.
     *
     * @param audioObjectType MPEG-4 audio object type (2 = AAC-LC); ADTS can carry 1..4.
     * @param channelConfig 1 = mono, 2 = stereo (1..7).
     */
    fun header(
        payloadLength: Int,
        sampleRate: Int = 48_000,
        channelConfig: Int = 2,
        audioObjectType: Int = AOT_AAC_LC,
    ): ByteArray {
        require(payloadLength >= 0) { "payloadLength must be >= 0, was $payloadLength" }
        val frameLength = payloadLength + HEADER_SIZE
        require(frameLength <= MAX_FRAME_LENGTH) {
            "ADTS frame length $frameLength exceeds $MAX_FRAME_LENGTH"
        }
        require(audioObjectType in 1..4) { "ADTS profile must be AOT 1..4, was $audioObjectType" }
        require(channelConfig in 1..7) { "channelConfig must be 1..7, was $channelConfig" }
        val profile = audioObjectType - 1
        val sfIndex = sampleRateIndex(sampleRate)
        val bufferFullness = 0x7FF

        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(), // 1111 0 00 1 : sync low nibble, MPEG-4, layer 0, no CRC
            ((profile shl 6) or (sfIndex shl 2) or (channelConfig shr 2)).toByte(),
            (((channelConfig and 0x3) shl 6) or (frameLength shr 11)).toByte(),
            ((frameLength shr 3) and 0xFF).toByte(),
            (((frameLength and 0x7) shl 5) or (bufferFullness shr 6)).toByte(),
            (((bufferFullness and 0x3F) shl 2) or 0 /* raw_data_blocks - 1 */).toByte(),
        )
    }

    /** Returns header + payload as one array: a complete ADTS frame. */
    fun frame(payload: ByteArray, sampleRate: Int = 48_000, channelConfig: Int = 2): ByteArray {
        val header = header(payload.size, sampleRate, channelConfig)
        return header + payload
    }
}
