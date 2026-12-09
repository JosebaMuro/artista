#!/usr/bin/env bash
# Cross-compile the Android engines (arm64-v8a). Executables are named lib*.so so that Android
# installs them into the app's nativeLibraryDir, the only app directory where exec() is allowed.
#
# Usage: native/build-android.sh <vulkan|snapdragon|compat|llama> <outdir>
#   vulkan     -> libartista_sd_vulkan.so   (Vulkan + CPU; Adreno, Mali/Immortalis, Xclipse, PowerVR)
#   snapdragon -> libartista_sd_qcom.so     (OpenCL for Adreno + Hexagon NPU + CPU) built from the
#                 happyyzy fork (HMX DiT kernels); run inside ghcr.io/snapdragon-toolchain/arm64-android
#   compat     -> libartista_sd_compat.so   (CPU only, plain ARMv8.0: Cortex-A53/A73-era phones)
#   llama      -> libartista_llama_server.so (prompt agent, CPU)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/versions.env"
VARIANT="$1"; OUT="$(mkdir -p "$2" && cd "$2" && pwd)"
SRC="$HERE/src"
NDK="${ANDROID_NDK_ROOT:-${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}}"
[ -n "$NDK" ] || { echo "Set ANDROID_NDK_ROOT"; exit 1; }
JOBS="${JOBS:-$(nproc)}"
# armv8.2-a + dotprod + fp16: every phone since ~2018, including the three beta devices.
ARCH_FLAGS=(-DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16)
API="${ANDROID_API:-29}"
TC=(-G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API -DGGML_OPENMP=OFF)
SDOPTS=(-DSD_OPENSSL=OFF -DSD_WEBM=OFF -DSD_SERVER_BUILD_FRONTEND=OFF -DSD_BUILD_PCH=OFF)
HOST_TAG=linux-x86_64

case "$VARIANT" in
vulkan)
  # ggml-vulkan needs the C++ Vulkan headers (not shipped by the NDK) and a host glslc (shipped by the NDK).
  VKH="$SRC/Vulkan-Headers"
  [ -d "$VKH" ] || git clone -q --depth 1 --branch "$VULKAN_HEADERS_TAG" https://github.com/KhronosGroup/Vulkan-Headers "$VKH"
  SPV="$SRC/SPIRV-Headers"
  if [ ! -f "$SRC/spirv-install/share/cmake/SPIRV-Headers/SPIRV-HeadersConfig.cmake" ]; then
    [ -d "$SPV" ] || git clone -q --depth 1 --branch "$SPIRV_HEADERS_TAG" https://github.com/KhronosGroup/SPIRV-Headers "$SPV"
    cmake -S "$SPV" -B "$SPV/build" -DCMAKE_INSTALL_PREFIX="$SRC/spirv-install" -DSPIRV_HEADERS_ENABLE_TESTS=OFF >/dev/null
    cmake --install "$SPV/build" >/dev/null
  fi
  # ggml-vulkan includes <spirv/unified1/spirv.hpp>; put it next to the Vulkan headers already on the include path.
  cp -r "$SRC/spirv-install/include/spirv" "$VKH/include/"
  GLSLC="$(command -v glslc || true)"
  [ -n "$GLSLC" ] || GLSLC="$NDK/shader-tools/$HOST_TAG/glslc"
  SYSROOT_LIB="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/sysroot/usr/lib/aarch64-linux-android/$API"
  cmake -S "$SRC/sd" -B "$SRC/sd/build-android-vulkan" "${TC[@]}" "${ARCH_FLAGS[@]}" "${SDOPTS[@]}" \
    -DSD_VULKAN=ON \
    -DVulkan_INCLUDE_DIR="$VKH/include" \
    -DVulkan_LIBRARY="$SYSROOT_LIB/libvulkan.so" \
    -DVulkan_GLSLC_EXECUTABLE="$GLSLC" \
    -DSPIRV-Headers_DIR="$SRC/spirv-install/share/cmake/SPIRV-Headers"
  cmake --build "$SRC/sd/build-android-vulkan" --target sd-cli -j "$JOBS"
  cp "$SRC/sd/build-android-vulkan/bin/sd-cli" "$OUT/libartista_sd_vulkan.so"
  ;;
snapdragon)
  : "${HEXAGON_SDK_ROOT:?run inside the snapdragon-toolchain container}"
  QSRC="$SRC/sd-qcom"
  cmake -S "$QSRC" -B "$QSRC/build-android-qcom" "${TC[@]}" "${ARCH_FLAGS[@]}" "${SDOPTS[@]}" \
    -DSD_OPENCL=ON \
    -DGGML_HEXAGON=ON \
    -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
    -DHEXAGON_TOOLS_ROOT="${HEXAGON_TOOLS_ROOT:-}" \
    -DPREBUILT_LIB_DIR=android_aarch64 \
    -DCMAKE_PREFIX_PATH="${OPENCL_SDK_ROOT:-}"
  # sd-cli plus the Hexagon DSP skeletons for v73 (8 Gen 2), v75 (8 Gen 3), v79 (8 Elite), v81 (8 Elite Gen 5).
  cmake --build "$QSRC/build-android-qcom" --target sd-cli htp-v73 htp-v75 htp-v79 htp-v81 -j "$JOBS"
  cp "$QSRC/build-android-qcom/bin/sd-cli" "$OUT/libartista_sd_qcom.so"
  # Hexagon DSP-side skeletons (libggml-htp-v73/v75/v79/v81.so) and any shared ggml pieces.
  find "$QSRC/build-android-qcom" -name 'libggml*.so' -not -path '*/CMakeFiles/*' -exec cp -v {} "$OUT/" \;
  ;;
compat)
  # No dotprod/fp16: runs on every arm64 core, so phones the other builds would crash on (SIGILL) still work.
  cmake -S "$SRC/sd" -B "$SRC/sd/build-android-compat" "${TC[@]}" -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8-a "${SDOPTS[@]}"
  cmake --build "$SRC/sd/build-android-compat" --target sd-cli -j "$JOBS"
  cp "$SRC/sd/build-android-compat/bin/sd-cli" "$OUT/libartista_sd_compat.so"
  ;;
llama)
  cmake -S "$SRC/llama" -B "$SRC/llama/build-android" "${TC[@]}" "${ARCH_FLAGS[@]}" \
    -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DBUILD_SHARED_LIBS=OFF
  cmake --build "$SRC/llama/build-android" --target llama-server -j "$JOBS"
  cp "$SRC/llama/build-android/bin/llama-server" "$OUT/libartista_llama_server.so"
  ;;
*) echo "unknown variant $VARIANT"; exit 1 ;;
esac
"$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-strip" --strip-unneeded "$OUT"/libartista_*.so || true
ls -la "$OUT"
