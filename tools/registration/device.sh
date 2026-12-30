#!/usr/bin/env bash
set -euo pipefail
trap 'echo "::error title=Device::Android test failed on line $LINENO"' ERR
sdk=$ANDROID_HOME
avd=registration35
# Instrument only the ephemeral runner. The system image, app and test trust
# store are disposable. No account or VPN service is involved.
export ANDROID_AVD_HOME="$RUNNER_TEMP/registration-avds"
mkdir -p "$ANDROID_AVD_HOME"
avdmanager create avd -f -n "$avd" -k 'system-images;android-35;google_apis;x86_64' --device pixel_6 <<<no
config="$ANDROID_AVD_HOME/$avd.avd/config.ini"
sed -i '/^disk.dataPartition.size/d' "$config"
echo 'disk.dataPartition.size=2048M' >> "$config"
echo "::notice title=Device::Available disk MiB $(df -Pm "$RUNNER_TEMP" | tail -1 | awk '{print $4}')"
"$sdk/emulator/emulator" -accel-check
"$sdk/emulator/emulator" -avd "$avd" -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -camera-back none -camera-front none -memory 2048 -cores 2 -partition-size 2048 >"$RUNNER_TEMP/emulator.log" 2>&1 &
pid=$!
trap 'adb emu kill >/dev/null 2>&1 || true' EXIT
for i in {1..120}; do
    if ! kill -0 "$pid"; then
        tail -12 "$RUNNER_TEMP/emulator.log" | cut -c1-260 | while IFS= read -r line; do
            echo "::error title=Emulator::$line"
        done
        echo "::error::Emulator startup failed"
        exit 1
    fi
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 3
done
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
adb shell input keyevent 82
adb install -t android/app/build/outputs/apk/debug/app-debug.apk
adb install -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
result="$RUNNER_TEMP/instrument.txt"
timeout 200 adb shell am instrument -w com.niefigger.wptoolkit.test/androidx.test.runner.AndroidJUnitRunner >"$result"
# Never upload logcat, request payloads, test keys or raw exception messages.
adb logcat -d -v raw 'WG157:I' '*:S' | tr -d '\r' >"$RUNNER_TEMP/wg157.txt"
python3 tools/registration/summarize.py
grep -Eq 'OK \([1-9][0-9]* tests\)' "$result"
