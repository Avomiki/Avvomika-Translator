# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class ru.avvomika.ts4.**$$serializer { *; }
-keepclassmembers class ru.avvomika.ts4.** { *** Companion; }
-keepclasseswithmembers class ru.avvomika.ts4.** { kotlinx.serialization.KSerializer serializer(...); }
# javax.xml (DOM/Transformer) are platform classes on Android
-dontwarn javax.xml.**
-dontwarn org.w3c.dom.**
