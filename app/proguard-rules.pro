# Preserve generic signatures and annotations for Gson models
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Keep sherpa-onnx JNI classes and native bridge methods
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Keep Gson serialized config, history, LLM, and i18n models
-keep class com.localvoice.ime.data.** { *; }
-keep class com.localvoice.ime.llm.** { *; }
-keep class com.localvoice.ime.i18n.ParsedLanguagePack { *; }
-keep class com.localvoice.ime.i18n.LanguagePackMeta { *; }

# Optional codecs in commons-compress not used by .tar.bz2 extraction
-dontwarn org.apache.commons.compress.compressors.brotli.**
-dontwarn org.apache.commons.compress.compressors.lzma.**
-dontwarn org.apache.commons.compress.compressors.xz.**
-dontwarn org.apache.commons.compress.compressors.zstandard.**
-dontwarn org.apache.commons.compress.compressors.lz4.**
-dontwarn org.apache.commons.compress.compressors.snappy.**
-dontwarn org.apache.commons.compress.compressors.pack200.**
-dontwarn javax.naming.**
