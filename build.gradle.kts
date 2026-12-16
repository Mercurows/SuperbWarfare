import java.time.Instant
import java.util.UUID

plugins {
    eclipse
    idea
    id("net.neoforged.moddev.legacyforge") version "2.0.91"
    id("org.jetbrains.kotlin.jvm") version "2.0.0"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.0"
    id("com.google.devtools.ksp") version "2.0.0-1.0.24"
}

fun getGitCommitHash(): String {
    return runCatching {
        providers.exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
        }.standardOutput.asText.get().trim()
    }.getOrElse { "unknown" }
}

version = "${project.property("mod_version")}-mc${project.property("minecraft_version")}-${getGitCommitHash()}"
group = "com.atsuishio.superbwarfare"

base {
    archivesName.set(project.property("mod_id").toString())
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
}

// 测试用插件 mod（loader test）。它作为"展开目录"参与 dev 加载：
// ModDevGradle 把 mods { } 的每个 source set 转成环境变量
// MOD_CLASSES 中的 <modid>%%<绝对路径> 条目，由 FML 的 ExplodedDirectoryLocator
// 当作普通 mod 文件加载 —— 改 localmod/ 下的 JSON 后无需打包 jar 即可生效。
// 注意：run/mods/ 只接受 .jar，目录形式的 mod 必须走这条路径。
val loaderTest: SourceSet by sourceSets.creating {
    java.srcDir("localmod/sbwloadertest/java")
    kotlin.srcDir("localmod/sbwloadertest/kotlin")
    resources.srcDir("localmod/sbwloadertest/resources")
}

// 99A / multibody opt-in: -ParticulationLevel=true sets SparkCore's articulated Level
// for client, server and gameTestServer runs.
val articulationLevel = providers.gradleProperty("articulationLevel").orNull?.also {
    require(it == "true") { "articulationLevel only accepts true" }
}

legacyForge {
    version = "${project.property("minecraft_version")}-${project.property("forge_version")}"
    parchment {
        minecraftVersion = project.property("minecraft_version").toString()
        mappingsVersion = "2023.08.13"
    }

    mods {
        create(project.property("mod_id").toString()) {
            sourceSet(sourceSets.main.get())
        }
        // 名字需与 localmod/sbwloadertest/resources/META-INF/mods.toml 里的 modId 一致。
        create("sbwloadertest") {
            sourceSet(loaderTest)
        }
    }

    runs {
        configureEach {
            // 需要使用 JetBrains 的 JBR 作为运行时才能发挥作用
            jvmArguments.addAll(
                "-XX:+IgnoreUnrecognizedVMOptions",
                "-XX:+AllowEnhancedClassRedefinition",
                "-Xmx4G"
            )
            gameDirectory = project.file("run")
            systemProperty("forge.logging.markers", "REGISTRIES")
            systemProperty("forge.logging.console.level", "info")
            systemProperty("geckolib.disable_examples", "true")
            systemProperty("mixin.dumpTargetOnFailure", "true")
        }

        create("client") {
            client()
            systemProperty("forge.enabledGameTestNamespaces", project.property("mod_id").toString())
            articulationLevel?.let { systemProperty("spark.physics.articulation.level", it) }
        }

        create("server") {
            server()
            systemProperty("forge.enabledGameTestNamespaces", project.property("mod_id").toString())
            articulationLevel?.let { systemProperty("spark.physics.articulation.level", it) }
        }

        create("gameTestServer") {
            type = "gameTestServer"
            providers.gradleProperty("gameTestRunDirectory").orNull?.let { gameDirectory = project.file(it) }
            systemProperty(
                "forge.enabledGameTestNamespaces",
                providers.gradleProperty("gameTestNamespaces").getOrElse(project.property("mod_id").toString())
            )
            articulationLevel?.let { systemProperty("spark.physics.articulation.level", it) }
            systemProperty("superbwarfare.physics.traceSteps", providers.gradleProperty("physicsTraceSteps").getOrElse("0"))
            providers.gradleProperty("physicsTestGroup").orNull?.let {
                systemProperty("superbwarfare.physics.testGroup", it)
            }
            providers.gradleProperty("physicsTraceClimb").orNull?.let {
                systemProperty("superbwarfare.physics.traceClimb", it)
            }
            systemProperty("spark.physics.terrainTraceUpdates", providers.gradleProperty("terrainTraceUpdates").getOrElse("0"))
            systemProperty("spark.physics.terrainTraceRebuilds", providers.gradleProperty("terrainTraceRebuilds").getOrElse("0"))
            systemProperty("spark.physics.terrainTraceChanges", providers.gradleProperty("terrainTraceChanges").getOrElse("0"))
            providers.gradleProperty("terrainTraceArea").orNull?.let { systemProperty("spark.physics.terrainTraceArea", it) }
            programArguments.addAll("--world", "gametest-${UUID.randomUUID()}")
        }

        create("data") {
            data()
            programArguments.addAll(
                "--mod",
                "superbwarfare",
                "--all",
                "--output",
                file("src/generated/resources/").absolutePath,
                "--existing",
                file("src/main/resources/").absolutePath
            )
        }
    }
}

