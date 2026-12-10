# Contributing to Spotishit

Thank you for helping improve Spotishit. This guide explains how the project is organised and what
a contribution needs before it can be merged.

## Ways to contribute

- **Report a bug.** Open an issue with the *Bug report* form. Include the app version (Settings →
  About), the phone or TV model, the Android version and the steps that reproduce the problem.
- **Suggest a feature.** Open an issue with the *Feature request* form and describe the problem it
  solves.
- **Translate.** Interface strings live in `android/app/src/main/assets/lang/<tag>.json`, keyed by
  the English text. Correct or complete a language file and open a pull request.
- **Write an extension.** Extensions are developed in their own repositories. Start with
  [docs/plugins/ARCHITECTURE.md](docs/plugins/ARCHITECTURE.md).
- **Change the code.** Read the rest of this guide first.

Security problems are not reported in public issues. See [SECURITY.md](SECURITY.md).

## Development setup

1. Install JDK 21 and the Android SDK (`platforms;android-36`, `build-tools;36.0.0`).
2. Clone the repository and open the `android/` folder in Android Studio, or work from the command
   line.
3. Run the unit tests before you change anything, so you know the baseline:

   ```bash
   cd android
   ./gradlew testLocalFull
   ```

## Project layout

| Path | Contents |
| --- | --- |
| `android/app/src/main/java/com/music/spotui` | The application. Package names stay under `com.music.spotui`. |
| `android/app/src/main/java/com/music/spotui/stream` | Playback, sound, settings pages and the Direct playback classes. |
| `android/app/src/main/java/com/music/spotui/ui` | Compose screens, including `ui/tv` for the TV flavor. |
| `android/app/src/main/java/com/music/spotui/orpheon` | The Orpheon extension runtime. |
| `android/app/src/main/java/com/music/spotui/tvsync` | Phone and TV pairing, sync and casting. |
| `modules/plugin-host` | Plugin discovery, trust, binding and dispatch. |
| `docs/plugins` | The plugin contract and its changelog. |

## Pull requests

- Keep each pull request to one change. Large changes are easier to review as a series.
- Describe what changed and why, and how you tested it. Screenshots help for any visual change.
- Run `./gradlew testLocalFull` and, for TV changes, `./gradlew :app:testTvDebugUnitTest`. CI runs
  both together with release lint.
- Add or update unit tests for logic changes.
- Do not change the application ID (`com.music.spotishit`), the code namespace (`com.music.spotui`)
  or the plugin API without discussing it in an issue first. Installed users and published
  extensions depend on them.
- Classes, members and packages that are looked up by name at runtime must keep their names. If you
  add such a lookup, run `android/tools/r8/reflection_audit.py` against a release build (see
  [docs/r8-reflection-audit.md](docs/r8-reflection-audit.md)) and add a keep rule when needed.

## Code style

- Kotlin and Java follow the conventions already used in the file you are editing.
- Every new source file starts with the standard header in
  [docs/legal/SOURCE-HEADER.txt](docs/legal/SOURCE-HEADER.txt), using the file's comment syntax.
- Public classes and plugin API types get a short doc comment that states their purpose.
- Comments are written for a careful outside reader: complete sentences, neutral and factual,
  describing what the code does and why.
- Describe interactions with other services by their observable behaviour, for example "requests
  track metadata from the configured provider". Do not speculate about other services.
- New interface text is written in plain English. Add the English key to each language file under
  `assets/lang/` when you can; untranslated strings fall back to English.

## Licensing of contributions

Spotishit is licensed under the [GNU Affero General Public License version 3](LICENSE). By opening a
pull request you agree that your contribution is licensed under the same terms, and you confirm
that you have the right to submit it.

Do not copy code from projects whose licence is incompatible with the AGPL-3.0. When you adapt code
from a compatible project, keep its copyright notice, name it in your pull request and add it to
[NOTICE.md](NOTICE.md) and, if it has its own licence text, to [`licenses/`](licenses).

## Conduct

Everyone taking part in the project is expected to follow the
[Code of Conduct](CODE_OF_CONDUCT.md).
