#!/bin/bash
# Builds the engine for this computer and runs its tests. Usage: run.sh [asan|fast] [all|huge|sheet out.png]
set -e
cd "$(dirname "$0")"
python3 ../tools/make_brushes.py /tmp/brushes.txt >/dev/null
SRC=$(ls ../app/src/main/cpp/{core,blend,engine,tips,brush,ops,io}.cpp)
mode=${1:-asan}; shift || true
if [ "$mode" = asan ]; then FLAGS="-O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer"; else FLAGS="-O3 -ffast-math -fno-finite-math-only"; [ "$(uname -m)" = x86_64 ] && FLAGS="$FLAGS -march=x86-64-v2"; fi
CXX=clang++; [ "$mode" = asan ] && CXX=g++
mkdir -p /tmp/ink-$mode
for f in test.cpp $SRC; do o=/tmp/ink-$mode/$(basename $f .cpp).o; if [ ! -f $o ] || [ $f -nt $o ] || [ -n "$(find ../app/src/main/cpp -name '*.h' -newer $o)" ]; then $CXX -std=c++17 $FLAGS -c $f -o $o & fi; done; wait
$CXX $FLAGS /tmp/ink-$mode/*.o -lz -lpthread -o /tmp/ink-$mode/run
exec /tmp/ink-$mode/run /tmp/brushes.txt "$@"
