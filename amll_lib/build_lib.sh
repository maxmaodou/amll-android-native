#!/system/bin/sh
# Builds amll_lib into a jar of .class files (no Android resources needed).
# Usage: ./build_lib.sh [outdir]
set -e
TC=/data/user/0/app.operit/files/android-toolchain
RT=/data/user/0/app.operit/files/android-runtime/arm64-v8a
ROOTFS=$RT/rootfs
JAR=$ROOTFS/opt/plat34/android-34/android.jar
PROJ=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-$PROJ/build/classes}
mkdir -p "$OUT"
export PROOT_LOADER=$RT/loader PROOT_TMP_DIR=$RT/tmp TMPDIR=/tmp
prsh() { "$RT/proot" -r "$ROOTFS" -b /dev -b /proc -b /system -b /data -w "$PROJ" /bin/sh -c "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LD_LIBRARY_PATH=/usr/lib/jvm/java-17-openjdk/lib:/usr/lib/jvm/java-17-openjdk/lib/server:/usr/lib:/lib; $1"; }
FILES=$(find src -name '*.java' | tr '\n' ' ')
prsh "javac -source 8 -target 8 -nowarn -classpath '$JAR' -d '$OUT' $FILES" 2>&1 | grep -v 'bootstrap class path' || true
echo "compiled to $OUT"
