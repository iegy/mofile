# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class net.iegy.mofile.** {
    *** Companion;
}
-keepclasseswithmembers class net.iegy.mofile.** {
    kotlinx.serialization.KSerializer serializer(...);
}
