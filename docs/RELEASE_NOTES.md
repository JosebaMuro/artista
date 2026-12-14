**Beta pública de Artista.** Generador local de imágenes fotorrealistas con agente de prompt.

### Descargas
- **Android** (arm64, Android 12+): `Artista-…-android-arm64.apk`. Instálalo permitiendo "orígenes desconocidos".
- **Windows** (x64): `Artista-…-windows-x64.zip`. Descomprime y ejecuta `Artista\Artista.exe`.
- **Linux** (x64): `Artista-…-linux-x64.tar.gz`. Descomprime y ejecuta `Artista/bin/Artista`.

El agente de prompt y los motores van incluidos. Al abrir la app, ve a **Modelos** y descarga uno
(Rápido 1,6 GB, Calidad 2,8 GB, Máximo 6,7 GB).

### Novedad: avatares (Infinito Avatares)
Pestaña **Avatares**: crea un avatar animado describiéndolo o desde una imagen, con un clip por estado
que cambia según lo que hace Artista. Importa y exporta paquetes Muse compatibles con Infinito Avatares.

### Qué probar
1. Genera con el modelo recomendado y anota el tiempo que aparece bajo la imagen.
2. En **Ajustes → Acelerador**, mira qué backends aparecen (Vulkan, OpenCL, NPU, CPU).
3. Si algo falla, **Ajustes → Copiar diagnóstico** y pégalo en un [issue](https://github.com/JosebaMuro/artista/issues).

### Limitaciones conocidas
- La NPU Hexagon (Snapdragon) es experimental y solo se usa si la eliges a mano.
- En Pixel (Tensor) y Exynos se usa la GPU por Vulkan; no hay NPU accesible para apps en esos chips.
- El nivel Máximo en móvil es experimental (necesita 12 GB+ de RAM).
- Los archivos no están firmados para Windows SmartScreen: pulsa "Más información → Ejecutar de todas formas".
