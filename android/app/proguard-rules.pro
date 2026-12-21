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
# Extensions link against the plugin API by symbol. The plugin host's own classes are called
# only from app code, so R8 keeps what that code uses.
-keep class com.music.spotui.plugin.api.** { *; }
# Sandboxed extensions run their code in a separate process whose Kotlin standard library is
# this APK's (ExtensionSlotService.ApiParentClassLoader resolves every kotlin.* class from the
# host), so the standard library must survive shrinking intact: an extension dex links against it
# by symbol and cannot fall back to its own copy. kotlinx.* is not shared with extensions; each
# bundle carries its own coroutines. Kotlin metadata annotations are not read at run time (no
# kotlin-reflect), so kotlin.Metadata is left out and R8 drops those annotations.
-keep class !kotlin.Metadata,kotlin.** { *; }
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
# Rhino loads part of its runtime by class name: VMBridge picks jdk18.VMBridge_jdk18, Context loads
# regexp.RegExpImpl, and ScriptRuntime creates the typed arrays, ImporterTopLevel, JavaAdapter and
# NativeContinuation through LazilyLoadedCtor, which calls each class's static init method by
# reflection. With only the classes above kept, R8 removed VMBridge_jdk18 and Context.enter() failed
# with "Failed to create VMBridge instance", so every Orpheon extension had no hooks. The whole
# interpreted runtime is kept; the bytecode compiler, E4X, CommonJS and the debugger, which the
# engine never uses (it runs at optimization level -1 without E4X), are left to R8. So are the
# parser's syntax tree (ast), number formatting (dtoa, v8dtoa), the JSON parser and serialization:
# Rhino reaches them only by direct calls, never by class or member name, so R8 keeps what those
# calls use. Every class Rhino names in a string is in the main package or in regexp, typedarrays
# or jdk18, which stay whole.
-keep class !org.mozilla.javascript.optimizer.**,!org.mozilla.javascript.xml.**,!org.mozilla.javascript.xmlimpl.**,!org.mozilla.javascript.commonjs.**,!org.mozilla.javascript.tools.**,!org.mozilla.javascript.ast.**,!org.mozilla.javascript.dtoa.**,!org.mozilla.javascript.v8dtoa.**,!org.mozilla.javascript.json.**,!org.mozilla.javascript.serialize.**,org.mozilla.javascript.** { *; }

