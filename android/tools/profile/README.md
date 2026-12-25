# Baseline profile

`app/src/main/baseline-prof.txt` names the code that Android compiles when the app is installed. Code that is not named runs interpreted at first, which is slower and uses more battery.

Record a new profile when screens were added or changed a lot.

1. Build and install the release-identical phone test APK without its `.dm`, so nothing is compiled yet:

   ```
   cd android
   ./gradlew.bat :app:phoneTest --offline
   adb install -r ../out-share/spotishit-phone-test-arm64.apk
   ```

2. Open the app once and wait 15 seconds, close it, and empty its profile. This needs a phone with root access:

   ```
   adb shell am force-stop com.music.spotishit
   adb shell su -c "truncate -s 0 /data/misc/profiles/cur/0/com.music.spotishit/primary.prof"
   ```

3. Open the app and use it for some minutes: Home, a playlist, an album, an artist, Library, Liked Songs, search, previews, Now Playing with its sheets, lyrics, settings, Customize, playback with the screen off.

4. Make the app write its profile, and turn it into text:

   ```
   adb shell su -c "kill -USR1 $(adb shell pidof -s com.music.spotishit)"
   adb shell su -c "/apex/com.android.art/bin/profman --dump-classes-and-methods --profile-file=/data/misc/profiles/cur/0/com.music.spotishit/primary.prof --apk=$(adb shell pm path com.music.spotishit | cut -d: -f2) --dex-location=base.apk" > recording.txt
   ```

5. Update the rules. The mapping file must be the one of the build that was recorded. Recorded methods are added, and the classes are replaced by the ones that the recorded start loaded:

   ```
   python tools/profile/update_profile.py recording.txt ../out-share/spotishit-phone-test-arm64-mapping.txt.gz
   ```

## What the profile still lacks

Names in the source change, and a rule for a name that is gone does nothing. A recording of the methods that Android compiles while the app runs shows what is missing. It also works on phones whose Android writes no profile.

1. Install the phone test APK with its `.dm` (`python scripts/dex_metadata.py <apk> --install <serial>`), so that everything the profile names is compiled.

2. Record while the app is opened and used, and keep the lines of the app's own process:

   ```
   adb shell su -c "atrace --async_start -b 40960 -a com.music.spotishit dalvik"
   adb shell su -c "atrace --async_stop" > trace.txt
   grep "|$(adb shell pidof -s com.music.spotishit)|JIT compiling" trace.txt > recording.txt
   ```

3. Update the rules as in step 5 above. The recorded methods are added, and the classes stay as they are.