sourceSets.main.get().resources {
    srcDir("src/generated/resources")
    exclude(".cache/**")
}

repositories {
    providers.gradleProperty("sparkCoreRepository").orNull?.let { path ->
        val directory = file(path)
        require(directory.isDirectory) { "Spark Core repository does not exist: $directory" }
        exclusiveContent {
            forRepository {
                maven {
                    name = "sparkCorePrototype"
                    url = directory.toURI()
                }
            }
            filter { includeVersion("cn.solarmoon", "spark_core", project.property("spark_core_version").toString()) }
        }
    }
    val bundledSparkCoreRepo = file("libs/maven")
    if (bundledSparkCoreRepo.isDirectory) {
        exclusiveContent {
            forRepository {
                maven {
                    name = "bundledSparkCore"
                    url = bundledSparkCoreRepo.toURI()
                }
            }
            filter { includeGroup("cn.solarmoon") }
        }
    }
    mavenLocal()
    mavenCentral()
    flatDir {
        dir("libs")
    }
    flatDir {
        dir("tools/client-test/mods")
    }
    maven {
        url = uri("https://api.modrinth.com/maven")
        content {
            includeGroup("maven.modrinth")
        }
    }
    maven {
        url = uri("https://maven.theillusivec4.top/")
        content {
            includeGroup("top.theillusivec4.curios")
        }
    }
    maven {
        name = "GeckoLib"
        url = uri("https://dl.cloudsmith.io/public/geckolib3/geckolib/maven/")
        content {
            includeGroupByRegex("software\\.bernie.*")
            includeGroup("com.eliotlash.mclib")
        }
    }
    maven {
        name = "Jared's maven"
        url = uri("https://maven.blamejared.com/")
        content {
            includeGroup("mezz.jei")
            includeGroup("vazkii.patchouli")
        }
    }
    maven {
        url = uri("https://maven.shedaniel.me/")
        content {
            includeGroup("me.shedaniel.cloth")
        }
    }
    maven {
        url = uri("https://cursemaven.com")
        content {
            includeGroup("curse.maven")
        }
    }
    maven {
        name = "Kotlin for Forge"
        url = uri("https://thedarkcolour.github.io/KotlinForForge/")
    }
    maven {
        name = "Valkyrien Skies"
        url = uri("https://maven.valkyrienskies.org")
        content {
            includeGroup("org.valkyrienskies.core")
        }
    }
    maven {
        url = uri("https://jitpack.io")
        content {
            includeGroup("com.github.mcmodderanchor")
        }
    }
    maven {
        name = "Sighs Maven"
        url = uri("https://maven.sighs.cc/repository/maven-public/")
    }
}

