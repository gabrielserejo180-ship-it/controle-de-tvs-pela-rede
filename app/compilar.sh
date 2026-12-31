#!/bin/bash
# Gera saida/ControleTV.apk usando só o SDK do Android (sem Gradle).
# SDK_PLATAFORMA: pasta com android.jar. SDK_FERRAMENTAS: pasta com aapt2, d8, zipalign e apksigner.
# CHAVE: arquivo .p12 da assinatura (senha em SENHA_CHAVE). Guarde o seu: atualizar o app exige a mesma chave.
set -e
cd "$(dirname "$0")"
P=${SDK_PLATAFORMA:-/opt/sdk/android-35}; F=${SDK_FERRAMENTAS:-/opt/sdk/android-15}
export SENHA_CHAVE=${SENHA_CHAVE:-controletv}; CHAVE=${CHAVE:-saida/chave.p12}
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir -p saida $T/classes $T/dex
[ -f "$CHAVE" ] || keytool -genkeypair -alias app -keyalg RSA -keysize 2048 -validity 10000 -dname CN=ControleTV -storetype PKCS12 -keystore "$CHAVE" -storepass:env SENHA_CHAVE
$F/aapt2 compile --dir res -o $T/res.zip
$F/aapt2 link -I $P/android.jar --manifest AndroidManifest.xml -A assets -o $T/a.apk $T/res.zip
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath $P/android.jar:$F/core-lambda-stubs.jar -d $T/classes $(find src -name '*.java')
$F/d8 --release --min-api 26 --lib $P/android.jar --output $T/dex $(find $T/classes -name '*.class')
(cd $T/dex && zip -q ../a.apk classes.dex)
$F/zipalign -f 4 $T/a.apk $T/b.apk
$F/apksigner sign --ks "$CHAVE" --ks-pass env:SENHA_CHAVE --out saida/ControleTV.apk $T/b.apk
rm -f saida/*.idsig
$F/apksigner verify --min-sdk-version 26 saida/ControleTV.apk && ls -l saida/ControleTV.apk
