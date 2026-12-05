# Diseño: Melanie para Android

## Intención

Convertir el ejemplo Android de `llama.cpp` en una app de chat propia que ejecute un modelo GGUF en el teléfono del usuario, sin depender de un servicio en la nube. El usuario eligió reutilizar la primera ruta: adaptar el ejemplo nativo existente.

## Objetivos

- Crear una app Android nativa en español, con nombre e interfaz propios.
- Permitir importar un archivo GGUF desde el selector de documentos de Android y cargarlo con el motor local que ya usa el ejemplo.
- Mostrar un chat legible, actualizar la respuesta mientras se generan tokens y presentar los estados de carga, generación y error con claridad.
- Permitir iniciar una conversación nueva y cambiar o volver a cargar el modelo sin dejar estado anterior en el motor.
- Mantener modelo y conversaciones en el dispositivo; la primera versión no necesita red.

## Fuera de alcance

- Entrenar un LLM desde cero o ajustar pesos en el teléfono.
- Descargar modelos desde Internet dentro de la app.
- Cuentas, sincronización, búsqueda web, RAG, voz o administración de múltiples conversaciones guardadas.
- Publicar la app en una tienda.

## Enfoques considerados

1. **Adaptar `examples/llama.android` (elegido):** reutiliza la app Kotlin y el módulo nativo existentes, que ya cargan GGUF y transmiten tokens. Reduce trabajo de integración y aprovecha el motor ya presente.
2. **Crear un proyecto Android aparte:** separa mejor la app de la muestra, pero exige configurar de nuevo la integración Gradle/CMake con `llama.cpp` y añade trabajo de mantenimiento.

## Alcance propuesto para la primera versión

- Pantalla de chat en español con mensajes diferenciados, autodesplazamiento y entrada para enviar.
- Estado inicial que invite a elegir un modelo; acción visible para importar/cambiar el GGUF.
- Indicadores de modelo cargando y respuesta generándose, con opción para detener la generación si el motor existente lo permite de forma segura.
- Acción para limpiar la conversación que reinicie también el contexto nativo.
- Tema oscuro sobrio, nombre **Melanie** e icono sencillo, todos fáciles de cambiar después.
- Modelo importado a almacenamiento privado de la app para que `llama.cpp` lo abra mediante una ruta local. El archivo del selector se copia; la app informará del espacio requerido y del progreso.
- Melanie recuerda localmente el último GGUF importado para poder cargarlo al volver a abrir la app.
- Sin historial persistente en esta primera entrega: la conversación vive en la sesión y se elimina al cerrarla o limpiarla. Al cambiar de modelo, la app conserva solo la copia privada del modelo activo; el archivo original del usuario no se modifica.

## Restricciones observadas

- El teléfono detectado es un Vivo V2434, Android 16, ABI `arm64-v8a`, con aproximadamente 7,8 GB de RAM total.
- El ejemplo actual requiere Android API 33 o superior y usa Kotlin, AGP, NDK y CMake configurados en `examples/llama.android`.
- Ya hay modelos GGUF Q4 de 1B y 3B en `~/modelos`. El directorio privado de Termux no es directamente visible para otra app Android; habrá que importar desde una ubicación compartida o copiar primero el archivo a almacenamiento compartido.
- El ejemplo carga cualquier archivo elegido y copia el modelo al espacio privado de la app. El modelo de 1B es el candidato inicial más prudente para este teléfono; el de 3B queda como opción para probar.
- El árbol de trabajo de `llama.cpp` ya tiene un cambio del usuario en `tools/server/server-chat.cpp`; ese archivo debe permanecer intacto.

## Decisiones que quedan al implementador

- Conservar el motor JNI actual y modificar el código de la app salvo que se necesite un ajuste mínimo de API en el módulo `lib` para reiniciar contexto o detener generación de manera segura.
- Mantener el selector de documentos de Android y explicar claramente que los GGUF en el directorio privado de Termux primero deben copiarse a almacenamiento compartido.
- No añadir permisos de red si la app puede operar totalmente en local.
- Mantener los cambios acotados a `examples/llama.android` y no tocar el cambio preexistente del servidor.

## Criterios de aceptación

- La app se instala como una aplicación Android independiente con nombre e icono propios.
- Se puede importar un GGUF, cargarlo y conversar sin conexión.
- La respuesta aparece progresivamente; la interfaz no se bloquea mientras el modelo genera.
- Iniciar una conversación nueva no mezcla el contexto previo.
- Los errores de importación/carga se muestran en español y permiten recuperarse.
- El build Android termina correctamente para `arm64-v8a`.