fun DependencyHandler.jijImplement(dependency: String, maxVersion: String? = null) {
    val (_, _, version) = dependency.split(":")

    val firstVersion = version.split(".")
        .takeWhile { Regex("""^\d+$""").matches(it) }
        .joinToString(".")

    val maximumVersion = maxVersion ?: run {
        val versions = firstVersion.split(".")
        val firstVersionNumber = versions[0].toIntOrNull()
        val firstVersionString = if (firstVersionNumber != null) {
            (firstVersionNumber + 1).toString()
        } else {
            versions[0]
        }

        return@run "$firstVersionString." + versions.drop(1).joinToString(".") { "0" }
    }

    // ModDevGradle 的 mod 配置不传递依赖；所需前置库在 dependencies 中显式声明。
    modImplementation(dependency)
    // 构建使用原来的固定版本，JarJar 元数据仍保留兼容范围，避免扫描范围内的新版。
    configurations.named("jarJar") {
        resolutionStrategy.force(dependency)
    }
    jarJar(dependency) {
        isTransitive = false
        version {
            strictly("[$firstVersion,$maximumVersion)")
            prefer(version)
        }
    }
}

dependencies {
    // Match Minecraft 1.20.1's math library for standalone direct-aim regression checks.
    testImplementation("org.joml:joml:1.10.5")
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("com.maydaymemory:mae:1.1.2") {
        isTransitive = false
    }

    ksp(project(":ksp"))
    compileOnly(project(":ksp"))

    implementation("thedarkcolour:kotlinforforge:4.11.0")

    // SparkCore (Bullet 60Hz multibody physics backend, bundled via Jar-in-Jar)
    val sparkCoreVersion = project.property("spark_core_version").toString()
    val sparkCoreClassifier = providers.gradleProperty("sparkCoreClassifier").orNull
    val sparkCoreNotation = listOfNotNull(
        "cn.solarmoon:spark_core:$sparkCoreVersion",
        sparkCoreClassifier,
    ).joinToString(":")
    modImplementation(sparkCoreNotation) {
        isTransitive = false
    }
    configurations.named("jarJar") {
        resolutionStrategy.force(sparkCoreNotation)
    }
    jarJar(sparkCoreNotation) {
        isTransitive = false
        version {
            strictly("[1.20.1-1.4.8,1.20.2)")
            prefer(sparkCoreVersion)
        }
    }

    // loaderTest 夹具要 import @TestLoaderTarget 注解类：只给编译期可见，
    // 运行期由 superbwarfare 本体提供（它在游戏的 module path 上）。
    add(loaderTest.compileOnlyConfigurationName, sourceSets.main.get().output)

    annotationProcessor("org.spongepowered:mixin:0.8.5:processor")

    jijImplement("top.theillusivec4.curios:curios-forge:5.14.1+1.20.1")

    jijImplement("software.bernie.geckolib:geckolib-forge-1.20.1:4.4.6")
    // GeckoLib 已通过 JarJar 提供 mclib；独立运行时副本会造成同名 JPMS 模块冲突。
    compileOnly("com.eliotlash.mclib:mclib:20")

    // 从ywzj毛来的Rhino
    val rhino = "org.ywzj:rhino:1.8.1-SNAPSHOT"
    implementation(rhino)
    add("additionalRuntimeClasspath", rhino)
    configurations.named("jarJar") {
        resolutionStrategy.force(rhino)
    }
    jarJar(rhino) {
        version {
            strictly("[1.8.0,2.0.0)")
            prefer("1.8.1-SNAPSHOT")
        }
    }

    // SBM
    jijImplement("com.github.mcmodderanchor:simplebedrockmodel:2.6.0-forge-mc1.20.1")
    compileOnly("com.maydaymemory:mae:1.1.2") {
        exclude("com.google.code.findbugs", "jsr305")
        exclude("it.unimi.dsi", "fastutil")
        exclude("org.joml", "joml")
    }

    compileOnly("io.github.llamalad7:mixinextras-common:0.3.6")
    annotationProcessor("io.github.llamalad7:mixinextras-common:0.3.6")
    jijImplement("io.github.llamalad7:mixinextras-forge:0.3.6")

    // AUI
    jijImplement("com.sighs:ApricityUI-forge-1.20.1:1.3.0")

    // LumenFX
    jijImplement("com.kltyton.lumenfx:lumenfx-forge-1.20.1:0.4.7")

    // 可选 mod 依赖（手柄适配统一使用 Controllable，已移除 Controlify）
    val testModDir = layout.projectDirectory.dir("tools/client-test/mods").asFile
    val controllableTest = testModDir.resolve("controllable-forge-1.20.1-0.21.9.jar")
    val frameworkTest = testModDir.resolve("framework-forge-1.20.1-0.8.0.jar")
    val isServerTask = gradle.startParameter.taskNames.any { it.contains("server", ignoreCase = true) }
    val hasLocalControllable = controllableTest.isFile && frameworkTest.isFile
    val clientTestMods = providers.gradleProperty("clientTestMods").map(String::toBoolean).getOrElse(!isServerTask)
    val defaultGamepadMod = when {
        isServerTask || !clientTestMods -> "none"
        hasLocalControllable -> "controllable"
        else -> "none"
    }
    val gamepadMod = providers.gradleProperty("gamepadMod")
        .map { it.trim().lowercase() }
        .getOrElse(defaultGamepadMod)
    require(gamepadMod in setOf("controllable", "none")) {
        "gamepadMod 仅支持 controllable / none，当前值：$gamepadMod"
    }
    if (!isServerTask && gamepadMod == "controllable" && hasLocalControllable) {
        modRuntimeOnly("superbwarfare.test:controllable-forge-1.20.1:0.21.9")
        modRuntimeOnly("superbwarfare.test:framework-forge-1.20.1:0.8.0")
    }
    if (hasLocalControllable) {
        modCompileOnly("superbwarfare.test:controllable-forge-1.20.1:0.21.9")
        modCompileOnly("superbwarfare.test:framework-forge-1.20.1:0.8.0")
    }

    // 加速渲染
    modCompileOnly("curse.maven:accelerated-rendering-1314021:7342975")

    // JEI相关
    modCompileOnly("mezz.jei:jei-${project.property("minecraft_version")}-common-api:${project.property("jei_version")}")
    modCompileOnly("mezz.jei:jei-${project.property("minecraft_version")}-forge-api:${project.property("jei_version")}")
    modRuntimeOnly("mezz.jei:jei-${project.property("minecraft_version")}-forge:${project.property("jei_version")}")

    // 帕秋莉手册
    modCompileOnly("vazkii.patchouli:Patchouli:1.20.1-84-FORGE:api")
    modRuntimeOnly("vazkii.patchouli:Patchouli:1.20.1-84-FORGE")

    // Cloth Config相关
    jijImplement("me.shedaniel.cloth:cloth-config-forge:${project.property("cloth_config_version")}")

    // Jade相关
    modImplementation("curse.maven:jade-324717:${project.property("jade_version")}")

    // 冷汗
    modImplementation("curse.maven:cold-sweat-506194:6503192")

    // 真实相机
    modCompileOnly("curse.maven:real-camera-851574:${project.property("real_camera_id")}")

    // 网络音乐机
    modImplementation("curse.maven:net-music-978569:6838602")

    // 车万女仆
    modImplementation("curse.maven:touhou-little-maid-355044:7510714")

    // KubeJS
    modImplementation("curse.maven:kubejs-238086:5853326")
    modImplementation("curse.maven:architectury-api-419699:5137938")
    modImplementation("curse.maven:rhino-416294:6186971")

    // 测试用mod（仅客户端）
    if (!isServerTask) {
        modRuntimeOnly("curse.maven:oculus-581495:6020952")
        modRuntimeOnly("curse.maven:embeddium-908741:5681725")
    }

    modImplementation("curse.maven:timeless-and-classics-zero-1028108:9454481")
    modImplementation("curse.maven:create-328085:7178761")
    modImplementation("curse.maven:mmmmmmmmmmmm-225738:6237015")
    modImplementation("curse.maven:selene-499980:6249659")
    modImplementation("curse.maven:create-power-loader-936020:6549987")

    // vs（与 valkyrien-skies-258371:7906689 内嵌的 api-1.1.0+cf208d8b56.jar 保持一致）
    compileOnly("org.valkyrienskies.core:api:1.1.0+cf208d8b56") {
        exclude("org.joml", "joml")
    }
    modImplementation("curse.maven:valkyrien-skies-258371:7906689")
    modImplementation("curse.maven:eureka-ships-654384:7979379")
}

