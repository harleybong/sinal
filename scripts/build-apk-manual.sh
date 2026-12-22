#!/usr/bin/env bash
# Monta o APK sem Gradle, para ambientes onde o daemon do Gradle
# não completa a conversa. Mesmo padrão do Farol. Requer SDK 34,
# JDK 17, NDK e os jars do Kotlin em .tools/kotlin-cache.
# Uso: ANDROID_HOME=... JAVA_HOME=... ANDROID_NDK_HOME=... \
#      ./scripts/build-apk-manual.sh 1.0.0 10
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:?defina ANDROID_HOME}"
JDK="${JAVA_HOME:?defina JAVA_HOME}"
CACHE="${KOTLIN_CACHE:-.tools/kotlin-cache}"
VERSAO="${1:-1.0.0}"
CODIGO="${2:-10}"
BT="$SDK/build-tools/34.0.0"
KC=$(find "$CACHE" -name "kotlin-compiler-embeddable-2.0.20.jar" | head -1)
KS=$(find "$CACHE" -name "kotlin-stdlib-2.0.20.jar" | head -1)
TR=$(find "$CACHE" -name "trove4j*.jar" | head -1)
AN=$(find "$CACHE" -name "annotations-13*.jar" | head -1)
CO=$(find "$CACHE" -name "kotlinx-coroutines-core-jvm-*.jar" | head -1)
export PATH="$HOME/.cargo/bin:$PATH"
cargo ndk -t arm64-v8a -o android/app/src/main/jniLibs build --release -p sinal-android
WORK=$(mktemp -d)
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/res" "$WORK/gen/app/sinal"
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="app.sinal">|' android/app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
"$BT/aapt2" compile --dir android/app/src/main/res -o "$WORK/res/res.zip"
"$BT/aapt2" link -o "$WORK/base.apk" -I "$SDK/platforms/android-34/android.jar" --manifest "$WORK/AndroidManifest.xml" --min-sdk-version 26 --target-sdk-version 34 --version-code "$CODIGO" --version-name "$VERSAO" --java "$WORK/gen" "$WORK/res/res.zip"
cat > "$WORK/gen/app/sinal/BuildConfig.java" <<EOF
package app.sinal;
public final class BuildConfig {
    public static final boolean DEBUG = false;
    public static final String APPLICATION_ID = "app.sinal";
    public static final String BUILD_TYPE = "release";
    public static final int VERSION_CODE = $CODIGO;
    public static final String VERSION_NAME = "$VERSAO";
}
EOF
"$JDK/bin/javac" -encoding UTF-8 -cp "$SDK/platforms/android-34/android.jar" -d "$WORK/classes" "$WORK"/gen/app/sinal/*.java
"$JDK/bin/java" -cp "$KC:$KS:$TR:$AN:$CO" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -classpath "$SDK/platforms/android-34/android.jar:$KS:$WORK/classes" -d "$WORK/classes" android/app/src/main/java/app/sinal/*.kt
(cd "$WORK/classes" && zip -qr "$WORK/classes.jar" .)
"$JDK/bin/java" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$SDK/platforms/android-34/android.jar" --min-api 26 --output "$WORK/dex" "$WORK/classes.jar" "$KS"
cp "$WORK/base.apk" "$WORK/unsigned.apk"
(cd "$WORK/dex" && zip -q "$WORK/unsigned.apk" classes.dex)
mkdir -p "$WORK/lib/arm64-v8a"
cp android/app/src/main/jniLibs/arm64-v8a/libsinal.so "$WORK/lib/arm64-v8a/"
(cd "$WORK" && zip -q unsigned.apk lib/arm64-v8a/libsinal.so)
"$BT/zipalign" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
mkdir -p entrega .tools
# Assinatura definitiva própria em .tools, fora do Git. O arquivo
# de senha tem a mesma senha em duas linhas, uma para a loja e
# outra para a chave, porque o apksigner lê o arquivo em sequência.
CHAVE="${SINAL_KEYSTORE:-.tools/sinal-release.keystore}"
SENHA_ARQUIVO="${SINAL_KEYSTORE_PASS_FILE:-.tools/sinal-release.pass}"
APELIDO="${SINAL_KEY_ALIAS:-sinal}"
if [ -f "$CHAVE" ] && [ -f "$SENHA_ARQUIVO" ]; then
  SAIDA="entrega/riva-$VERSAO.apk"
  "$BT/apksigner" sign --ks "$CHAVE" --ks-key-alias "$APELIDO" \
    --ks-pass "file:$SENHA_ARQUIVO" --key-pass "file:$SENHA_ARQUIVO" \
    --out "$SAIDA" "$WORK/aligned.apk"
else
  echo "Chave de assinatura não encontrada em .tools. APK não gerado." >&2
  exit 1
fi
rm -f entrega/*.idsig
"$BT/apksigner" verify "$SAIDA"
echo "APK pronto: $SAIDA"
