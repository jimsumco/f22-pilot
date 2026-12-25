set -e; cd "$(dirname "$0")"; T=build/t; SDK=$(ls $T/sdk/*.jar)
bash kc.sh
mkdir -p build/o; unzip -oq $T/aapt/*.jar -d build/aapt; chmod +x build/aapt/aapt2
build/aapt/aapt2 compile --dir res -o build/o/res.zip
build/aapt/aapt2 link -I $SDK --manifest AndroidManifest.xml -o build/o/base.apk build/o/res.zip --auto-add-overlay
cat > build/o/rules.pro <<'R'
-keep class com.pqjck.f22.MainActivity { <init>(); }
-dontwarn org.jetbrains.annotations.**
-dontobfuscate
R
rm -rf build/o/dex; mkdir build/o/dex
java -cp $(ls $T/tools/r8*.jar) com.android.tools.r8.R8 --release --min-api 29 --lib $SDK --lib /usr/lib/jvm/java-21-openjdk-amd64 --pg-conf build/o/rules.pro --output build/o/dex build/libs/f22.jar $T/rt/kotlin-stdlib*.jar 2>&1 | grep -v "Picked up" || true
cp build/o/base.apk build/o/un.apk; (cd build/o/dex && zip -q ../un.apk classes.dex)
[ -f key.p12 ] || keytool -genkeypair -keystore key.p12 -storetype PKCS12 -storepass android -alias f22 -keyalg RSA -keysize 2048 -validity 10000 -dname CN=pqjck 2>/dev/null
java -cp $(ls $T/tools/apksig*.jar) Sign.java build/o/un.apk F22-Pilot.apk key.p12 2>&1 | grep -v "Picked up"
build/aapt/aapt2 dump badging F22-Pilot.apk | grep -E "^package|dkVersion|permission|launchable|application:"; ls -l F22-Pilot.apk; unzip -lv F22-Pilot.apk
