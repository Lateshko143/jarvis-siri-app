package com.latesh.jarvis

object LlamaEngine {
    init {
        System.loadLibrary("jarvis_llama")
    }

    external fun loadModel(modelPath: String): Boolean
    external fun generate(prompt: String): String
}
