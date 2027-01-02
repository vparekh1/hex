#!/usr/bin/env bash
# Run with JDK 21 and kotlinc on a Linux host. Downloads ~2.3 GB into a temporary directory.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
trap 'echo "::error::Parakeet host test failed at line $LINENO"' ERR
src=../app/src/debug/java/ly/anoma/hex/speech
curl -fsSL --retry 2 https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.29.0/onnxruntime-1.29.0.jar -o "$work/ort.jar"
echo "5933bbc0c6c4d89afc04bf7c11011de23a947509c1352e5bf5936e62a84e4d10  $work/ort.jar" | sha256sum -c -
kotlinc -cp "$work/ort.jar" ../app/src/main/java/ly/anoma/hex/speech/SpeechTerms.kt "$src/ParakeetBias.kt" "$src/ParakeetFeatures.kt" "$src/ParakeetTdt.kt" smoke/Parakeet.kt -include-runtime -d "$work/check.jar"
curl -fsSL --retry 2 https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/parakeet_tdt/releases/v0.70.0/parakeet_tdt-onnx-float.zip -o "$work/model.zip"
echo "a894e1b553c518d61ba00bac82e9b055efe04252035002546926108231799cae  $work/model.zip" | sha256sum -c -
unzip -q "$work/model.zip" -d "$work"
java -Xmx2g -cp "$work/check.jar:$work/ort.jar" ly.anoma.hex.speech.ParakeetKt "$work"
