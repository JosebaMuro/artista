#!/usr/bin/env bash
# Build sd-cli (Vulkan + CPU-only) and llama-server (CPU) for Linux x64 or Windows x64 (run in Git Bash / MSYS with MSVC on PATH).
# Usage: native/build-desktop.sh <linux|windows> <outdir>
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
OS="$1"; OUT="$(mkdir -p "$2" && cd "$2" && pwd)"
SRC="$HERE/src"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"
EXE=""; [ "$OS" = windows ] && EXE=".exe"

COMMON=(-G Ninja -DCMAKE_BUILD_TYPE=Release -DGGML_NATIVE=OFF -DSD_OPENSSL=OFF -DSD_WEBM=OFF -DSD_SERVER_BUILD_FRONTEND=OFF -DSD_BUILD_PCH=OFF)
if [ "$OS" = linux ]; then
  # Portable binaries: no dependency on the user's libstdc++ version.
  COMMON+=(-DCMAKE_EXE_LINKER_FLAGS="-static-libstdc++ -static-libgcc")
  CPUVARIANT=(-DGGML_CPU_ALL_VARIANTS=OFF -DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON)
else
  COMMON+=(-DCMAKE_C_COMPILER=cl -DCMAKE_CXX_COMPILER=cl -DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded)
  CPUVARIANT=(-DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON)
fi

# 1) sd-cli with Vulkan (covers NVIDIA, AMD, Intel GPUs and iGPUs/APUs) + CPU.
cmake -S "$SRC/sd" -B "$SRC/sd/build-vulkan" "${COMMON[@]}" "${CPUVARIANT[@]}" -DSD_VULKAN=ON
cmake --build "$SRC/sd/build-vulkan" --target sd-cli -j "$JOBS"
cp "$SRC/sd/build-vulkan/bin/sd-cli$EXE" "$OUT/sd-vulkan$EXE"

# 2) sd-cli CPU only, for machines without a Vulkan loader. Plain AVX for old CPUs.
cmake -S "$SRC/sd" -B "$SRC/sd/build-cpu" "${COMMON[@]}" -DGGML_AVX=ON -DGGML_AVX2=OFF -DGGML_FMA=OFF -DGGML_F16C=OFF
cmake --build "$SRC/sd/build-cpu" --target sd-cli -j "$JOBS"
cp "$SRC/sd/build-cpu/bin/sd-cli$EXE" "$OUT/sd-cpu$EXE"

# 3) llama-server (prompt agent). The 0.8B LLM is fast enough on CPU everywhere.
LCOMMON=(-G Ninja -DCMAKE_BUILD_TYPE=Release -DGGML_NATIVE=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DBUILD_SHARED_LIBS=OFF -DGGML_AVX=ON -DGGML_AVX2=OFF -DGGML_FMA=OFF -DGGML_F16C=OFF)
if [ "$OS" = linux ]; then LCOMMON+=(-DCMAKE_EXE_LINKER_FLAGS="-static-libstdc++ -static-libgcc"); else LCOMMON+=(-DCMAKE_C_COMPILER=cl -DCMAKE_CXX_COMPILER=cl -DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded); fi
cmake -S "$SRC/llama" -B "$SRC/llama/build" "${LCOMMON[@]}"
cmake --build "$SRC/llama/build" --target llama-server -j "$JOBS"
cp "$SRC/llama/build/bin/llama-server$EXE" "$OUT/llama-server$EXE"

ls -la "$OUT"
