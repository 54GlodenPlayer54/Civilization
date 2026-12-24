# Contributing

Bug reports, translations and pull requests are all welcome, big or small.

## Reporting a bug

Open an [issue](../../issues) with the mod version, the NeoForge version, the list of other mods, what you did and what happened. For a crash, attach the file from `crash-reports/` or `logs/latest.log`.

## Building

You need JDK 21.

```sh
./gradlew build                      # build/libs/civilization-<version>.jar
./gradlew runClient                  # game without Cobblemon
./gradlew runClient -PwithCobblemon  # game with Cobblemon
./gradlew runServer                  # accept the EULA in run/eula.txt first
```

Versions are set in `gradle.properties`. The mod metadata reads them from there.

## Code

- The core never references a Cobblemon class directly. Everything goes through the `Companion` interface; only the classes loaded behind it may import Cobblemon.
- Residents never teleport. Movement goes through `Walking` and `Pathfinder`.
- Residents only take items from a container they are standing next to (`Errands`).
- Resident speech uses speech bubbles (`Speech`), not chat.

## Translations

Language files are in `src/main/resources/assets/civilization/lang`. Copy `en_us.json`, rename it to your language code and translate the values. Keep the keys and the `%s` placeholders.

## Blueprints, models and textures

The scripts in `tools/` write the blueprints, block models and textures into `src/main/resources`. Change the script and run it again instead of editing the files by hand. They need Python 3 with Pillow and NumPy.
