#!/usr/bin/env bash
# Empty, code-free Android activity for testing the handoff to the game on CI.
set -euo pipefail
cd "$(mktemp -d)"
cat > AndroidManifest.xml <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.moonactive.jellybusters">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35" />
  <application android:label="Startup test target" android:hasCode="false">
    <activity android:name="android.app.Activity" android:exported="true">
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
"$build_tools/zipalign" -f 4 fixture.apk aligned.apk
"$build_tools/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android aligned.apk
adb install aligned.apk
