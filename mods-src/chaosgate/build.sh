#!/bin/sh
# Rebuilds chaosgate-1.0.0.jar. No Gradle: everything on the classpath is already on disk.
# Run from Git Bash:  sh build.sh
set -e

HERE="$(cd "$(dirname "$0")" && pwd)"
HERE="$(cygpath -m "$HERE")"
REPO="$(cygpath -m "$(cd "$HERE/../.." && pwd)")"

# Overridable from the environment. Third-party jars come from the pack's minecraft/mods;
# the Minecraft + NeoForge compile jar from mods-src/thee (run ./gradlew build there once).
APPDATA_M="$(cygpath -m "${APPDATA:-$HOME/AppData/Roaming}")"
PRISM="${PRISM:-$APPDATA_M/PrismLauncher}"
JDK="${JDK:-$PRISM/java/java-runtime-delta/bin}"
LIB="${LIB:-$PRISM/libraries}"
MODS="${MODS:-$REPO/minecraft/mods}"
NEOFORGE_JAR="${NEOFORGE_JAR:-$REPO/mods-src/thee/build/moddev/artifacts/neoforge-21.1.243.jar}"

FFH="$MODS/farfromhome-1.0.0.jar"
CHAMPS="$(ls "$MODS"/mobchampions-1.21.1-neoforge-*-NEOFORGE.jar | head -n 1)"

CP="$NEOFORGE_JAR"
CP="$CP;$LIB/net/neoforged/fancymodloader/loader/4.0.43/loader-4.0.43.jar"
CP="$CP;$LIB/net/neoforged/bus/8.0.5/bus-8.0.5.jar"
CP="$CP;$LIB/net/fabricmc/sponge-mixin/0.16.5+mixin.0.8.7/sponge-mixin-0.16.5+mixin.0.8.7.jar"
CP="$CP;$FFH;$CHAMPS"

rm -rf "$HERE/build/classes" "$HERE/build/jar"
mkdir -p "$HERE/build/classes" "$HERE/build/jar" "$HERE/build/libs"

"$JDK/javac.exe" -nowarn -proc:none --release 21 -cp "$CP" \
  -d "$HERE/build/classes" $(find "$HERE/src/main/java" -name "*.java")

cp -r "$HERE/build/classes/." "$HERE/build/jar/"
cp -r "$HERE/src/main/resources/." "$HERE/build/jar/"
( cd "$HERE/build/jar" && "$JDK/jar.exe" --create --file "$HERE/build/libs/chaosgate-1.0.0.jar" . )

echo "built: $HERE/build/libs/chaosgate-1.0.0.jar"
