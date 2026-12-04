#!/usr/bin/env bash
# Build local da versão de celular e instalação pelo adb, sem esperar o CI.
# Sai como app.rumo.phone.dev (chave de depuração): convive com o app.rumo.phone do CI, sem apagar os arquivos dele.
# Precisa do Android SDK (ANDROID_HOME; nesta máquina, C:/Android/sdk), do JDK 17 e de um aparelho com depuração USB.
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-C:/Android/sdk}" ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-C:/Android/sdk}"
./gradlew --console=plain :launcher:assemblePhoneRelease -PrumoDev
APK=launcher/build/outputs/apk/phone/release/launcher-phone-release.apk
adb install -r "$APK"
adb shell monkey -p app.rumo.phone.dev -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true