mixin {
    add(sourceSets.main.get(), "mixins.superbwarfare.refmap.json")
    config("mixins.superbwarfare.json")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.named<ProcessResources>("processResources") {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    for (namespace in listOf(
        "sbw_physics_right_pivot", "sbw_physics_left_pivot",
        "sbw_physics_forward_seconds", "sbw_physics_reverse_seconds", "sbw_physics_right_seconds",
        "sbw_physics_left_seconds", "sbw_physics_right_pivot_seconds", "sbw_physics_left_pivot_seconds",
        "sbw_physics_brake_seconds", "sbw_physics_coast_seconds", "sbw_physics_closed_belt", "sbw_physics_closed_belt_fast",
        "sbw_physics_closed_belt_maneuvers", "sbw_physics_closed_belt_slope",
        "sbw_physics_long_drive", "sbw_physics_long_soak", "sbw_physics_structure", "sbw_physics_multibody",
        "sbw_physics_animated_belt", "sbw_physics_wheeled", "sbw_physics_air", "sbw_physics_drone", "sbw_physics_all_extra",
        "superbwarfare_physics", "sbw_physics_parked_creep", "sbw_physics_entity_park"
    )) {
        from("src/main/resources/data/superbwarfare/structures/empty.nbt") {
            into("data/$namespace/structures")
        }
    }
    val replaceProperties = mapOf(
        "minecraft_version" to project.property("minecraft_version"),
        "minecraft_version_range" to project.property("minecraft_version_range"),
        "forge_version" to project.property("forge_version"),
        "forge_version_range" to project.property("forge_version_range"),
        "loader_version_range" to project.property("loader_version_range"),
        "mod_id" to project.property("mod_id"),
        "mod_name" to project.property("mod_name"),
        "mod_license" to project.property("mod_license"),
        "mod_version" to project.property("mod_version"),
        "mod_authors" to project.property("mod_authors"),
        "mod_description" to project.property("mod_description")
    )
    inputs.properties(replaceProperties)
    filesMatching(listOf("META-INF/mods.toml", "pack.mcmeta")) {
        expand(replaceProperties)
    }
}

tasks.named<Jar>("jar") {
    from("COPYING", "COPYING.LESSER")

    manifest {
        attributes(
            "Specification-Title" to project.property("mod_id"),
            "Specification-Vendor" to project.property("mod_authors"),
            "Specification-Version" to "1",
            "Implementation-Title" to project.name,
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to project.property("mod_authors"),
            "Implementation-Timestamp" to Instant.now().toString(),
            "MixinConfigs" to "mixins.superbwarfare.json"
        )
    }
}

java {
    withSourcesJar()
}

idea {
    module {
        isDownloadSources = true
        isDownloadJavadoc = true
    }
}

kotlin {
    jvmToolchain(17)
}

// Plain JVM unit tests for the physics, tracked/wheeled/air/drone and gamepad mapping suites.
sourceSets.named("test") {
    compileClasspath += sourceSets.main.get().compileClasspath
    runtimeClasspath += sourceSets.main.get().runtimeClasspath
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    providers.gradleProperty("obliqueRepeats").orNull?.let {
        require(it.toInt() in 1..16) { "obliqueRepeats must be between 1 and 16" }
        systemProperty("sbw.physics.test.obliqueRepeats", it)
    }
    providers.gradleProperty("runtimeTestIterations").orNull?.let {
        require(it.toInt() > 0) { "runtimeTestIterations must be positive" }
        systemProperty("sbw.physics.test.iterations", it)
    }
    providers.gradleProperty("runtimeRowsLibrary").orNull?.let {
        val library = file(it)
        require(library.isFile) { "Runtime row library does not exist: $library" }
        inputs.file(library).withPropertyName("runtimeRowsLibrary").withPathSensitivity(PathSensitivity.NONE)
        systemProperty("spark.physics.rows.library", library.absolutePath)
    }
    providers.gradleProperty("bulletLibrary").orNull?.let {
        val library = file(it)
        require(library.isFile) { "Bullet library does not exist: $library" }
        val hash = providers.gradleProperty("bulletSha256").orNull
            ?: error("Explicit Bullet library requires -PbulletSha256")
        inputs.file(library).withPropertyName("bulletLibrary").withPathSensitivity(PathSensitivity.NONE)
        inputs.property("bulletSha256", hash)
        systemProperty("spark.physics.bullet.library", library.absolutePath)
        systemProperty("spark.physics.bullet.sha256", hash)
    }
    providers.gradleProperty("articulationApiLibrary").orNull?.let {
        val library = file(it)
        require(library.isFile) { "Articulation API library does not exist: $library" }
        val hash = providers.gradleProperty("articulationApiSha256").orNull
            ?: error("Explicit Articulation API library requires -ParticulationApiSha256")
        inputs.file(library).withPropertyName("articulationApiLibrary").withPathSensitivity(PathSensitivity.NONE)
        inputs.property("articulationApiSha256", hash)
        systemProperty("spark.physics.articulation.api.library", library.absolutePath)
        systemProperty("spark.physics.articulation.api.sha256", hash)
    }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}

// Opt-in loaded endpoint experiments share Core's test-only JNI fixture and SBW's terrain/ownership kernel.
val trackedEndpointTest: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + configurations.testRuntimeClasspath.get()
    runtimeClasspath += output + compileClasspath
    providers.gradleProperty("endpointProofSources").orNull?.let { java.srcDir(it) }
}
configurations[trackedEndpointTest.implementationConfigurationName]
    .extendsFrom(configurations.testImplementation.get())
