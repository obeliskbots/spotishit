# Spotishit R8 shrinking and keep rules.
# Code is shrunk and optimized while keeping class and member names intact so open-source
# stack traces remain readable and dynamic reflection targets stay stable.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# JNI native methods and custom native bridges.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class com.music.spotui.lyrics.BackgroundMemory { *; }
-keep class com.music.spotui.lyrics.MemoryProbe { *; }
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class ai.onnxruntime.** { *; }

# WebView JavaScript interfaces.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Plugin contracts, sandboxed extension slots, Orpheon JS runtime, and Firefox plugin shims.
-keep class com.music.spotui.plugin.** { *; }
# Sandboxed extensions run their code in a separate process whose Kotlin runtime is this APK's,
# so the standard library and the coroutines runtime must survive shrinking intact: an extension
# dex links against them by symbol and cannot fall back to its own copy.
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class com.music.spotui.extensions.ExtensionSlot* { *; }
-keep class com.music.spotui.orpheon.** { *; }
-keep class com.music.spotui.webengine.** { *; }
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.javascript.Context** { *; }
-keep class org.mozilla.javascript.Scriptable** { *; }
-keep class org.mozilla.javascript.Function** { *; }
-keep class org.mozilla.javascript.BaseFunction** { *; }
-keep class org.mozilla.javascript.Native** { *; }
-keep class org.mozilla.javascript.Undefined { *; }
-keep class org.mozilla.javascript.RhinoException** { *; }

# Direct playback boundary: keep every app class, reflective target and library surface that the
# Direct classes in com.music.spotui.stream look up by name at runtime.
-keep class com.music.spotui.stream.** { *; }
-keep class com.music.spotui.desk.DeskVolume { *; }
-keep class com.music.spotui.lyrics.ResourceWeb { *; }
-keep class com.music.spotui.lyrics.SpicyData { *; }
-keep class com.music.spotui.recording.nb.NbDownload { *; }
-keep class com.music.spotui.di.SongPlayer** { *; }
-keep class com.music.spotui.di.CurrentSongState** { *; }
# Track rows and download records are read reflectively by the playback and download paths.
-keep class com.music.spotui.data.entity.** { *; }
-keep class com.music.spotui.data.preferences.DownloadIndex** { *; }
# Recent search items, download records and cache helpers are read by name from the search
# overlay, the download paths and the playback cache. R8 otherwise inlines and drops their
# Kotlin getters, and those lookups return nothing (blank recent rows were the visible result).
-keep class com.music.spotui.data.preferences.** { *; }
-keep class com.music.spotui.ui.viewmodel.** { *; }
-keep class com.metrolist.spotify.models.** { *; }
# App classes that other app code reaches by member name (PlaybackReflect, DeskKit, DjReflect,
# Refl and plain getMethod lookups). R8 inlines and removes members that only those lookups use,
# so without these keeps the lookups fail at run time. A 2026-12-08 audit of the release dex found
# the offline Home and Library snapshot loader, smart shuffle, the Like action, the crossfade
# filter, shuffle adoption after queue edits, the Direct handoff guard and the search artist sheet
# affected. Re-run the audit after adding a reflective lookup (see docs/r8-reflection-audit.md).
-keep class com.music.spotui.MyApplication { *; }
-keep class com.music.spotui.data.api.Api { *; }
-keep class com.music.spotui.data.api.Api$** { *; }
-keep class com.music.spotui.data.api.Response** { *; }
-keep class com.music.spotui.data.api.SpotifySync** { *; }
-keep class com.music.spotui.data.api.ProfileCache** { *; }
-keep class com.music.spotui.data.cache.FeedSnapshotCache { *; }
-keep class com.music.spotui.audio.CrossfadeFilterAudioProcessor** { *; }
-keep class com.music.spotui.cache.DeferredStreamDataSource** { *; }
-keep class com.music.spotui.connect.ConnectSheet** { *; }
-keep class com.music.spotui.connect.ConnectState** { *; }
-keep class com.music.spotui.connect.auth.SpotifyToken** { *; }
-keep class com.music.spotui.desk.** { *; }
-keep class com.music.spotui.di.** { *; }
-keep class com.music.spotui.dj.** { *; }
-keep class com.music.spotui.lyrics.Spicy** { *; }
-keep class com.music.spotui.play.** { *; }
-keep class com.music.spotui.tvsync.TvCast** { *; }
-keep class com.music.spotui.tvsync.TvLanHttp** { *; }
-keep class com.music.spotui.ui.notification.PlaybackService** { *; }
-keep class com.music.spotui.ui.onboarding.OnboardingState** { *; }
-keep class com.music.spotui.ui.screens.CanvasPreload** { *; }
-keep class com.music.spotui.ui.screens.HomeGlowFrame** { *; }
-keep class com.music.spotui.ui.screens.LibraryCollectionKt { *; }
-keep class com.music.spotui.ui.screens.LibraryScreeenKt { *; }
-keep class com.music.spotui.ui.screens.LikedSongsScreenKt { *; }
-keep class com.music.spotui.ui.screens.SearchScreenKt { *; }

