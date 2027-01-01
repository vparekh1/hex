package ly.anoma.hex.speech

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioSystem

/** Host-only graph contract check, using the very same features and decoder as Android. */
fun main(args: Array<String>) {
    val root = File(args.single())
    val env = OrtEnvironment.getEnvironment()
    val pieces = tdtVocabulary(File("../app/src/debug/assets/parakeet.tokens").readLines())
    val clip = AudioSystem.getAudioInputStream(File("../app/src/diagnostics/assets/speed-test.wav"))
    val buffer = ByteBuffer.wrap(clip.use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val pcm = ShortArray(buffer.remaining())
    buffer.get(pcm)
    ParakeetTdt(env, pieces) { part ->
        val model = root.walkTopDown().single { it.name == "$part.onnx" && it.isFile }
        OrtSession.SessionOptions().use {
            it.setIntraOpNumThreads(2)
            it.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            env.createSession(model.absolutePath, it).also { graph ->
                println("::notice::Parakeet $part ${graph.inputInfo.values} -> ${graph.outputInfo.values}")
            }
        }
    }.use {
        val result = try {
            it.transcribe(pcm)
        } catch (error: Throwable) {
            println("::error::Parakeet model error " + error.stackTraceToString().take(800).replace('\n', ' '))
            throw error
        }
        println("::notice::Bundled test clip output " + result.take(250).replace(Regex("[^a-zA-Z .',?!]"), "_"))
        println("::notice::Opening four seconds " + it.transcribe(pcm.copyOf(64000)).take(100).replace(Regex("[^a-zA-Z .',?!]"), "_"))
        check(passesParakeetProbe(result)) { "Fixed speech clip failed the transcription check" }
        val phrases = listOf("Jai Shri Krishna", "Cloudflare", "Bhagvad Gita", "fellow Americans") +
            List(252) { index -> "sample phrase " + ('a' + index / 26) + ('a' + index % 26) }
        check(passesParakeetProbe(it.transcribe(pcm, phrases))) { "The 256 phrases changed the test clip meaning" }
        println("::notice::Parakeet passed with 256 dynamic hints")
        println("::notice::Parakeet passed the 11-second transcription check with the v3 vocabulary")
    }
}
