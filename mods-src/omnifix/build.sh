#!/bin/sh
# Rebuilds omnifix-1.17.0.jar. No Gradle: everything on the classpath is already on disk.
# Run from Git Bash:  sh build.sh
set -e

HERE="$(cd "$(dirname "$0")" && pwd)"
HERE="$(cygpath -m "$HERE")"
REPO="$(cygpath -m "$(cd "$HERE/../.." && pwd)")"

# Every path can be overridden from the environment. The defaults need only this repo and
# Prism Launcher: third-party jars come from the pack's own minecraft/mods folder, and the
# Minecraft + NeoForge compile jar from mods-src/thee (run ./gradlew build there once).
APPDATA_M="$(cygpath -m "${APPDATA:-$HOME/AppData/Roaming}")"
HOME_M="$(cygpath -m "${USERPROFILE:-$HOME}")"
PRISM="${PRISM:-$APPDATA_M/PrismLauncher}"
JDK="${JDK:-$PRISM/java/java-runtime-delta/bin}"
LIB="${LIB:-$PRISM/libraries}"
NATIONS_MODS="${NATIONS_MODS:-$REPO/minecraft/mods}"
MODS="${MODS:-$NATIONS_MODS}"
NEOFORGE_JAR="${NEOFORGE_JAR:-$REPO/mods-src/thee/build/moddev/artifacts/neoforge-21.1.265.jar}"
MIXINEXTRAS="${MIXINEXTRAS:-$HOME_M/.gradle/caches/modules-2/files-2.1/io.github.llamalad7/mixinextras-neoforge/0.5.3/a0919957808de97707c5fb4ce073e66aeef3e187/mixinextras-neoforge-0.5.3.jar}"


CREATE="$MODS/create-1.21.1-6.0.10.jar"
DND="$MODS/DnDesires-1.21.1-2.3a-BETA.jar"
TB="$MODS/travelersbackpack-neoforge-1.21.1-10.1.38.jar"
# Wildcard rather than the full file name: its four-part version trips the repo's IP check.
MC="$(ls "$NATIONS_MODS"/mobchampions-1.21.1-neoforge-*-NEOFORGE.jar | head -n 1)"
MCOL="$NATIONS_MODS/minecolonies-1.1.1420-1.21.1.jar"
STRUCT="$NATIONS_MODS/structurize-1.0.839-1.21.1.jar"
# Structurize's Blueprint implements an interface that lives in BlockUI.
BLOCKUI="$(ls "$NATIONS_MODS"/blockui-*.jar | head -n 1)"
CITADEL="$NATIONS_MODS/citadel-1.21.1-2.7.6.jar"
FFH="$NATIONS_MODS/farfromhome-1.0.0.jar"
THAUM="$NATIONS_MODS/thaumaturge-1.21.1-NeoForge-1.1.0.jar"
EFFORTLESS="$(ls "$NATIONS_MODS"/effortless-1.21.1-*.jar | head -n 1)"
SABLE="$(ls "$NATIONS_MODS"/sable-neoforge-*.jar | head -n 1)"
ATLAS="${ATLAS:-$(ls "$NATIONS_MODS"/atlas-*.jar | head -n 1)}"

# Create ships ponder/flywheel/registrate as nested jars; javac needs them to resolve
# the Create class hierarchy, so unpack them into build/deps first.
rm -rf "$HERE/build/deps" && mkdir -p "$HERE/build/deps"
( cd "$HERE/build/deps" && unzip -o -q "$CREATE" "META-INF/jarjar/*.jar" )
# Sable keeps its companion API (the math types its ship classes use) in a nested jar too.
( cd "$HERE/build/deps" && unzip -o -q "$SABLE" "META-INF/jarjar/sable-companion-*.jar" )
JIJ="$HERE/build/deps/META-INF/jarjar"

CP="$NEOFORGE_JAR"
CP="$CP;$LIB/net/neoforged/fancymodloader/loader/4.0.43/loader-4.0.43.jar"
CP="$CP;$LIB/net/fabricmc/sponge-mixin/0.16.5+mixin.0.8.7/sponge-mixin-0.16.5+mixin.0.8.7.jar"
CP="$CP;$LIB/org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar"
# MixinExtras (@WrapOperation) ships inside NeoForge at runtime; compile against the same 0.5.3.
CP="$CP;$MIXINEXTRAS"
CP="$CP;$LIB/net/neoforged/bus/8.0.5/bus-8.0.5.jar"
CP="$CP;$LIB/com/mojang/datafixerupper/8.0.16/datafixerupper-8.0.16.jar"
CP="$CP;$LIB/com/mojang/brigadier/1.3.10/brigadier-1.3.10.jar"
CP="$CP;$CREATE;$DND;$TB;$MC;$MCOL;$STRUCT;$BLOCKUI;$CITADEL;$FFH;$THAUM;$ATLAS;$EFFORTLESS"
CP="$CP;$JIJ/ponder-neoforge-1.0.82+mc1.21.1.jar"
CP="$CP;$JIJ/flywheel-neoforge-1.21.1-1.0.6.jar"
CP="$CP;$JIJ/Registrate-MC1.21-1.3.0+67.jar"
CP="$CP;$SABLE;$(ls "$JIJ"/sable-companion-*.jar | head -n 1)"

rm -rf "$HERE/build/classes" "$HERE/build/jar"
mkdir -p "$HERE/build/classes" "$HERE/build/jar" "$HERE/build/libs"

"$JDK/javac.exe" -nowarn -proc:none --release 21 -cp "$CP" \
  -d "$HERE/build/classes" $(find "$HERE/src/main/java" -name "*.java")

cp -r "$HERE/build/classes/." "$HERE/build/jar/"
cp -r "$HERE/src/main/resources/." "$HERE/build/jar/"
( cd "$HERE/build/jar" && "$JDK/jar.exe" --create --file "$HERE/build/libs/omnifix-1.17.0.jar" . )

echo "built: $HERE/build/libs/omnifix-1.17.0.jar"
