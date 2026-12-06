# Fate: Guerra del Santo Grial (NeoForge 1.21.1)

Todo el código del mod está en un único archivo: src/main/java/com/fatemod/FateMod.java

## Generar el .jar
Requisitos: JDK 21.
- IntelliJ IDEA: abre la carpeta como proyecto Gradle y ejecuta la tarea `build`.
- Terminal: `gradlew build` (si no tienes el wrapper, copia `src/`, `build.gradle` y `gradle.properties` dentro del MDK oficial de NeoForge 1.21.1).
El .jar queda en build/libs/ y se copia a la carpeta mods de Minecraft con NeoForge 1.21.1.

## Controles
Z / X = habilidades, C = Noble Phantasm, V = Sello de Comando.

## Comandos (operadores)
/fate servant <artoria|gilgamesh|none>   /fate reset

## Catalizadores (receta sin forma)
- Vaina de Avalon (Artoria): diamante + lingote de oro + fragmento de amatista + redstone
- Muda de Serpiente (Gilgamesh): bloque de oro + esmeralda + perla de ender + redstone
