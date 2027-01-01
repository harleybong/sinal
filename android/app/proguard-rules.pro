# Ponte JNI do núcleo Rust: os nomes nativos precisam ficar.
-keep class app.sinal.RustCore { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
# Componentes do manifesto e classes do app mantêm o nome, para
# o Baseline Profile e a ponte JNI casarem com o dex final. O
# R8 ainda encolhe e otimiza o restante, principalmente a
# biblioteca padrão do Kotlin.
-keep class app.sinal.** { *; }
-keepattributes Signature, InnerClasses, EnclosingMethod
-dontwarn kotlin.**

-dontwarn org.jetbrains.annotations.**
