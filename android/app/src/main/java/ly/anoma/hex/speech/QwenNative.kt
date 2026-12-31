package ly.anoma.hex.speech

internal object QwenNative {
    init { System.loadLibrary("hexqwen") }
    external fun load(path: ByteArray): Boolean
    external fun run(prompt: ByteArray, millis: Int): ByteArray?
    external fun abort()
    external fun release()
}
