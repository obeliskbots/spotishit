# Notice

Spotishit is an open-source music player framework for Android. It provides a user interface, a local playback engine, an audio processing pipeline, library and settings management, and a host for independently developed plugins.

## What Spotishit is not

- Spotishit is not affiliated with, endorsed by, sponsored by, or approved by Spotify AB or any other music service, rights holder, or platform. All product names, trademarks, and registered trademarks are the property of their respective owners and are used only to identify the services a user chooses to connect.
- Spotishit does not host, sell, or distribute music, audio, artwork, lyrics, or other copyrighted content. It does not bundle software from any music service.
- Spotishit does not provide user accounts or subscriptions. Users sign in to services with their own credentials and are bound by those services' terms.

## Plugins

Content sources are supplied by plugins. Plugins are separate software, developed and distributed by their own authors in their own repositories, under their own licenses and terms. The Spotishit project does not control, review, or take responsibility for third-party plugins or the services they connect to.

By default a plugin runs as a separate Android application inside the operating system's application sandbox and can reach Spotishit only through a defined, documented interface. A plugin can be granted broader access only after the user explicitly enables it. Users decide which plugins to install and are responsible for using them in accordance with applicable law and the terms of any service they connect.

## User responsibility

Spotishit is a tool. Users are responsible for ensuring that their use of it, and of any plugin or service they connect to it, complies with the laws of their jurisdiction and with the terms of the services they use.

## Licenses

Spotishit is distributed under the GNU Affero General Public License version 3 (see `LICENSE` in the project root). Third-party components and their licenses are listed in `licenses/`. The Montserrat typeface is licensed under the SIL Open Font License 1.1.

## Upstream works

Parts of Spotishit are derived from the following projects. Their authors retain the copyright in their contributions, and those parts remain available under the original license terms as well as the terms above.

- spotui (https://github.com/Spotui/Spotui), GPL-3.0: the application base, including the `:app`, `:spotify` and `:innertube` modules.
- Metrolist, GPL-3.0: the YouTube Music client code under the `com.metrolist` packages, as included in spotui.
- Projects credited by spotui: Meld (Spotify metadata and YouTube streaming layer), Neptune (the original Jetpack Compose music player), SpotiFLAC (lossless resolving) and SimpMusic (crossfade and audio filter processing).
- Spicy Lyrics by Spikerko (https://github.com/Spikerko/spicy-lyrics), AGPL-3.0: the lyrics renderer ported for Android (see `licenses/UPSTREAM.txt`).
- KittenTTS 2 Pico by KittenML, Apache-2.0, and ONNX Runtime by Microsoft and contributors, MIT: optional on-device DJ speech when bundled.
- Subwave by Perminder Klair and contributors, MIT: reference for track compatibility ranking and prompt-based playlists.
- Orpheon (https://github.com/kota-zo/Orpheon), GPL-3.0: extension sample ports and declarative look/block concepts (`com.music.spotui.plugin.orpheon.lrclib`, `com.music.spotui.plugin.orpheon.sunsetlook`, `com.music.spotui.plugin.orpheon.blocks`).

## No warranty

Spotishit is provided "as is", without warranty of any kind, express or implied, as set out in the license.

## Contact

Rights holders with a concern about this project can open an issue in the project repository.
