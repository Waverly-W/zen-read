# sherpa-onnx reads its config objects field by field over JNI and calls back into Kotlin,
# so none of its classes or members may be renamed or removed.
-keep class com.k2fsa.sherpa.onnx.** { *; }
