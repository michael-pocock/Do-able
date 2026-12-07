# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.michaelp.doable.** {
    *** Companion;
}
-keepclasseswithmembers class com.michaelp.doable.** {
    kotlinx.serialization.KSerializer serializer(...);
}
