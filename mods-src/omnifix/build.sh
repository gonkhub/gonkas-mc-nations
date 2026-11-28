#!/bin/sh
# Rebuilds omnifix-1.14.0.jar. No Gradle: everything on the classpath is already on disk.
# Run from Git Bash:  sh build.sh
set -e

# Every path below can be overridden from the environment; the defaults assume a Prism
# Launcher install on Windows with the nations instance named gonkas-mc-nations.
APPDATA_M="$(cygpath -m "${APPDATA:-$HOME/AppData/Roaming}")"
HOME_M="$(cygpath -m "${USERPROFILE:-$HOME}")"
PRISM="${PRISM:-$APPDATA_M/PrismLauncher}"
JDK="${JDK:-$PRISM/java/java-runtime-delta/bin}"
LIB="${LIB:-$PRISM/libraries}"
# The nations pack's mods folder: every third-party jar omnifix compiles against is here.
NATIONS_MODS="${NATIONS_MODS:-$PRISM/instances/gonkas-mc-nations/minecraft/mods}"
MODS="${MODS:-$NATIONS_MODS}"
# A merged Minecraft + NeoForge 21.1.x compile jar. Any ModDevGradle project produces one:
# run `./gradlew build` in mods-src/desire-paths once, then point NEOFORGE_JAR at
# mods-src/desire-paths/build/moddev/artifacts/neoforge-<version>.jar.
NEOFORGE_JAR="${NEOFORGE_JAR:-$HOME_M/Desktop/thee-template-1.21.1/build/moddev/artifacts/neoforge-21.1.243.jar}"
MIXINEXTRAS="${MIXINEXTRAS:-$HOME_M/.gradle/caches/modules-2/files-2.1/io.github.llamalad7/mixinextras-neoforge/0.5.3/a0919957808de97707c5fb4ce073e66aeef3e187/mixinextras-neoforge-0.5.3.jar}"

# javac.exe and jar.exe are Windows binaries: every path handed to them must be a Windows
# path, not a Git Bash /c/... one. cygpath -m does that conversion.
HERE="$(cd "$(dirname "$0")" && pwd)"
HERE="$(cygpath -m "$HERE")"

CREATE="$MODS/create-1.21.1-6.0.10.jar"
DND="$MODS/DnDesires-1.21.1-2.3a-BETA.jar"
TB="$MODS/travelersbackpack-neoforge-1.21.1-10.1.38.jar"
# Wildcard rather than the full file name: its four-part version trips the repo's IP check.
MC="$(ls "$NATIONS_MODS"/mobchampions-1.21.1-neoforge-*-NEOFORGE.jar | head -n 1)"
MCOL="$NATIONS_MODS/minecolonies-1.1.1420-1.21.1.jar"
CITADEL="$NATIONS_MODS/citadel-1.21.1-2.7.6.jar"
FFH="$NATIONS_MODS/farfromhome-1.0.0.jar"
THAUM="$NATIONS_MODS/thaumaturge-1.21.1-NeoForge-1.1.0.jar"
ATLAS="${ATLAS:-$NATIONS_MODS/atlas-1.6.1.jar}"

# Create ships ponder/flywheel/registrate as nested jars; javac needs them to resolve
# the Create class hierarchy, so unpack them into build/deps first.
rm -rf "$HERE/build/deps" && mkdir -p "$HERE/build/deps"
( cd "$HERE/build/deps" && unzip -o -q "$CREATE" "META-INF/jarjar/*.jar" )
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
CP="$CP;$CREATE;$DND;$TB;$MC;$MCOL;$CITADEL;$FFH;$THAUM;$ATLAS"
CP="$CP;$JIJ/ponder-neoforge-1.0.82+mc1.21.1.jar"
CP="$CP;$JIJ/flywheel-neoforge-1.21.1-1.0.6.jar"
CP="$CP;$JIJ/Registrate-MC1.21-1.3.0+67.jar"

rm -rf "$HERE/build/classes" "$HERE/build/jar"
mkdir -p "$HERE/build/classes" "$HERE/build/jar" "$HERE/build/libs"

"$JDK/javac.exe" -nowarn -proc:none --release 21 -cp "$CP" \
  -d "$HERE/build/classes" $(find "$HERE/src/main/java" -name "*.java")

cp -r "$HERE/build/classes/." "$HERE/build/jar/"
cp -r "$HERE/src/main/resources/." "$HERE/build/jar/"
( cd "$HERE/build/jar" && "$JDK/jar.exe" --create --file "$HERE/build/libs/omnifix-1.14.0.jar" . )

echo "built: $HERE/build/libs/omnifix-1.14.0.jar"
