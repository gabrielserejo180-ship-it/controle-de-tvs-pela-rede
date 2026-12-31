#!/bin/bash
# Testa os protocolos contra TVs simuladas. Precisa de JDK 17+ e do org.json.
set -e
cd "$(dirname "$0")"
JSON=${JSON_JAR:-/opt/sdk/libs/json.jar}; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
keytool -genkeypair -alias s -keyalg RSA -keysize 2048 -dname CN=simulada -storetype PKCS12 -keystore $T/k.p12 -storepass simula 2>/dev/null
javac -nowarn -d $T -cp "$JSON" src/br/controletv/core/*.java teste/br/controletv/core/*.java 2>&1 | grep -E 'error|\^' || true
timeout 90 java -cp "$T:$JSON" br.controletv.core.Teste $T/k.p12
