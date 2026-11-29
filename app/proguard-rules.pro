# Smart Play persists DragModel samples with kotlinx-serialization.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class com.ghosthand.app.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.ghosthand.app.**$$serializer { *; }
-keepclassmembers class com.ghosthand.app.** { *** Companion; }
# Accessibility service, receivers and providers are referenced from the manifest.
-keep class com.ghosthand.app.AutoPlayerService { *; }