# Direct playback boundary: keep every app class, reflective target and library surface that the
# Direct classes in com.music.spotui.stream look up by name at runtime.
# The screens, settings pages, tag readers and rule classes listed with "!" below are reached only by
# direct calls (no class-name string, no Direct boundary entry, no plugin reference), so R8 may
# shrink their members; every other class in the package is kept whole. Before a lookup by member
# name on one of these classes is added, remove the class from the list: the reflection audit sees
# only lookups that name both the class and the member.
-keep class !com.music.spotui.stream.AudioLyricsTags,!com.music.spotui.stream.AudioLyricsTags$*,!com.music.spotui.stream.AudioTagReader,!com.music.spotui.stream.AudioTagReader$*,!com.music.spotui.stream.LyricsEmbed,!com.music.spotui.stream.LyricsEmbed$*,!com.music.spotui.stream.FrameworkTasks,!com.music.spotui.stream.FrameworkTasks$*,!com.music.spotui.stream.PlaybackArtworkStore,!com.music.spotui.stream.PlaybackArtworkStore$*,!com.music.spotui.stream.PlaybackOfflineSearch,!com.music.spotui.stream.PlaybackOfflineSearch$*,!com.music.spotui.stream.PlaybackOfflineSignal,!com.music.spotui.stream.PlaybackOfflineSignal$*,!com.music.spotui.stream.TvSyncStreamBridge,!com.music.spotui.stream.TvSyncStreamBridge$*,!com.music.spotui.stream.DownloadRows,!com.music.spotui.stream.DownloadRows$*,!com.music.spotui.stream.PlaybackArtistsData,!com.music.spotui.stream.PlaybackArtistsData$*,!com.music.spotui.stream.PlaybackArtists,!com.music.spotui.stream.PlaybackArtists$*,!com.music.spotui.stream.QueueActions,!com.music.spotui.stream.QueueActions$*,!com.music.spotui.stream.PlayerContextLink,!com.music.spotui.stream.PlayerContextLink$*,!com.music.spotui.stream.AppIcons,!com.music.spotui.stream.AppIcons$*,!com.music.spotui.stream.AppLinks,!com.music.spotui.stream.AppLinks$*,!com.music.spotui.stream.ArtistUi,!com.music.spotui.stream.ArtistUi$*,!com.music.spotui.stream.AutoBackup,!com.music.spotui.stream.AutoBackup$*,!com.music.spotui.stream.CacheSettingsUi,!com.music.spotui.stream.CacheSettingsUi$*,!com.music.spotui.stream.FlowRow,!com.music.spotui.stream.FlowRow$*,!com.music.spotui.stream.HomeGlow,!com.music.spotui.stream.HomeGlow$*,!com.music.spotui.stream.HomeLayout,!com.music.spotui.stream.HomeLayout$*,!com.music.spotui.stream.KaraokeRow,!com.music.spotui.stream.KaraokeRow$*,!com.music.spotui.stream.KeptDownloadsSettings,!com.music.spotui.stream.KeptDownloadsSettings$*,!com.music.spotui.stream.LinkPolicy,!com.music.spotui.stream.LinkPolicy$*,!com.music.spotui.stream.LyricsMoreSources,!com.music.spotui.stream.LyricsMoreSources$*,!com.music.spotui.stream.NewReleaseSettings,!com.music.spotui.stream.NewReleaseSettings$*,!com.music.spotui.stream.NowArtwork,!com.music.spotui.stream.NowArtwork$*,!com.music.spotui.stream.NowLayout,!com.music.spotui.stream.NowLayout$*,!com.music.spotui.stream.PlaybackPlaylistBar,!com.music.spotui.stream.PlaybackPlaylistBar$*,!com.music.spotui.stream.PlaybackPlaylistTop,!com.music.spotui.stream.PlaybackPlaylistTop$*,!com.music.spotui.stream.PlaybackPlaylistUi,!com.music.spotui.stream.PlaybackPlaylistUi$*,!com.music.spotui.stream.PlaybackQueueUi,!com.music.spotui.stream.PlaybackQueueUi$*,!com.music.spotui.stream.PlaybackSetupUi,!com.music.spotui.stream.PlaybackSetupUi$*,!com.music.spotui.stream.PlayerMotion,!com.music.spotui.stream.PlayerMotion$*,!com.music.spotui.stream.PodcastSettings,!com.music.spotui.stream.PodcastSettings$*,!com.music.spotui.stream.ScrobbleSettings,!com.music.spotui.stream.ScrobbleSettings$*,!com.music.spotui.stream.SeekSkin,!com.music.spotui.stream.SeekSkin$*,!com.music.spotui.stream.SeekStudio,!com.music.spotui.stream.SeekStudio$*,!com.music.spotui.stream.SettingsGlyphs,!com.music.spotui.stream.SettingsGlyphs$*,!com.music.spotui.stream.SettingsKit,!com.music.spotui.stream.SettingsKit$*,!com.music.spotui.stream.SettingsMark,!com.music.spotui.stream.SettingsMark$*,!com.music.spotui.stream.SleepTimer,!com.music.spotui.stream.SleepTimer$*,!com.music.spotui.stream.SoundIcons,!com.music.spotui.stream.SoundIcons$*,!com.music.spotui.stream.SoundSettings,!com.music.spotui.stream.SoundSettings$*,!com.music.spotui.stream.SourceOrganizer,!com.music.spotui.stream.SourceOrganizer$*,!com.music.spotui.stream.SpeedCard,!com.music.spotui.stream.SpeedCard$*,!com.music.spotui.stream.ThemeStore,!com.music.spotui.stream.ThemeStore$*,!com.music.spotui.stream.TuneUi,!com.music.spotui.stream.TuneUi$*,!com.music.spotui.stream.DownloadRecognitionRules,!com.music.spotui.stream.DownloadRecognitionRules$*,!com.music.spotui.stream.DownloadRules,!com.music.spotui.stream.DownloadRules$*,!com.music.spotui.stream.RepairRules,!com.music.spotui.stream.RepairRules$*,com.music.spotui.stream.** { *; }
-keep class com.music.spotui.audio.PlayerVolume { *; }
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
# App classes that other app code reaches by member name (PlaybackReflect, DjReflect, Refl
# and plain getMethod lookups). R8 inlines and removes members that only those lookups use,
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
# di/: SongPlayer, SpotifyWebPlayer and CurrentSongState are kept whole above and below. The
# web engine plugin links against ForeignAutoplayClock and ForeignAutoplayVerdict by symbol;
# ProtectedSpotify reads NativeHandoffGuard results by getter name; Java code reads
# SpotifyPlaybackContext from CurrentSongState by name and matches its toString() text. The rest of
# di/ is reached only by direct calls, so R8 may shrink it.
-keep class com.music.spotui.di.ForeignAutoplay** { *; }
-keep class com.music.spotui.di.NativeHandoffGuard** { *; }
-keep class com.music.spotui.di.SpotifyPlaybackContext** { *; }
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

# Media3 and WebKit classes whose members the Direct classes, the Canvas video player
# (ResourceMedia), PlaybackSourceLabel and PlaybackButtons read by name on runtime objects. A
# 2026-12-11 trial without these rules removed some of those members (for example
# ExoPlayer.getAudioFormat and the DefaultLoadControl.Builder setters) and saved only 180 KB.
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
# SpicyNotification keeps the media notification during a player swap by reading these
# session service fields and methods by name.
-keep class androidx.media3.session.MediaSessionService { *; }
-keep class androidx.media3.session.MediaNotificationManager** { *; }
-keep class androidx.media3.session.MediaNotification { *; }
-keep class androidx.media3.session.MediaSession { public *; }
-keep class androidx.webkit.Profile { *; }
-keep class androidx.webkit.ProfileStore { *; }
-keep class androidx.webkit.WebViewCompat { *; }
-keep class androidx.webkit.WebViewFeature { *; }

# Reflection targets used by Controls, Play, Dj, and LibraryHooks.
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
# Further Compose entry points that LookUi and the library hooks call by name. Without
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
# SeekStyle reads SliderState.isDragging for imported seek bar skins.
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
# The search overlay reads destination routes and registers Back callbacks.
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
# DjReflect and PlaybackReflect call collect, getValue and setValue on flows by name.
-keepclassmembers interface kotlinx.coroutines.flow.Flow { *** collect(...); }
-keepclassmembers interface kotlinx.coroutines.flow.StateFlow { *** getValue(); }
-keepclassmembers interface kotlinx.coroutines.flow.MutableStateFlow { *** getValue(); *** setValue(...); }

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

# The image loader creates this module by name from its manifest meta-data entry
# (ImageDiskCache.kt), so its class name and no-argument constructor must stay.
-keep class com.music.spotui.ui.ImageLoaderModule { <init>(); }
