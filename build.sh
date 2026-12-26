set -e
# Portable manual build: local (~/jdk17, ~/android-sdk) or GitHub Actions (JAVA_HOME/ANDROID_HOME preset)
if [ -d "$HOME/jdk17" ]; then export JAVA_HOME=$HOME/jdk17 PATH=$HOME/jdk17/bin:$PATH; fi
SDK=${ANDROID_HOME:-$HOME/android-sdk}
BT=$(ls -d $SDK/build-tools/*/ | sort -V | tail -1); BT=${BT%/}
AJ=$(ls $SDK/platforms/android-*/android.jar | sort -V | tail -1)
APP=$(cd "$(dirname "$0")" && pwd)
# Fetch binary deps if absent (CI checkout has no libs/*.aar; hashes verified identical to local copies)
mkdir -p $APP/libs
[ -f $APP/libs/prismal.aar ] || curl -fsSL -o $APP/libs/prismal.aar https://jitpack.io/com/github/styropyr0/Prismal/v1.0.9/Prismal-v1.0.9.aar
[ -f $APP/libs/core.aar ] || curl -fsSL -o $APP/libs/core.aar https://dl.google.com/dl/android/maven2/androidx/core/core/1.13.1/core-1.13.1.aar
[ -f $APP/libs/core-ktx.aar ] || curl -fsSL -o $APP/libs/core-ktx.aar https://dl.google.com/dl/android/maven2/androidx/core/core-ktx/1.13.1/core-ktx-1.13.1.aar
# Restore launcher icons if absent (stored as base64 tarball for text-only push)
if [ ! -f $APP/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ] && [ -f $APP/app/src/main/res/icons.tar.gz.b64 ]; then
  base64 -d $APP/app/src/main/res/icons.tar.gz.b64 | tar -xzf - -C $APP/app/src/main/res
fi
W=${BUILD_DIR:-$HOME/workspace/.build/wol}
rm -rf $W; mkdir -p $W/prismal $W/core $W/corektx $W/classes $W/gen $W/dex
cd $W/prismal && unzip -q -o $APP/libs/prismal.aar
cd $W/core && unzip -q -o $APP/libs/core.aar
cd $W/corektx && unzip -q -o $APP/libs/core-ktx.aar
if [ ! -f $W/kotlin-stdlib.jar ]; then
  curl -sL -o $W/kotlin-stdlib.jar https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar
fi
$BT/aapt2 compile --dir $APP/app/src/main/res -o $W/res-app.zip
$BT/aapt2 compile --dir $W/prismal/res -o $W/res-prismal.zip
$BT/aapt2 compile --dir $W/core/res -o $W/res-core.zip
$BT/aapt2 link -o $W/unsigned.apk -I $AJ --manifest $APP/app/src/main/AndroidManifest.xml \
  --java $W/gen --min-sdk-version 26 --target-sdk-version 34 --version-code 2 --version-name 1.1 \
  $W/res-app.zip $W/res-prismal.zip $W/res-core.zip
find $APP/app/src/main/java $W/gen -name "*.java" > $W/sources.txt
javac -encoding UTF-8 -source 17 -target 17 -cp $AJ:$W/prismal/classes.jar:$W/kotlin-stdlib.jar -d $W/classes @$W/sources.txt
cd $W/classes && zip -qr $W/app.jar .
$BT/d8 --lib $AJ --min-api 26 --output $W/dex $W/app.jar $W/prismal/classes.jar $W/core/classes.jar $W/corektx/classes.jar $W/kotlin-stdlib.jar
cd $W/dex && zip -q $W/unsigned.apk classes.dex
$BT/zipalign -f 4 $W/unsigned.apk $W/aligned.apk
KS=${KEYSTORE:-$HOME/workspace/.build/debug.keystore}
if [ ! -f "$KS" ]; then
  KS=$W/debug.keystore
  keytool -genkeypair -keystore $KS -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" > /dev/null 2>&1
fi
if [ -n "$APK_OUT" ]; then OUT=$APK_OUT;
elif [ -n "$GITHUB_WORKSPACE" ]; then OUT=$GITHUB_WORKSPACE/huxiao-wol.apk;
else OUT=$HOME/workspace/your_files/huxiao-wol.apk; fi
mkdir -p "$(dirname "$OUT")"
$BT/apksigner sign --ks $KS --ks-pass pass:android --key-pass pass:android --out $OUT $W/aligned.apk
$BT/apksigner verify $OUT && echo APK_OK
ls -la $OUT
$BT/aapt2 dump badging $OUT | head -3
sha256sum $OUT