-keep class com.music.spotui.di.SpotifyWebPlayer** { *; }
-keep class com.music.spotui.play.PlayingBars** { *; }
-keep class com.music.spotui.play.SearchApi** { *; }
-keep class com.music.spotui.data.api.SpotifyTokenProvider** { *; }
-keep class com.music.spotui.data.api.SpotifySession** { *; }
-keep class com.music.spotui.data.preferences.SettingsPrefKt { *; }
-keep class com.music.spotui.audio.BiquadFilter** { *; }
-keep class com.metrolist.spotify.Spotify** { *; }

# Media3 and WebKit classes referenced by the frozen Direct dex and PlaybackButtons reflection.
-keep class androidx.media3.common.AudioAttributes** { *; }
-keep class androidx.media3.common.C { *; }
-keep class androidx.media3.common.Format { *; }
-keep class androidx.media3.common.MediaItem** { *; }
-keep class androidx.media3.common.MediaMetadata** { *; }
-keep class androidx.media3.common.PlaybackException { *; }
-keep class androidx.media3.common.PlaybackParameters { *; }
-keep class androidx.media3.common.Player** { *; }
-keep class androidx.media3.datasource.DefaultHttpDataSource** { *; }
-keep class androidx.media3.datasource.HttpDataSource** { *; }
-keep class androidx.media3.datasource.cache.CacheDataSource** { *; }
-keep class androidx.media3.decoder.CryptoInfo { *; }
-keep class androidx.media3.exoplayer.DecoderCounters { *; }
-keep class androidx.media3.exoplayer.DecoderReuseEvaluation { *; }
-keep class androidx.media3.exoplayer.DefaultLoadControl** { *; }
-keep class androidx.media3.exoplayer.DefaultRenderersFactory { *; }
-keep class androidx.media3.exoplayer.ExoPlayer** { *; }
-keep class androidx.media3.exoplayer.LoadControl { *; }
-keep class androidx.media3.exoplayer.audio.AudioSink** { *; }
-keep class androidx.media3.exoplayer.drm.** { *; }
-keep class androidx.media3.exoplayer.mediacodec.MediaCodecAdapter** { *; }
-keep class androidx.media3.exoplayer.mediacodec.MediaCodecInfo { *; }
-keep class androidx.media3.exoplayer.mediacodec.MediaCodecSelector { *; }
-keep class androidx.media3.exoplayer.source.DefaultMediaSourceFactory { *; }
-keep class androidx.media3.exoplayer.source.LoadEventInfo { *; }
-keep class androidx.media3.exoplayer.source.MediaLoadData { *; }
-keep class androidx.media3.exoplayer.source.MediaSource { *; }
-keep class androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy { *; }
-keep class androidx.media3.extractor.DefaultExtractorsFactory { *; }
-keep class androidx.media3.extractor.Extractor { *; }
-keep class androidx.media3.extractor.ExtractorOutput { *; }
-keep class androidx.media3.extractor.TrackOutput** { *; }
-keep class androidx.media3.session.SessionCommand { *; }
-keep class androidx.media3.session.CommandButton** { *; }
-keep class androidx.webkit.Profile { *; }
-keep class androidx.webkit.ProfileStore { *; }
-keep class androidx.webkit.WebViewCompat { *; }
-keep class androidx.webkit.WebViewFeature { *; }

