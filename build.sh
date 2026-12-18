#!/usr/bin/env bash
# ==========================================================================
#  WaMC build script
#  1. Mengunduh Apache Maven ke .build-tools/ (sekali saja) bila belum ada
#  2. Menjalankan mvn package menghasilkan target/WaMC-<versi>.jar
#
#  Kebutuhan: JDK 21+ (uji dilakukan dengan JDK 25), koneksi internet untuk
#  unduhan dependensi pertama kali.
# ==========================================================================
set -euo pipefail

cd "$(dirname "$0")"

MVN_VERSION="3.9.9"
TOOLS_DIR="$PWD/.build-tools"
MVN_HOME="$TOOLS_DIR/apache-maven-$MVN_VERSION"
MVN_ZIP="apache-maven-$MVN_VERSION-bin.zip"

# ---- pilih JDK (prefer 25/24/23/22/21) ----
if [ -z "${JAVA_HOME:-}" ]; then
  for candidate in /opt/jdk25/jdk-* /opt/jdk2*/jdk-* /usr/lib/jvm/java-25* /usr/lib/jvm/java-21*; do
    if [ -x "$candidate/bin/javac" ]; then
      JAVA_HOME="$candidate"
      break
    fi
  done
fi
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac" ]; then
  echo "ERROR: JAVA_HOME tidak ditemukan (butuh JDK 21+)." >&2
  exit 1
fi
echo "Using JAVA_HOME=$JAVA_HOME"

# ---- ambil Maven bila belum ada ----
if [ ! -x "$MVN_HOME/bin/mvn" ]; then
  echo "Mengunduh Apache Maven $MVN_VERSION ..."
  mkdir -p "$TOOLS_DIR"
  curl -fsSL "https://archive.apache.org/dist/maven/maven-3/$MVN_VERSION/binaries/$MVN_ZIP" \
    -o "$TOOLS_DIR/$MVN_ZIP"
  rm -rf "$MVN_HOME"
  unzip -q "$TOOLS_DIR/$MVN_ZIP" -d "$TOOLS_DIR"
  rm -f "$TOOLS_DIR/$MVN_ZIP"
fi

export JAVA_HOME
exec "$MVN_HOME/bin/mvn" "$@" package