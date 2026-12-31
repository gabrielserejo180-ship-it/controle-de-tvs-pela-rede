#!/bin/bash
# Testa os protocolos contra TVs simuladas. Precisa de JDK 17+ e do org.json.
set -e
cd "$(dirname "$0")"
JSON=${JSON_JAR:-/opt/sdk/libs/json.jar}; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
keytool -genkeypair -alias s -keyalg RSA -keysize 2048 -dname CN=simulada -storetype PKCS12 -keystore $T/k.p12 -storepass simula 2>/dev/null
javac -nowarn -d $T -cp "$JSON" src/br/controletv/core/*.java teste/br/controletv/core/*.java 2>&1 | grep -E 'error|\^' || true
F=0
timeout 90 java -cp "$T:$JSON" br.controletv.core.Teste $T/k.p12 || F=1
# Android TV: simulador independente. Precisa de "pip install androidtvremote2 pyOpenSSL" (PYTHON escolhe o Python).
PY=${PYTHON:-python3}
if $PY -c 'import androidtvremote2, OpenSSL' 2>/dev/null; then
  $PY -W ignore teste/androidtv_simulada.py 127.0.1.30 $T/codigo > $T/atv.log 2>&1 & S=$!
  trap 'kill $S 2>/dev/null; rm -rf "$T"' EXIT
  for i in $(seq 50); do grep -q PRONTA $T/atv.log && break; sleep .2; done
  timeout 60 java -cp "$T:$JSON" br.controletv.core.TesteAndroidTv 127.0.1.30 $T/codigo $T/atv.log || { F=1; cat $T/atv.log; }
else echo "PULADO: teste da Android TV (falta androidtvremote2 ou pyOpenSSL)"; fi
exit $F
