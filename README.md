# Temp. Netatmo

App Android que muestra en la barra de notificaciones la temperatura de la estación
meteorológica pública Netatmo más cercana a tu ubicación. El número aparece como
icono en la barra de estado y, al desplegar, ves distancia, calle y hora del dato.

## Compilar el APK

**Opción A, GitHub (sin instalar nada):**
1. Crea un repositorio en GitHub y sube el contenido de esta carpeta (incluida `.github`).
2. Ve a la pestaña *Actions*: el workflow "Compilar APK" se ejecuta solo (unos 3–4 min).
3. Abre la ejecución y descarga el artefacto `NetatmoTemp-apk` (un .zip con el .apk).

**Opción B, Android Studio:** abre la carpeta y pulsa *Build › Build APK(s)*.

## Configurar

La API de Netatmo exige una cuenta de desarrollador (gratis):
1. En https://dev.netatmo.com/apps crea una app y copia *client ID* y *client secret*.
2. En *Token generator* elige el ámbito `read_station` y genera un token; copia el *refresh token*.
3. Instala el APK (permite "orígenes desconocidos"), pega los tres datos y pulsa *Guardar e iniciar*.

La app renueva el token sola. Requiere Android 8.0 o superior.
