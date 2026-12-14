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

## Avatares

El sistema de avatares de **Infinito Avatares** (del proyecto 9000 tokens), integrado en la pestaña
**Avatares**:

- Cada avatar es un **paquete Muse**: `avatar.json`, una imagen fija y un clip en bucle por estado
  (despertando, en reposo, pensando, esperando, creando algo, ¡hecho!). El formato es el mismo que el de
  Infinito, así que los paquetes se pueden pasar de una app a otra (Importar / Exportar `.zip`).
- Se crea **describiéndolo** (Artista dibuja el retrato con el modelo elegido) o a partir de cualquier
  imagen: la última generada, una de la galería o un archivo. La animación se hace en local, sin IA.
- **Poses con IA** (opcional): en vez de FreeLLMAPI, Artista dibuja con su propio modelo, por img2img desde
  la imagen fija, las poses de «pensando», «creando algo» y «¡hecho!». Todo sigue siendo local.
- Clips en **MP4 H.264** como Muse en Android (MediaCodec) y en PC si hay `ffmpeg`; si no, en GIF.
- **Editor**: rehacer, cambiar o quitar el clip de cada estado, cambiar la imagen y renombrar.
- El avatar elegido aparece junto al nombre de Artista y cambia de clip según lo que hace la app
  (pensando al mejorar el prompt, creando algo al generar, ¡hecho! al terminar).

## Modelos

Solo los modelos de imagen se descargan desde la app (Hugging Face, con verificación SHA-256):

| Nivel | Modelo | Tamaño | Dónde |
|---|---|---|---|
| Rápido | Realistic Vision 6 Hyper (SD 1.5), 512 px | 1,6 GB | Cualquier móvil o PC |
| Calidad | RealVisXL 5 Lightning (SDXL), 1024 px | 2,8 GB | Móviles con 12 GB+ y PC |
| Máximo | Z-Image-Turbo (DiT 6B), 1024 px | 6,7 GB | PC con GPU; móvil experimental |

## Aceleración por hardware

Artista detecta el hardware al arrancar (`sd-cli --list-devices`) y prueba los backends en orden;
si uno falla pasa al siguiente y recuerda el que funcionó.

| Plataforma | Orden automático |
|---|---|
| Android Snapdragon (Adreno) | OpenCL → Vulkan → CPU · NPU Hexagon manual (experimental) |
| Android Tensor (Mali) / Exynos (Xclipse) | Vulkan → CPU |
| Windows / Linux | Vulkan (NVIDIA, AMD, Intel, APU) → CPU |

## Compilar

Todo lo compila GitHub Actions (`.github/workflows/build.yml`): motores nativos para Android
(NDK, Vulkan / OpenCL+Hexagon), Windows (MSVC + Vulkan SDK) y Linux, el APK y los paquetes de escritorio.
Las versiones de los motores están fijadas en `native/versions.env`.

Local (núcleo y tests): `./gradlew -Partista.desktop=false :core:test`

## Estructura

- `core/` lógica común en Kotlin/JVM: catálogo, descargas, detección de hardware, agente de prompt, motor,
  avatares (`Avatar*.kt`, `GifCodec.kt`).
- `ui-shared/` interfaz Compose compartida por Android y escritorio.
- `android/`, `desktop/` arranque y particularidades de cada plataforma.
- `native/` scripts que compilan stable-diffusion.cpp y llama.cpp.

## Licencias

Código de Artista: MIT. Motores: stable-diffusion.cpp y llama.cpp (MIT). Cada modelo tiene su licencia,
indicada en la pantalla Modelos (CreativeML OpenRAIL-M / OpenRAIL++-M, Apache 2.0).
