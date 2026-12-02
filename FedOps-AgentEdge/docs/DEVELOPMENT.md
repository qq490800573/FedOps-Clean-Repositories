# Development

SBA uses applicationId `com.example.llamacppondevice`, compile SDK 36, NDK 29.0.13113456 and CMake 3.31.6. HealthCollector uses `com.example.healthcollector`, compile/target SDK 35 and min SDK 26. Both target Java/Kotlin 11. Use an installed compatible JDK/SDK and local SDK configuration. From each application root run `gradlew testDebugUnitTest` and `gradlew assembleDebug` (`./gradlew` on Linux). Keep signing keys outside Git. HealthCollector local.properties.example is a template, not a credential.
