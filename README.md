# Artista

Generador **local** de imágenes fotorrealistas con un agente que entiende y mejora tu prompt.
Funciona sin internet una vez descargado el modelo de imagen. Android, Windows y Linux.

> Estado: **beta pública**. Descárgala en [Releases](https://github.com/JosebaMuro/artista/releases).

## Cómo funciona

1. Escribes lo que quieres ver, en cualquier idioma.
2. El **agente de prompt** (Qwen3.5-0.8B, incluido en la app, corre con llama.cpp) lo traduce y lo
   reescribe en el estilo que mejor entiende el modelo elegido, elige el formato y un prompt negativo.
   Puedes ver y editar el resultado antes de generar.
3. **stable-diffusion.cpp** genera la imagen en tu GPU/NPU, o en la CPU si no hay aceleración.

## Modelos

Solo los modelos de imagen se descargan desde la app (Hugging Face, con verificación SHA-256):

| Nivel | Modelo | Tamaño | Dónde |
|---|---|---|---|
| Ligero | Realistic Vision 6 (SD 1.5) + TAESD, 512 px | 1,6 GB | Móviles de 3–5 GB o CPU antiguas |
| Rápido | Realistic Vision 6 Hyper (SD 1.5), 512 px | 1,6 GB | Cualquier móvil o PC |
| Calidad | RealVisXL 5 Lightning (SDXL), 1024 px | 2,8 GB | Móviles con 12 GB+ y PC |
| Máximo | Z-Image-Turbo (DiT 6B), 1024 px | 6,7 GB | PC con GPU; móvil experimental |
| Máximo NPU | Z-Image-Turbo FP8 en NPU Hexagon, 1024 px | 8,8 GB | Snapdragon 8 Elite o posterior |
| Máximo NPU | Z-Image-Turbo W4A4 en NPU Hexagon, 1024 px | 5,9 GB | Snapdragon 8 Gen 2 / 8 Gen 3 / 8s Gen 3 |

La lista se adapta al dispositivo: cada móvil solo ve los niveles que su hardware puede ejecutar
(ver [docs/ANDROID_COMPAT.md](docs/ANDROID_COMPAT.md)).

## Aceleración por hardware

Artista detecta el hardware al arrancar (`sd-cli --list-devices`) y prueba los backends en orden;
si uno falla, o devuelve una imagen negra por un driver defectuoso, pasa al siguiente y recuerda el que funcionó.

| Plataforma | Orden automático |
|---|---|
| Android Snapdragon 8 Gen 2+ con nivel «Máximo NPU» | NPU Hexagon → OpenCL → Vulkan → CPU |
| Android Snapdragon (Adreno) | OpenCL → Vulkan → CPU |
| Android Tensor, MediaTek, Exynos, Unisoc (Mali, Immortalis, Xclipse, PowerVR) | Vulkan → CPU |
| Android con CPU ARMv8.0 (Cortex-A53/A73) | CPU (motor compatible) |
| Windows / Linux | Vulkan (NVIDIA, AMD, Intel, APU) → CPU |

## Compilar

Todo lo compila GitHub Actions (`.github/workflows/build.yml`): motores nativos para Android
(NDK, Vulkan / OpenCL+Hexagon), Windows (MSVC + Vulkan SDK) y Linux, el APK y los paquetes de escritorio.
Las versiones de los motores están fijadas en `native/versions.env`.

Local (núcleo y tests): `./gradlew -Partista.desktop=false :core:test`

## Estructura

- `core/` lógica común en Kotlin/JVM: catálogo, descargas, detección de hardware, agente de prompt, motor.
- `ui-shared/` interfaz Compose compartida por Android y escritorio.
- `android/`, `desktop/` arranque y particularidades de cada plataforma.
- `native/` scripts que compilan stable-diffusion.cpp y llama.cpp.

## Licencias

Código de Artista: MIT. Motores: stable-diffusion.cpp, su fork para Snapdragon de happyyzy y llama.cpp (MIT). Cada modelo tiene su licencia,
indicada en la pantalla Modelos (CreativeML OpenRAIL-M / OpenRAIL++-M, Apache 2.0).
