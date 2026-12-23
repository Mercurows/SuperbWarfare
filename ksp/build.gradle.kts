plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.0.0"
    id("com.google.devtools.ksp") version "2.0.0-1.0.24"
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.google.devtools.ksp:symbol-processing-api:2.0.0-1.0.24")
}

// 暴露未打包的编译与资源目录供主模块消费，避免 Windows 下 KotlinCompileDaemon 长期占用 ksp.jar 句柄。
val unpackedClasses by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}

val unpackedRuntime by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
    extendsFrom(configurations.implementation.get(), configurations.runtimeOnly.get())
}

val kotlinClassesDir = tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlin")
    .flatMap { it.destinationDirectory }
val javaClassesDir = tasks.named<JavaCompile>("compileJava")
    .flatMap { it.destinationDirectory }
val resourcesDir = tasks.named<ProcessResources>("processResources")
    .map { it.destinationDir }

artifacts {
    add(unpackedClasses.name, kotlinClassesDir)
    add(unpackedClasses.name, javaClassesDir)
    add(unpackedRuntime.name, kotlinClassesDir)
    add(unpackedRuntime.name, javaClassesDir)
    add(unpackedRuntime.name, resourcesDir)
}
