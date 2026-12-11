# minecraft-codev
A Gradle plugin that allows generating Minecraft Jars, along with remapping, access widening and everything else needed to enable mod development

## SettingDust fork

This fork isolates mixin pre-application, supports ordered strip records and can weave Java 25 bytecode. It also tracks identities from multiple sources when gathering includes. See the [mixin pre-application specification](docs/spec/mixin-preapplication.md) for the processing rules.

Access widening and remapping cache complete output JARs. On a cache miss they process the current input without reading or writing per-class results. Decompilation still caches source groups across JARs.

To resolve fork releases, add the following entry to `pluginManagement.repositories` in `settings.gradle.kts` for plugins, or to your dependency repositories for library artifacts. Keep your existing repositories for other dependencies.

```kotlin
maven("https://settingdust-maven.web.app/maven/")
```

Full readme WIP, used in [cloche](https://github.com/terrarium-earth/cloche)

[Mixin pre-application Spec](docs/spec/mixin-preapplication.md)