configurations[trackedEndpointTest.runtimeOnlyConfigurationName]
    .extendsFrom(configurations.testRuntimeOnly.get())
tasks.named<JavaCompile>(trackedEndpointTest.compileJavaTaskName) {
    doFirst {
        require(providers.gradleProperty("endpointProofSources").isPresent) {
            "Set -PendpointProofSources to Core's src/nativeExtensionTest/java directory"
        }
    }
}
tasks.register<Test>("trackedEndpointTest") {
    testClassesDirs = trackedEndpointTest.output.classesDirs
    classpath = trackedEndpointTest.runtimeClasspath
    useJUnitPlatform()
    providers.gradleProperty("endpointProofLibrary").orNull?.let {
        inputs.file(it)
            .withPropertyName("endpointProofLibrary")
            .withPathSensitivity(PathSensitivity.NONE)
        systemProperty("spark.physics.endpointProof.library", file(it).absolutePath)
    }
    filter {
        includeTestsMatching("*TrackedCornerExitNativeTest")
        includeTestsMatching("*TrackedTangentLoadedNativeTest")
        includeTestsMatching("*TrackedArticulatedLoadNativeTest")
        includeTestsMatching("*TrackedDualSideLoadNativeTest")
        includeTestsMatching("*TrackedJoinedIntervalsNativeTest")
    }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}

// Upstream pure math & skeleton regression checks
val checkDirectAim by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.turret.DirectAimMathTestKt")
}
tasks.check { dependsOn(checkDirectAim) }

val checkVehicleSkeleton by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    classpath += sourceSets.main.get().compileClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeletonTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) })
}
tasks.check { dependsOn(checkVehicleSkeleton) }

val checkVehicleShotPose by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleShotPoseValidationTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) })
}
tasks.check { dependsOn(checkVehicleShotPose) }

// 保证测试插件 mod 的 classes / processResources 输出在启动前就位
tasks.matching { it.name in listOf("runClient", "runServer", "runData", "runGameTestServer") }
    .configureEach {
        dependsOn(loaderTest.classesTaskName, loaderTest.processResourcesTaskName)
    }
