package com.mattgeorge.tincan

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat

/**
 * Synchronous MediaCodec AAC-LC encoder: 16-bit interleaved PCM in, ADTS frames out.
 *
 * Not thread-safe: call [encode] and [release] from the single capture thread.
 * Every encoded access unit is prefixed with [Adts.header] and handed to [onFrame].
 */
class AacEncoder(
    private val sampleRate: Int = 48_000,
    private val channels: Int = 2,
    bitRate: Int = 160_000,
    private val onFrame: (ByteArray) -> Unit,
) {
    private val bytesPerFrame = channels * 2
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    private var pcmFramesQueued = 0L

    var aacFramesOut = 0L
        private set

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    /** Feeds [length] bytes of PCM; drains any encoded output as it goes. */
    fun encode(pcm: ByteArray, offset: Int, length: Int) {
        var off = offset
        var remaining = length - length % bytesPerFrame
        while (remaining > 0) {
            val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index < 0) {
                drain()
                continue
            }
            val buffer = codec.getInputBuffer(index) ?: continue
            buffer.clear()
            val n = minOf(remaining, buffer.remaining() - buffer.remaining() % bytesPerFrame)
            buffer.put(pcm, off, n)
            val ptsUs = pcmFramesQueued * 1_000_000L / sampleRate
            codec.queueInputBuffer(index, 0, n, ptsUs, 0)
            pcmFramesQueued += n / bytesPerFrame
            off += n
            remaining -= n
            drain()
        }
    }

    private fun drain() {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index >= 0 -> {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0) {
                        val out = codec.getOutputBuffer(index)
                        if (out != null) {
                            out.position(info.offset)
                            out.limit(info.offset + info.size)
                            val frame = ByteArray(Adts.HEADER_SIZE + info.size)
                            Adts.header(info.size, sampleRate, channels).copyInto(frame)
                            out.get(frame, Adts.HEADER_SIZE, info.size)
                            aacFramesOut++
                            onFrame(frame)
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                }
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                else -> Unit // INFO_OUTPUT_FORMAT_CHANGED: nothing to do, ADTS carries the config.
            }
        }
    }

    fun release() {
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        codec.release()
    }

    private companion object {
        const val INPUT_TIMEOUT_US = 10_000L
    }
}
