cd "$(dirname "$0")"; S=$(ls build/t/sdk/*.jar); STD=$(ls build/t/rt/kotlin-stdlib*.jar)
K(){ java -cp "build/kc/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 "$@" 2>&1 | grep -v "Picked up"; }
rm -rf build/m build/mt
K -cp $S:$STD -d build/m src/main/kotlin
[ "$1" = test ] && K -cp "build/m:$S:$STD:$(ls build/tl/*.jar | tr '\n' ':')" -d build/mt src/test/kotlin
mkdir -p build/libs; (cd build/m && zip -qr - com) > build/libs/f22.jar
