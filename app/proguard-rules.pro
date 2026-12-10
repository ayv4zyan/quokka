# kotlinx.serialization: keep generated serializers for the stored book format.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class app.quokka.engine.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.quokka.engine.**$$serializer { *; }
-dontwarn org.jspecify.annotations.**
-dontwarn com.google.re2j.**
