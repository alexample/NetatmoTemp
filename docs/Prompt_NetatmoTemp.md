Quiero que me construyas desde cero una app Android llamada **NetatmoTemp** y que me des el APK listo para instalar. Trabaja en un repositorio de GitHub mío (te lo daré) y compila con GitHub Actions, publicando el APK en una release "latest" con enlace directo de descarga. Respóndeme siempre en español. Uso un Samsung Galaxy con Android 15 (y otro de pruebas con Android 8).

## Requisitos técnicos
- Java, sin AndroidX, minSdk 26, Gradle 8.x. Sin librerías externas.
- Workflow de GitHub Actions que compile y suba el APK a la release "latest".
- Firma: si existen los secretos ANDROID_KEYSTORE_B64, ANDROID_KEYSTORE_PASSWORD y ANDROID_KEY_ALIAS, firmar siempre con esa clave fija (para poder actualizar sin desinstalar); si no, clave de depuración y aviso en el log. Yo crearé los secretos; no me pidas que pegue claves en el chat.
- Las claves (Netatmo client id/secret/refresh token) se introducen en la propia app, nunca en el código.

## Qué hace
1. **Temperatura de la estación Netatmo más cercana** (API pública getpublicdata, OAuth con refresh token). Modos: estación más cercana, media de varias (descartando las que se salgan de la tolerancia) o **estación fija** (por id o coordenadas). Modo movimiento: en coche actualiza cada ~400 m.
2. **Servicio en primer plano** con la temperatura dibujada como icono en la barra de estado y una notificación "única" que también llega al reloj (Galaxy Watch), con imagen tipo pantalla LCD retro.
3. **Fuentes alternativas de datos**, en este orden para cada dato: mi estación → la estación Netatmo más cercana que lo tenga → Open-Meteo (modelo).
   - La **presión** se toma siempre de la estación vecina más cercana con valor plausible (950–1060 hPa), porque mi barómetro falla; mostrar total y diferencia de 24 h solo si la fuente lleva ≥23 h sin cambiar.
   - Con **estación fija**, el viento (velocidad, racha y dirección) siempre de Open-Meteo.
   - Si Netatmo no responde, estimación de Open-Meteo marcada como estimada y **sin guardarla en el histórico**.
4. **Histórico** propio (CSV horario): máximas y mínimas del día solo de la estación actual, lluvia del día/mes/año (estación + Open-Meteo diario como base).
5. **Iconos extra en la barra**: si el viento (racha o medio) supera un umbral (40 km/h por defecto) o la lluvia de la última hora supera otro (2 mm/h), un icono aparte con el símbolo y el valor junto al de la temperatura; desaparece al bajar. Umbrales configurables.
6. **Publicación en X mediante MacroDroid**: la app escribe ficheros en `Descargas/NetatmoTemp/` (GIF + .txt) y copia el texto al portapapeles; MacroDroid los publica. Todo texto ≤280 caracteres contando emojis como 2. Los GIF con al menos 2 fotogramas (X rechaza GIF de uno solo) y 900 px de ancho.
7. **Informe programado** (cada N minutos) con este formato de "ficha" (usa el signo ° correcto):
   ```
   🕒 |HH:mmH| <icono del tiempo>
   <lugar>
   🌡️ T° |(↗️Δ1h°) ↘️1H |(↘️Δ24°) ↘️24 horas
   Sensación term 🌬️🌡️ X°
   💧 H%
   📉 1013.2hPa |(↘️↘️ -3.4hPa) ↘️24H
   🌧️ hoy |(1h) ↘️1H|mes mes|año año|
   💨 viento Km/h dirección

   🔺máx hora / 🔻mín hora
   ```
   Si no cabe en 280, quitar líneas. Nunca mostrar el número de portal ni direcciones exactas del dueño de una estación.
8. **Dos predicciones de texto al día** (07:30 y 15:00, configurables) para Alcorcón con Open-Meteo: madrugada/mañana/tarde/noche, máx/mín, lluvia, viento → `prediccion.txt`.
9. **Avisos de AEMET** vía feed atom de MeteoAlarm (zona ES219 "Metropolitana y Henares", configurable), detalle en español del CAP: si hay aviso nuevo o sube de nivel, generar `alerta.gif` (banda del color del nivel, tipo de fenómeno, horario, descripción, parpadeo) y `alerta.txt`, notificación, y poner el aviso en la cabecera del informe programado.
10. **Copias de seguridad**: dos veces al día (cada 12 h) y con botón manual, exportar preferencias (incluidas las claves) y ficheros internos a `Descargas/NetatmoTemp/copia_NetatmoTemp.zip`, **sobrescribiendo siempre el mismo fichero** (sin crear "(1)"). Al instalar de nuevo, restaurar automáticamente o con selector de archivos.
11. Pantalla de ajustes sencilla (sin AndroidX) con todo lo anterior, registro de actividad visible en la app y botón "Actualizar".

## Forma de trabajar
- Empieza por una versión mínima que compile (temperatura + icono en la barra), dame el enlace del APK y ve añadiendo el resto por partes, subiendo la versión en cada entrega.
- Antes de cada entrega comprueba que el build de Actions termina bien; si falla, corrígelo tú.
- Dime en cada entrega qué cambió y si hace falta desinstalar.
