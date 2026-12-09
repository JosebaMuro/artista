# Compatibilidad Android: cómo elige Artista motor y modelo

Este diseño sigue el de [Local Dream](https://github.com/xororz/local-dream), la app Android de
Stable Diffusion con NPU Snapdragon. **Local Dream es CC BY-NC 4.0** (no comercial), así que no se ha
copiado ni una línea de su código: Artista (MIT) reimplementa las ideas y reutiliza solo componentes
MIT que Local Dream también usa.

## Qué hace Local Dream

| Pieza | Local Dream | Artista |
|---|---|---|
| Elegir motor por SoC | `Build.SOC_MODEL` → número de pieza Qualcomm (SM8550, SM8750…) | Igual (`DeviceProfile`), con `getprop` para Android 10–11 |
| NPU para SD 1.5 / SDXL | QNN SDK de Qualcomm (privativo) + modelos precompilados por chip (8gen1, 8gen2, min) | No: exigiría el SDK QNN y un motor nuevo. SD 1.5 / SDXL van por GPU |
| NPU para modelos DiT | Fork de stable-diffusion.cpp de happyyzy (MIT) con kernels HMX de Hexagon; SM8550+ | **Mismo fork y mismo commit** para el motor Snapdragon |
| Pesos según NPU | v79+ (SM8750+): FP8; v73/v75: ConvRot W4A4 | Igual: nivel «Máximo NPU» con FP8 o W4A4 según el chip |
| CPU / GPU sin Snapdragon | MNN (CPU, OpenCL) con modelos convertidos | stable-diffusion.cpp con Vulkan (Mali, Xclipse, PowerVR) y CPU |
| Catálogo | Entradas separadas por motor (NPU / CPU), filtradas por dispositivo | `Catalog.availableFor()` filtra los niveles por dispositivo |
| Descargas | Archivo a archivo desde los repos originales de Hugging Face | Igual, con SHA-256 y reanudación |
| Poca RAM | Modo `--lowram` (carga por etapas) | Nivel «Ligero»: TAESD + `--mmap`; `--vae-tiling` en móviles < 6 GB |
| Variables de entorno | `LD_LIBRARY_PATH` con la carpeta del driver Mali; `ADSP_LIBRARY_PATH` para los skels | Igual |

## Qué añade Artista para «cualquier Android»

- **Motor compatible ARMv8.0** (`libartista_sd_compat.so`): los motores principales usan
  instrucciones dotprod/fp16; en Cortex-A53/A57/A72/A73 morirían con SIGILL. Se lee `/proc/cpuinfo`
  y esos móviles usan solo el motor compatible.
- **Android 10+** (antes 12+): `minSdk` 29 y motores nativos para API 29.
- **Detección de imagen negra**: algunos drivers GPU devuelven NaN en vez de fallar; la imagen se
  descarta y se prueba el siguiente backend.
- **MediaTek, Unisoc, PowerVR**: Vulkan con caída a CPU.
- **Fallback siempre a CPU**: el motor compatible va el último en todos los móviles.

## Matriz por dispositivo

| Dispositivo | Niveles que ve | Orden de backends |
|---|---|---|
| OnePlus 13 (SM8750, 8 Elite, 16 GB) | Ligero, Rápido, Calidad, Máximo, Máximo NPU (FP8) | NPU (Máximo NPU) · OpenCL → Vulkan → CPU |
| Snapdragon 8 Gen 2 / 8 Gen 3 | …, Máximo NPU (W4A4) | igual |
| Snapdragon anteriores (888, 8 Gen 1, serie 7) | Ligero, Rápido, Calidad, Máximo | OpenCL → Vulkan → CPU |
| Pixel 8 Pro (Tensor G3) | Ligero, Rápido, Calidad, Máximo | Vulkan → CPU |
| Galaxy S22 (Exynos 2200) | Ligero, Rápido, Calidad, Máximo | Vulkan → CPU |
| MediaTek Dimensity / Helio, Unisoc | Ligero, Rápido (+ según RAM) | Vulkan → CPU |
| CPU ARMv8.0, 3–4 GB | Ligero (recomendado), Rápido | CPU (motor compatible) |

## NPUs que no se usan (y por qué)

- **MediaTek APU, Samsung NPU, Google TPU**: no hay un runtime público que una app pueda usar
  desde el NDK para estos modelos (NNAPI está obsoleto desde Android 15; los SDK de MediaTek y Samsung
  son para socios; el SDK de Tensor solo cubre Pixel 10). Van por GPU Vulkan.
- **Hexagon anterior a v73** (Snapdragon 8 Gen 1 y anteriores): los kernels HMX necesitan v73+.

## Pendiente

- Probar «Máximo NPU» en el OnePlus 13 (el fork indica ~83 s por imagen de 1024 px en un 8 Elite).
- x86_64 (Chromebooks, emuladores) y 32 bits no están incluidos: no hay móviles reales que lo
  necesiten con RAM suficiente.
