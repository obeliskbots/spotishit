# R8 rules of the phone and TV app.
#
# R8 removes unused code, optimizes the rest and shortens the names of library classes and of
# members. The mapping file that is stored next to each APK restores the names in a stack trace.
#
# Members that app code looks up by name (PlaybackReflect, getMethod and getField) need no rule
# here: the build reads those names from the compiled classes and generates their rules
# (LookupRulesPlugin in build-logic). The rules below cover uses of a name that the generator
# cannot see. docs/r8-reflection-audit.md describes both, and how to check them.

# Stack traces carry positions that the mapping file translates into source files and lines. With
# the file name "SourceFile" R8 may leave the tables of line numbers out: Android 8 and later then
# report the position in the method's code instead, as in "Unknown Source:42", and the mapping file
# holds the lines for those positions. Any other name keeps the tables, about 60 KB in the package.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# The app puts a java.lang.reflect.Proxy in front of Media3's ExoMediaDrm. A proxy passes a checked
# exception on as it is only when the interface declares it; without the declaration the caller
# receives an UndeclaredThrowableException. Media3 reads NotProvisionedException from openSession to
# run Android's own first set-up of the device's DRM, so the declarations of this interface stay.
-keepattributes Exceptions
-keep,allowshrinking,allowoptimization,allowobfuscation interface androidx.media3.exoplayer.drm.ExoMediaDrm { *; }

# App classes keep the name they have in the source. Log lines, the diagnostics page and saved
# instance state contain class names, and HiddenUiRelease.webPage compares the package. Numbered
# classes (lambdas and anonymous classes) only keep their package, so R8 can merge them.
-keep,allowshrinking,allowoptimization class !**$0*,!**$1*,!**$2*,!**$3*,!**$4*,!**$5*,!**$6*,!**$7*,!**$8*,!**$9*,com.music.**,com.metrolist.**
-keeppackagenames com.music.**,com.metrolist.**

# The shortened names stand in one package of their own. A plugin that runs in the app process
# looks for its classes in the app first, so its own shortened names must not occur here.
-flattenpackagehierarchy spotishit

# ---- Native code and WebView ----

# The native FFmpeg and ONNX libraries call these classes by class and member name.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class ai.onnxruntime.** { *; }

# Scripts in a WebView call these methods by name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ---- Extensions and plugins ----

# Extensions and plugins are compiled against the plugin API and link to it by name.
-keep class com.music.spotui.plugin.api.** { *; }

# A sandboxed extension uses the Kotlin standard library of this app and has no copy of its own
# (ExtensionSlotService), so the public library stays complete. The first three annotations hold data
# for debuggers and kotlin-reflect, which is not used; leaving them out lets R8 drop them from
# every class. With kotlin.Deprecated kept, R8 writes one of its annotations with a repeated element,
# and Android 17 then refuses to load the whole dex file (section G of tools/r8/reflection_audit.py).
#
# R8 may copy the code of a function into the app's own calls where an extension cannot override it:
# in final classes, and in the classes that hold top-level functions (their names contain "Kt__").
# The function itself stays as it is. In every other class allowoptimization would mark methods as
# final that an extension may override.
-keep,allowoptimization final class !kotlin.Deprecated,!kotlin.Metadata,!kotlin.jvm.internal.SourceDebugExtension,!kotlin.coroutines.jvm.internal.DebugMetadata,kotlin.** { public protected *; }
-keep,allowoptimization class kotlin.**Kt__**,kotlin.jvm.internal.Intrinsics { public protected *; }
-keep !final class !kotlin.Deprecated,!kotlin.Metadata,!kotlin.jvm.internal.SourceDebugExtension,!kotlin.coroutines.jvm.internal.DebugMetadata,!kotlin.**Kt__**,!kotlin.jvm.internal.Intrinsics,kotlin.** { public protected *; }

# ExtensionSlotManager starts one of these numbered services by its class name.
-keep class com.music.spotui.extensions.ExtensionSlot* { *; }

