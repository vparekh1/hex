package ly.anoma.hex.speech

import android.content.res.AssetFileDescriptor
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteBuffer

/** No playback, video decoding or intermediate files. The caller consumes
 * each chunk synchronously, so even a long movie needs only one PCM window. */
internal object RecordingAudio {
    class Error(val note: String) : Exception()
    private const val unsupported = "Unsupported audio format. Try a different recording."
    private const val tooLong = "Choose a recording up to 30 minutes long."
    private const val limitSeconds = 30 * 60

    fun read(file: AssetFileDescriptor, cancelled: () -> Boolean, emit: (ShortArray, Int) -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw Error("No audio track in this file.")
            val format = extractor.getTrackFormat(track)
            if (format.getLong(MediaFormat.KEY_DURATION, -1L) > limitSeconds * 1_000_000L) throw Error(tooLong)
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw Error(unsupported)
            var samples = 0
            val consume: (ShortArray, Int) -> Unit = { block, count ->
                samples += count
                if (samples > limitSeconds * 16000) throw Error(tooLong)
                emit(block, count)
            }
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                val pcm = converter(format, consume)
                val buffer = ByteBuffer.allocateDirect(1024 * 1024)
                while (!cancelled() && extractor.sampleTime >= 0) {
                    buffer.clear()
                    val size = readSample(extractor, buffer)
                    buffer.position(0).limit(size)
                    pcm.add(buffer)
                    if (!extractor.advance()) break
                }
                if (!cancelled()) pcm.finish()
            } else {
                val decoder = MediaCodec.createDecoderByType(mime)
                try {
                    decoder.configure(format, null, null, 0)
                    decoder.start()
                    decode(decoder, extractor, cancelled, consume)
                } finally { decoder.release() }
            }
            if (!cancelled() && samples == 0) throw Error("No audio to transcribe.")
        } finally { extractor.release() }
    }

    private fun converter(format: MediaFormat, emit: (ShortArray, Int) -> Unit): RecordingPcm {
        val encoding = when (format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)) {
            AudioFormat.ENCODING_PCM_8BIT -> RecordingPcm.Format.U8
            AudioFormat.ENCODING_PCM_16BIT -> RecordingPcm.Format.S16
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> RecordingPcm.Format.S24
            AudioFormat.ENCODING_PCM_32BIT -> RecordingPcm.Format.S32
            AudioFormat.ENCODING_PCM_FLOAT -> RecordingPcm.Format.FLOAT
            else -> throw Error(unsupported)
        }
        return RecordingPcm(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), encoding, emit)
    }

    private fun readSample(extractor: MediaExtractor, buffer: ByteBuffer): Int {
        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0 ||
            extractor.sampleSize > buffer.capacity()) throw Error(unsupported)
        return extractor.readSampleData(buffer, 0).also { if (it < 0) throw Error(unsupported) }
    }

    private fun decode(decoder: MediaCodec, extractor: MediaExtractor, cancelled: () -> Boolean,
                       emit: (ShortArray, Int) -> Unit) {
        val info = MediaCodec.BufferInfo()
        var pcm: RecordingPcm? = null
        var sentEnd = false
        var progress = SystemClock.elapsedRealtime()
        while (!cancelled()) {
            val index = if (sentEnd) -1 else decoder.dequeueInputBuffer(0)
            if (index >= 0) {
                val time = extractor.sampleTime
                if (time < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    sentEnd = true
                } else {
                    val size = readSample(extractor, checkNotNull(decoder.getInputBuffer(index)))
                    decoder.queueInputBuffer(index, 0, size, time, 0)
                    extractor.advance()
                }
                progress = SystemClock.elapsedRealtime()
            }
            val out = decoder.dequeueOutputBuffer(info, if (index >= 0) 0L else 10000L)
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                pcm?.finish()
                pcm = converter(decoder.outputFormat, emit)
            } else if (out >= 0) {
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val data = checkNotNull(decoder.getOutputBuffer(out))
                        data.position(info.offset).limit(info.offset + info.size)
                        val stream = pcm ?: converter(decoder.outputFormat, emit).also { pcm = it }
                        stream.add(data)
                    }
                } finally { decoder.releaseOutputBuffer(out, false) }
                progress = SystemClock.elapsedRealtime()
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } else if (SystemClock.elapsedRealtime() - progress > 15000) throw Error(unsupported)
        }
        if (!cancelled()) pcm?.finish()
    }
}