# Reflection targets used by Desk, Controls, Play, Dj, and LibraryHooks.
-keep class com.music.spotui.ui.navigation.MainBottomNavigationKt { *; }
-keep class com.music.spotui.ui.navigation.Routes** { *; }
-keep class com.music.spotui.ui.theme.ColorKt { *; }
-keep class com.music.spotui.ui.theme.ThemeKt { *; }
-keep class com.music.spotui.ui.theme.TypeKt { *; }
-keep class androidx.compose.animation.core.AnimateAsStateKt { *; }
-keep class androidx.compose.animation.core.AnimationSpec { *; }
-keep class androidx.compose.foundation.BackgroundKt { *; }
-keep class androidx.compose.foundation.ClickableKt { *; }
-keep class androidx.compose.foundation.HoverableKt { *; }
-keep class androidx.compose.foundation.interaction.HoverInteractionKt { *; }
-keep class androidx.compose.foundation.layout.Arrangement** { *; }
-keep class androidx.compose.foundation.layout.BoxKt { *; }
-keep class androidx.compose.foundation.layout.BoxScopeInstance { *; }
-keep class androidx.compose.foundation.layout.PaddingKt { *; }
-keep class androidx.compose.foundation.layout.RowKt { *; }
-keep class androidx.compose.foundation.layout.RowScope { *; }
-keep class androidx.compose.foundation.layout.SizeKt { *; }
-keep class androidx.compose.foundation.lazy.LazyListScope { *; }
-keep class androidx.compose.foundation.shape.RoundedCornerShapeKt { *; }
-keep class androidx.compose.foundation.text.TextAutoSize { *; }
# TextFit reaches the auto-size factories and BasicText by name.
-keep class androidx.compose.foundation.text.TextAutoSize$Companion { *; }
-keep class androidx.compose.foundation.text.BasicTextKt { *; }
-keep class androidx.compose.material3.TextKt { *; }
-keep class androidx.compose.runtime.Composer { *; }
-keep class androidx.compose.runtime.CompositionLocal { *; }
-keep class androidx.compose.runtime.SnapshotMutationPolicy { *; }
-keep class androidx.compose.runtime.SnapshotStateKt { *; }
-keep class androidx.compose.ui.Alignment** { *; }
-keep class androidx.compose.ui.ComposedModifierKt { *; }
-keep class androidx.compose.ui.Modifier { *; }
-keep class androidx.compose.ui.draw.ClipKt { *; }
-keep class androidx.compose.ui.draw.DrawModifierKt { *; }
-keep class androidx.compose.ui.graphics.AndroidCanvas_androidKt { *; }
-keep class androidx.compose.ui.graphics.Brush** { *; }
-keep class androidx.compose.ui.graphics.Canvas { *; }
-keep class androidx.compose.ui.graphics.Color { *; }
-keep class androidx.compose.ui.graphics.ColorKt { *; }
-keep class androidx.compose.ui.graphics.RectangleShapeKt { *; }
-keep class androidx.compose.ui.graphics.Shape { *; }
-keep class androidx.compose.ui.graphics.SolidColor { *; }
-keep class androidx.compose.ui.graphics.drawscope.ContentDrawScope { *; }
-keep class androidx.compose.ui.graphics.drawscope.DrawScope { *; }
-keep class androidx.compose.ui.platform.ComposeView { *; }
-keep class androidx.compose.ui.text.TextStyle { *; }
-keep class androidx.compose.ui.text.font.FontFamily { *; }
-keep class androidx.compose.ui.text.font.FontStyle { *; }
-keep class androidx.compose.ui.text.font.FontWeight { *; }
-keep class androidx.compose.ui.text.style.TextAlign { *; }
-keep class androidx.compose.ui.text.style.TextDecoration { *; }
-keep class androidx.compose.ui.viewinterop.AndroidView_androidKt { *; }
# Further Compose entry points that Desk, LookUi and the library hooks call by name. Without
# these keeps R8 renames them and the lookups return null, which crashed the Library screen.
-keep class androidx.compose.animation.AnimationModifierKt { *; }
-keep class androidx.compose.animation.core.AnimationSpecKt { *; }
-keep class androidx.compose.animation.core.InfiniteTransitionKt { *; }
-keep class androidx.compose.foundation.BasicMarqueeKt { *; }
-keep class androidx.compose.foundation.BorderKt { *; }
-keep class androidx.compose.foundation.gestures.TapGestureDetectorKt { *; }
-keep class androidx.compose.foundation.interaction.InteractionSourceKt { *; }
-keep class androidx.compose.foundation.layout.ColumnKt { *; }
-keep class androidx.compose.foundation.layout.OffsetKt { *; }
-keep class androidx.compose.foundation.layout.RowScopeInstance { *; }
-keep class androidx.compose.foundation.layout.WindowInsetsPadding_androidKt { *; }
# SeekStyle reads SliderState.isDragging for imported seek bar skins; DeskRows calls ColumnScope.weight.
-keep class androidx.compose.material3.SliderState { *; }
-keep class androidx.compose.foundation.layout.ColumnScope** { *; }
-keep class androidx.compose.foundation.lazy.LazyDslKt { *; }
-keep class androidx.compose.foundation.lazy.LazyListItemInfo { *; }
-keep class androidx.compose.foundation.lazy.LazyListLayoutInfo { *; }
-keep class androidx.compose.foundation.lazy.LazyListState { *; }
-keep class androidx.compose.ui.AbsoluteAlignment { *; }
-keep class androidx.compose.ui.draw.RotateKt { *; }
-keep class androidx.compose.ui.focus.FocusChangedModifierKt { *; }
-keep class androidx.compose.ui.graphics.GraphicsLayerModifierKt { *; }
-keep class androidx.compose.ui.graphics.drawscope.DrawContext { *; }
-keep class androidx.compose.ui.input.pointer.SuspendingPointerInputFilterKt { *; }
-keep class androidx.lifecycle.ViewModelProvider { *; }
-keep class androidx.lifecycle.ViewModelStoreOwner { *; }
-keep class androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner { *; }
-keep class androidx.navigation.NavController** { *; }
# The search overlay and the desktop shell read destination routes and register Back callbacks.
-keep class androidx.navigation.NavDestination** { *; }
-keep class androidx.navigation.compose.ComposeNavigator** { *; }
-keep class androidx.activity.OnBackPressedDispatcher { *; }
-keep class androidx.activity.OnBackPressedCallback { *; }
-keep class androidx.media3.exoplayer.audio.AudioTrackAudioOutput { *; }
-keep class com.bumptech.glide.load.engine.DiskCacheStrategy { *; }
-keep class io.ktor.client.request.UtilsKt { *; }
-keep class io.ktor.http.HttpMessageBuilder { *; }
-keep class kotlin.coroutines.Continuation { *; }
-keep class kotlin.coroutines.EmptyCoroutineContext { *; }
-keep class kotlin.coroutines.intrinsics.IntrinsicsKt { *; }
-keep class kotlin.jvm.functions.Function* { *; }
-keep class kotlinx.coroutines.flow.FlowCollector { *; }

# Compile-only frozen Direct stubs and optional dependencies.
-dontwarn com.music.spotui.stream.DirectCdm**
-dontwarn com.music.spotui.stream.DirectDownload**
-dontwarn com.music.spotui.stream.DirectSave**
-dontwarn com.music.spotui.stream.Drmare**
-dontwarn com.music.spotui.stream.Mp4Cenc**
-dontwarn com.music.spotui.stream.PlaybackBrowserDownloads**
-dontwarn com.music.spotui.stream.Protected**
-dontwarn com.music.spotui.stream.StandbyDirect**
-dontwarn com.music.spotui.stream.StreamSession**
-dontwarn ai.onnxruntime.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.**
-dontwarn com.google.errorprone.**
-dontwarn org.codehaus.mojo.**
-dontwarn java.lang.invoke.**
-dontwarn org.brotli.**
-dontwarn io.ktor.**
-dontwarn org.schabi.newpipe.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn com.google.re2j.**
-dontwarn javax.script.**
