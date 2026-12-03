package com.example.localai

object NativeEngine {
    init { System.loadLibrary("localai_native") }
    fun interface TokenCallback { fun onToken(piece: String) }
    external fun loadModel(modelPath: String, threads: Int): Boolean
    external fun loadVisionProjector(mmprojPath: String, threads: Int): Boolean
    external fun unloadVisionProjector()
    external fun getLastError(): String
    external fun generateReplyStream(formattedPrompt: String, imageRgb: ByteArray?, imgWidth: Int, imgHeight: Int, threads: Int, maxTokens: Int, temperature: Float, callback: TokenCallback?): String
    external fun generateReply(prompt: String, imagePath: String?, threads: Int, maxTokens: Int): String
    external fun stopGeneration()
    external fun unloadModel()
}
