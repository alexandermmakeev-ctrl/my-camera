package com.example.mycamera

import java.io.File

internal object LocalPhotoAi {
    init {
        System.loadLibrary("camera_ai")
    }

    fun generate(modelDirectory: File, input: File, output: File, prompt: String): Boolean =
        generateNative(
            modelDirectory.absolutePath,
            input.absolutePath,
            output.absolutePath,
            prompt
        )

    private external fun generateNative(
        modelPath: String,
        inputPath: String,
        outputPath: String,
        prompt: String
    ): Boolean
}
