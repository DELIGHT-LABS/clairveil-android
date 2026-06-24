# Clairveil avoids reflection-heavy public APIs. These attributes keep optional
# adapters and future generated bindings stable under R8 without preserving the
# entire SDK surface.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations
-keepattributes RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations
-keepattributes AnnotationDefault

# If host apps provide JNI-based signers, preserve native method names.
-keepclasseswithmembernames class * {
    native <methods>;
}
