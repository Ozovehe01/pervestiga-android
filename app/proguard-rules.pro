# The release leaves out library code nothing here calls (R8), which is most of what the libraries bring.
# The app's own code stays whole and every name stays as written, so a crash report reads as the source does.
-dontobfuscate
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature,SourceFile,LineNumberTable
-keep class app.pervestiga.** { *; }

# Read by name or by type while running, which R8 can't see: the server's client and its JSON.
-keep class io.github.jan.supabase.** { *; }
-keep class io.ktor.** { *; }
-keep class kotlinx.serialization.** { *; }
# TeX's commands name the Java methods that draw them.
-keep class ru.noties.jlatexmath.** { *; }
-keep class org.scilab.forge.jlatexmath.** { *; }
# Named in the libraries, only on a computer.
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**
