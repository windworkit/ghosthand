#!/usr/bin/env bash
# Install the synthetic Jelly board on the CI emulator.
set -euo pipefail
fixture_source="$(pwd)/tools/fixtures/GameActivity.java"
cd "$(mktemp -d)"
cat > AndroidManifest.xml <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.moonactive.jellybusters">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35" />
  <application android:label="Startup test target">
    <activity android:name=".GameActivity" android:exported="true">
      <intent-filter>
        <action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/>
      </intent-filter>
    </activity>
  </application>
</manifest>
XML
build_tools=$(find "$ANDROID_HOME/build-tools" -name aapt -type f | sort -V | tail -1 | xargs dirname)
"$build_tools/aapt" package -f -M AndroidManifest.xml -I "$ANDROID_HOME/platforms/android-35/android.jar" -F fixture.apk
mkdir classes dex
android_jar="$ANDROID_HOME/platforms/android-35/android.jar"
javac --release 8 -cp "$android_jar" -d classes "$fixture_source"
"$build_tools/d8" --min-api 26 --lib "$android_jar" --output dex classes/com/moonactive/jellybusters/*.class
(cd dex && zip -q ../fixture.apk classes.dex)
"$build_tools/zipalign" -f 4 fixture.apk aligned.apk
"$build_tools/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android aligned.apk
adb install aligned.apk
