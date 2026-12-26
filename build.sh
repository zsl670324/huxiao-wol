set -ex
exec > >(tee /tmp/build.log) 2>&1
trap 'rc=$?; if [ $rc -ne 0 ] && [ -n "$GITHUB_WORKSPACE" ]; then tail -c 30000 /tmp/build.log > ci-log.txt; git config user.email ci@ci; git config user.name ci; git checkout -B ci-log; git add ci-log.txt; git commit -m "CI log" || true; git push -f origin ci-log || true; fi' EXIT
# v1.2 Compose build entry (local or GitHub Actions).
# Icons/logo PNGs travel as base64 tarball for text-only push; restore if absent.
APP=$(cd "$(dirname "$0")" && pwd)
cd "$APP"
if [ ! -f app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ] && [ -f app/src/main/res/icons.tar.gz.b64 ]; then
  base64 -d app/src/main/res/icons.tar.gz.b64 | tar -xzf - -C app/src/main/res
fi
SDK=${ANDROID_HOME:-$HOME/android-sdk}
export ANDROID_HOME=$SDK
echo "sdk.dir=$SDK" > local.properties
# compileSdk 36 platform (CI runner may only preinstall older)
if [ ! -f "$SDK/platforms/android-36/android.jar" ]; then
  yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --licenses > /dev/null || true
  "$SDK/cmdline-tools/latest/bin/sdkmanager" "platforms;android-36" "build-tools;36.0.0"
fi
# Gradle 8.14.3 (download if not on PATH / local cache)
GRADLE=""
if [ -x "$HOME/workspace/.build/gradle-8.14.3/bin/gradle" ]; then
  GRADLE="$HOME/workspace/.build/gradle-8.14.3/bin/gradle"
elif command -v gradle > /dev/null 2>&1; then
  GRADLE=gradle
else
  curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-8.14.3-bin.zip
  unzip -q -o /tmp/gradle.zip -d /tmp
  GRADLE=/tmp/gradle-8.14.3/bin/gradle
fi
if [ -d "$HOME/jdk17" ]; then export JAVA_HOME=$HOME/jdk17 PATH=$HOME/jdk17/bin:$PATH; fi
"$GRADLE" assembleRelease --no-daemon --stacktrace
APK=app/build/outputs/apk/release/app-release.apk
if [ -n "$APK_OUT" ]; then OUT=$APK_OUT;
elif [ -n "$GITHUB_WORKSPACE" ]; then OUT=$GITHUB_WORKSPACE/huxiao-wol.apk;
else OUT=$HOME/workspace/your_files/huxiao-wol.apk; fi
mkdir -p "$(dirname "$OUT")"
cp "$APK" "$OUT"
ls -la "$OUT"
sha256sum "$OUT" || true
echo APK_OK