# The web engine plugin runs in the app process and links to these classes, some of them through
# their private fields and methods.
-keep class com.music.spotui.webengine.** { *; }
-keep class org.mozilla.geckoview.** { *; }
-keep class com.music.spotui.di.SpotifyWebPlayer { *; }
-keep class com.music.spotui.di.ForeignAutoplay* { *; }
-keep class com.music.spotui.di.SongPlayer { *** getHoldingFailedTrack(); }
-keep class com.music.spotui.lyrics.ResourceBrowser { *** restoreSurface(...); }
-keep class com.music.spotui.lyrics.ResourceWeb { *** foreign(...); *** released(...); }
-keep class com.music.spotui.lyrics.SpicyIdle { *** beginRequest(); *** endRequest(); *** closed; *** host; *** wake; }
-keep class com.music.spotui.stream.Lang { *** message(...); *** scope(...); *** toast(...); }
-keep class com.music.spotui.stream.PlaybackAccounts { *** application; *** browserContext(); *** configured(); *** cookie(...); *** keyCookie(...); }
-keep class com.music.spotui.stream.ProtectedBrowser { *** open(...); *** dismiss(...); }
-keep class com.music.spotui.stream.ProviderBridge { *** current(); *** primaryCatalog(...); }
-keep class kotlinx.serialization.json.Json { *** Default; *** encodeToString(...); *** parseToJsonElement(...); }
-keep class kotlinx.serialization.json.JsonObject
-keep class kotlinx.serialization.json.JsonObjectSerializer { *** INSTANCE; }
-keep class okhttp3.HttpUrl { *** host(); }
-keep class okhttp3.Interceptor { *; }
-keep class okhttp3.Interceptor$Chain { *** proceed(...); *** request(); }
-keep class okhttp3.MediaType { *** parse(...); }
-keep class okhttp3.Protocol { *** HTTP_1_1; }
-keep class okhttp3.Request { *** body(); *** header(...); *** method(); *** url(); }
-keep class okhttp3.RequestBody { *** writeTo(...); }
-keep class okhttp3.Response
-keep class okhttp3.Response$Builder { <init>(); *** body(...); *** build(); *** code(...); *** header(...); *** message(...); *** protocol(...); *** request(...); }
-keep class okhttp3.ResponseBody { *** create(...); }
-keep class okio.Buffer { <init>(); *** readUtf8(); }
-keep class okio.BufferedSink

# ---- Orpheon extensions ----

# Extension scripts call the members of the engine's host object, and of the objects it returns, by
# name.
-keep class com.music.spotui.orpheon.OrpheonEngine$* { public *; }

# Rhino loads these parts of its runtime by class name and starts them through reflection. Script
# errors contain the names of its classes, a script's stack trace is read from the frames of
# interpretLoop, and the code that JavaAdapter generates calls its methods.
-keep,allowshrinking,allowoptimization class org.mozilla.javascript.**
-keep class org.mozilla.javascript.Context
-keep class org.mozilla.javascript.ContextFactory
-keep class org.mozilla.javascript.Function
-keep class org.mozilla.javascript.ScriptableObject { *** getExternalArrayLength(); }
-keep class org.mozilla.javascript.Interpreter { <init>(); *** interpretLoop(...); }
-keep class org.mozilla.javascript.jdk18.VMBridge_jdk18 { <init>(); }
-keep class org.mozilla.javascript.regexp.RegExpImpl { <init>(); }
-keep class org.mozilla.javascript.JavaAdapter { *; }
-keep class org.mozilla.javascript.regexp.NativeRegExp,org.mozilla.javascript.typedarrays.Native*,org.mozilla.javascript.ImporterTopLevel,org.mozilla.javascript.NativeContinuation,org.mozilla.javascript.NativeJavaTopPackage {
    <init>(...);
    static void init(...);
}

# ---- App classes ----

# SongPlayer.consumePlayOrigin tells a listener's choice from an automatic start by the class and
# method names in the call stack.
-keep class com.music.spotui.connect.ConnectPlayerBridge** { *; }
-keep class com.music.spotui.stream.ProtectedSpotify** { *; }
-keep class com.music.spotui.stream.StandbyDirect** { *; }
-keep class com.music.spotui.stream.Controls { *; }
-keep class com.music.spotui.stream.Tune { *; }
-keep class com.music.spotui.ui.notification.PlaybackService { *; }
-keep class com.music.spotui.ui.notification.PlaybackService$LibraryCallback { *; }

# ImageDiskCache.kt: the image loader creates this module from the name in the manifest.
-keep class com.music.spotui.ui.ImageLoaderModule { <init>(); }

# Saved instance state stores the class name of these library values, and an update may restore the
# state that an older version saved.
-keepnames class * implements android.os.Parcelable

# Log lines and the diagnostics page show the class name of an exception.
-keepnames class * extends java.lang.Throwable

# ---- Classes that Android does not have ----

# jsoup and Rhino use these packages only when they are present.
-dontwarn com.google.re2j.**
-dontwarn java.beans.**
-dontwarn javax.script.**
