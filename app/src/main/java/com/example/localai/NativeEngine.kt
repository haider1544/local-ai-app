package com.example.localai

class NativeEngine {
    companion object {
        init {
            System.loadLibrary("localai_native")
        }
    }

    external fun loadModel(modelPath: String, threads: Int): Boolean
    external fun generateReply(
        prompt: String,
        imagePath: String?,
        threads: Int,
        maxTokens: Int
    ): String
    external fun stopGeneration()
    external fun unloadModel()
}
