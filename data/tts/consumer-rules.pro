# sherpa-onnx reads its config objects field by field over JNI and calls back into Kotlin,
# so none of its classes or members may be renamed or removed.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# The chunk callback is found over JNI by its exact `invoke([F)Ljava/lang/Integer;` signature.
-keep class com.zenread.data.tts.offline.ChunkCallback { *; }
