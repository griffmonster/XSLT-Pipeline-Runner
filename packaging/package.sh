#!/usr/bin/env bash
# Builds a native installer for the OS this script runs on (jpackage cannot cross-compile).
#   Linux -> .deb     macOS -> .dmg     (override with PKG_TYPE=rpm|pkg|...)
#   PKG_TYPE=app-image  -> portable folder, also zipped (no installer needed)
# Needs: JDK 21+ (with jpackage) and Maven on PATH.
set -euo pipefail
cd "$(dirname "$0")/.."

APP_NAME="${APP_NAME:-XSLT Pipeline Runner}"
VENDOR="${VENDOR:-Your Name}"
DESCRIPTION="GUI for XSLT transformations and pipelines, powered by Saxon-HE"
MAIN_CLASS="com.example.saxongui.ui.Launcher"

VERSION="$(mvn -q -DforceStdout help:evaluate -Dexpression=project.version)"
JAR="saxon-gui-${VERSION}.jar"

echo "==> Building fat jar and licence report"
mvn -B -q -Prelease clean package

echo "==> Assembling licence files"
rm -rf target/input target/app-content
mkdir -p target/input target/app-content/licenses/third-party
cp "target/${JAR}" target/input/
cp LICENSE NOTICE.txt target/app-content/licenses/
find target -name THIRD-PARTY.txt -exec cp {} target/app-content/licenses/third-party/ \; || true
if [ -d target/generated-resources/licenses ]; then
  cp -R target/generated-resources/licenses/. target/app-content/licenses/third-party/
fi

echo "==> Working out which Java modules the runtime needs"
MODS="$(jdeps --ignore-missing-deps --print-module-deps --multi-release base "target/${JAR}" 2>/dev/null || true)"
MODS="${MODS:+${MODS},}java.desktop,java.xml,java.logging,java.prefs,java.naming,jdk.unsupported,jdk.xml.dom"

case "$(uname -s)" in
  Darwin) DEFAULT_TYPE=dmg;     EXTRA=() ;;
  Linux)  DEFAULT_TYPE=deb;     EXTRA=(--linux-shortcut --linux-menu-group Utility --linux-package-name xslt-pipeline-runner) ;;
  *) echo "Unsupported OS - use packaging/package.ps1 on Windows"; exit 1 ;;
esac
TYPE="${PKG_TYPE:-$DEFAULT_TYPE}"
# Installer-only options are not valid for a plain app-image
if [ "$TYPE" = "app-image" ]; then EXTRA=(); else EXTRA+=(--license-file LICENSE); fi

echo "==> jpackage (${TYPE})"
mkdir -p dist; rm -rf "dist/$APP_NAME"
jpackage --type "$TYPE" \
  --name "$APP_NAME" --app-version "$VERSION" --vendor "$VENDOR" --description "$DESCRIPTION" \
  --input target/input --main-jar "$JAR" --main-class "$MAIN_CLASS" \
  --add-modules "$MODS" \
  --app-content target/app-content \
  --dest dist "${EXTRA[@]}"

if [ "$TYPE" = "app-image" ]; then
  OSNAME="$(uname -s | tr '[:upper:]' '[:lower:]')"
  ZIP="${APP_NAME// /-}-${VERSION}-portable-${OSNAME}.zip"
  (cd dist && rm -f "$ZIP" && zip -qr "$ZIP" "$APP_NAME")
fi

echo "==> Done:"; ls -1 dist
