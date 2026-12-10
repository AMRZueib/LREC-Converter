package com.example.lrecconverter.engine.encoding

/**
 * Internal JNI binding to liblrec_mp3_jni.so and the shared encoder selected by CMake.
 */
internal object LameMp3Jni {
    init {
        System.loadLibrary("lrec_mp3_jni")
    }

    @JvmStatic
    external fun nativeCreate(
        tempOutputPath: String,
        inputSampleRateHz: Int,
        bitrateKbps: Int,
        outputSampleRateHz: Int
    ): Long

    @JvmStatic
    external fun nativeEncodeMonoPcm16(
        handle: Long,
        pcm: ShortArray,
        offset: Int,
        length: Int
    ): Long

    @JvmStatic
    external fun nativeFinish(handle: Long): LongArray

    @JvmStatic
    external fun nativeClose(handle: Long)
}
