import org.slf4j.event.Level

plugins {
    idea
    id("java-library")
    id("maven-publish")
    id("net.neoforged.moddev") version "2.0.80"
    id("org.jetbrains.kotlin.jvm") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.20"

    id("com.google.devtools.ksp") version "2.1.20-2.0.1"
}

tasks.named<Wrapper>("wrapper") {
    // Define wrapper values here so as to not have to always do so when updating gradlew.properties.
    // Switching this to Wrapper.DistributionType.ALL will download the full gradle sources that comes with
    // documentation attached on cursor hover of gradle classes and methods. However, this comes with increased
    // file size for Gradle. If you do switch this to ALL, run the Gradle wrapper task twice afterwards.
    // (Verify by checking gradle/wrapper/gradle-wrapper.properties to see if distributionUrl now points to `-all`)
    distributionType = Wrapper.DistributionType.BIN
}

version = "${project.property("mod_version")}-mc${project.property("minecraft_version")}"
group = "com.atsuishio.superbwarfare"

repositories {
    mavenLocal()
    mavenCentral()
    maven {
        url = uri("https://raw.githubusercontent.com/Fuzss/modresources/main/maven/")
    }
    maven {
        url = uri("https://maven.createmod.net")
    }
    flatDir {
        dir("libs")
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
        name = "Modrinth"
        url = uri("https://api.modrinth.com/maven")
        content {
            includeGroup("maven.modrinth")
        }
    }
    maven {
        url = uri("https://maven.ryanhcode.dev/releases")
    }
    maven {
        name = "Kotlin for Forge"
        url = uri("https://thedarkcolour.github.io/KotlinForForge/")
        content {
            includeGroup("thedarkcolour")
        }
    }
    maven {
        url = uri("https://jitpack.io")
        content {
            includeGroup("com.github.mcmodderanchor")
        }
    }
    maven {
        url = uri("https://maven.sighs.cc/repository/maven-public/")
    }
}

base {
    archivesName.set(project.property("mod_id") as String)
}

// Mojang ships Java 21 to end users starting in 1.20.5, so mods should target Java 21.
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
    // Don't use withSourcesJar() — sourcesJar is created manually below
    // and wired only into publishing, not build (saves ~46s)
}

// Sources JAR — only built during publishing, not during dev build/runClient
val sourcesJar by tasks.registering(Jar::class) {
    archiveClassifier.set("sources")
    from(sourceSets.main.get().allSource)
    group = "build"
}

// 测试用插件 mod（loader test）。它作为"展开目录"参与 dev 加载：
// MDG 把 mods { } 里的每个 source set 转成 -Dfml.modFolders=<modid>%%<绝对路径>，
// 由 NeoForge 的 UserdevLocator 当作普通 mod 文件加载 —— 改 localmod/ 下的
// JSON 后无需打包 jar 即可生效。
// 注意：run/mods/ 只接受 .jar，目录形式的 mod 必须走这条路径。
val loaderTest: SourceSet by sourceSets.creating {
    java.srcDir("localmod/sbwloadertest/java")
    kotlin.srcDir("localmod/sbwloadertest/kotlin")
    resources.srcDir("localmod/sbwloadertest/resources")
}

neoForge {
    // Specify the version of NeoForge to use.
    version = project.property("neo_version") as String

    parchment {
        mappingsVersion = project.property("parchment_mappings_version") as String
        minecraftVersion = project.property("parchment_minecraft_version") as String
    }

    // This line is optional. Access Transformers are automatically detected
//    accessTransformers = files("src/main/resources/META-INF/accesstransformer.cfg")

    // Default run configurations.
    // These can be tweaked, removed, or duplicated as needed.
    runs {
        create("client").apply {
            client()

            // Comma-separated list of namespaces to load gametests from. Empty = all namespaces.
            systemProperty("neoforge.enabledGameTestNamespaces", project.property("mod_id") as String)
        }

        create("server").apply {
            server()
            programArgument("--nogui")
            systemProperty("neoforge.enabledGameTestNamespaces", project.property("mod_id") as String)
        }

        // This run config launches GameTestServer and runs all registered gametests, then exits.
        // By default, the server will crash when no gametests are provided.
        // The gametest system is also enabled by default for other run configs under the /test command.
        create("gameTestServer").apply {
            type = "gameTestServer"
            systemProperty("neoforge.enabledGameTestNamespaces", project.property("mod_id") as String)
        }

        create("data").apply {
            data()

            // example of overriding the workingDirectory set in configureEach above, uncomment if you want to use it
            // gameDirectory = project.file('run-data')

            // Specify the modid for data generation, where to output the resulting resource, and where to look for existing resources.
            programArguments.addAll(
                "--mod",
                project.property("mod_id") as String,
                "--all",
                "--output",
                file("src/generated/resources/").absolutePath,
                "--existing",
                file("src/main/resources/").absolutePath
            )
        }

        // applies to all the run configs above
        configureEach {
            jvmArguments = listOf(
                "-XX:+IgnoreUnrecognizedVMOptions",
                "-XX:+AllowEnhancedClassRedefinition"
            )

            // Recommended logging data for a userdev environment
            // The markers can be added/remove as needed separated by commas.
            // "SCAN": For mods scan.
            // "REGISTRIES": For firing of registry events.
            // "REGISTRYDUMP": For getting the contents of all registries.
            systemProperty("forge.logging.markers", "REGISTRIES")

            // Recommended logging level for the console
            // You can set various levels here.
            // Please read: https://stackoverflow.com/questions/2031163/when-to-use-the-different-log-levels
            logLevel = Level.DEBUG
        }
    }

    mods {
        // define mod <-> source bindings
        // these are used to tell the game which sources are for which mod
        // mostly optional in a single mod project
        // but multi mod projects should define one per mod
        create(project.property("mod_id") as String).apply {
            sourceSet(sourceSets.main.get())
        }

        // 测试插件：名字即 modId，需与
        // localmod/sbwloadertest/resources/META-INF/neoforge.mods.toml 里的 modId 一致。
        create("sbwloadertest").apply {
            sourceSet(loaderTest)
        }
    }
}

// Include resources generated by data generators.
sourceSets.main.get().resources {
    srcDir("src/generated/resources")
}

// Sets up a dependency configuration called 'localRuntime'.
// This configuration should be used instead of 'runtimeOnly' to declare
// a dependency that will be present for runtime testing but that is
// "optional", meaning it will not be pulled by dependents of this mod.
configurations {
    create("localRuntime")
    getByName("runtimeClasspath").extendsFrom(getByName("localRuntime"))
}

fun DependencyHandler.jijImplement(dependency: String, maxVersion: String? = null) {
    val (group, name, version) = dependency.split(":")

    val maximumVersion = maxVersion ?: run {
        val versions = version.split(".")
        val firstVersionNumber = versions[0].toIntOrNull()
        val firstVersion = if (firstVersionNumber != null) {
            (firstVersionNumber + 1).toString()
        } else {
            versions[0]
        }

        return@run "$firstVersion." + versions.drop(1).joinToString(".") {
            it.replace(Regex("""^\d+"""), "0")
        }
    }

//    println("$name [$version,$maximumVersion)")

    val dependencyImpl = implementation(group = group, name = name, version = version)
    jarJar(dependencyImpl) {
        version {
            strictly("[$version,$maximumVersion)")
            prefer(version)
        }
    }
}

dependencies {
    // Match Minecraft 1.21.1's math library for standalone direct-aim regression checks.
    testImplementation("org.joml:joml:1.10.5")
    testImplementation("com.google.code.gson:gson:2.10.1")

    ksp(project(":ksp"))
    compileOnly(project(":ksp"))

    implementation("thedarkcolour:kotlinforforge-neoforge:5.10.0")

    // loaderTest 夹具要 import @LoaderTest 注解类：只给编译期可见，
    // 运行期由 superbwarfare 本体提供（它在游戏的 module path 上）。
    add(loaderTest.compileOnlyConfigurationName, sourceSets.main.get().output)

    jijImplement("software.bernie.geckolib:geckolib-neoforge-1.21.1:4.7.5")

    // curios
    jijImplement("top.theillusivec4.curios:curios-neoforge:9.2.0+1.21.1")

    // 从ywzj毛来的Rhino
    add("additionalRuntimeClasspath", "org.ywzj:rhino:1.8.1-SNAPSHOT")
    jijImplement("org.ywzj:rhino:1.8.1-SNAPSHOT")

    // SBM
    jijImplement("com.github.mcmodderanchor:simplebedrockmodel:2.6.0-neoforge-mc1.21.1")
    compileOnly("com.maydaymemory:mae:1.1.2") {
        exclude("com.google.code.findbugs", "jsr305")
        exclude("it.unimi.dsi", "fastutil")
        exclude("org.joml", "joml")
    }

    // ponder
    jijImplement("net.createmod.ponder:ponder-neoforge:${project.property("ponder_version")}+mc${project.property("minecraft_version")}")

    // 飞轮
    jijImplement("dev.engine-room.flywheel:flywheel-neoforge-${project.property("minecraft_version")}:${project.property("flywheel_version")}")

    // Cloth Config
    jijImplement("me.shedaniel.cloth:cloth-config-neoforge:${project.property("cloth_config_version")}")

    // AUI
    jijImplement("com.sighs:ApricityUI-neoforge-1.21.1:1.3.0")

    // 可选mod依赖
    compileOnly("mezz.jei:jei-1.21.1-common-api:${project.property("jei_version")}")
    compileOnly("mezz.jei:jei-1.21.1-neoforge-api:${project.property("jei_version")}")
    runtimeOnly("mezz.jei:jei-${project.property("minecraft_version")}-neoforge:${project.property("jei_version")}")
    implementation("curse.maven:jade-324717:6291517")

    compileOnly("curse.maven:accelerated-rendering-1314021:8448200")

    // 帕秋莉手册
//    compileOnly("curse.maven:patchouli-306770:6164617")
//    runtimeOnly("curse.maven:patchouli-306770:6164617")

    // Kubejs
    implementation("curse.maven:kubejs-238086:7278501")
    implementation("curse.maven:rhino-416294:7104526")

//    implementation("curse.maven:cupboard-326652:6078150")
//    implementation("curse.maven:connectivity-470193:6229173")

    // 冷汗
    implementation("curse.maven:cold-sweat-506194:6176789")

    // 真实相机
    compileOnly("curse.maven:real-camera-851574:${project.property("real_camera_id")}")

    // 网络音乐机
    implementation("curse.maven:net-music-978569:6838604")

    // 车万女仆
    implementation("curse.maven:touhou-little-maid-355044:7510722")

    // 测试用mod
    implementation("curse.maven:spark-361579:6225208")
    implementation("maven.modrinth:sodium:mc1.21.1-0.6.13-neoforge")
    implementation("curse.maven:timeless-and-classics-zero-1028108:9623169")

    // 这俩是仅客户端mod
    if (!project.gradle.startParameter.taskNames.any { it.contains("runServer") }) {
        runtimeOnly("curse.maven:irisshaders-455508:6661598")
        runtimeOnly("curse.maven:sodium-394468:6382651")
    }

    implementation("curse.maven:create-328085:7963363")
    // Sable
    compileOnly("dev.ryanhcode.sable-companion:sable-companion-common-1.21.1:1.6.0")
    if (!project.gradle.startParameter.taskNames.any { it.contains("runData") }) {
        implementation("curse.maven:sable-1312371:8007005")
        implementation("maven.modrinth:create-aeronautics:1.1.3+mc1.21.1")
    } else {
        compileOnly("curse.maven:sable-1312371:8007005")
        compileOnly("maven.modrinth:create-aeronautics:1.1.3+mc1.21.1")
    }
//    implementation(fg.deobf("curse.maven:mmmmmmmmmmmm-225738:6237015"))
//    implementation(fg.deobf("curse.maven:selene-499980:6249659"))
}

// This block of code expands all declared replace properties in the specified resource targets.
// A missing property will result in an error. Properties are expanded using ${} Groovy notation.
val generateModMetadata = tasks.register<ProcessResources>("generateModMetadata") {
    val replaceProperties = mapOf(
        "minecraft_version" to project.property("minecraft_version"),
        "minecraft_version_range" to project.property("minecraft_version_range"),
        "neo_version" to project.property("neo_version"),
        "neo_version_range" to project.property("neo_version_range"),
        "loader_version_range" to project.property("loader_version_range"),
        "mod_id" to project.property("mod_id"),
        "mod_name" to project.property("mod_name"),
        "mod_license" to project.property("mod_license"),
        "mod_version" to project.property("mod_version"),
        "mod_authors" to project.property("mod_authors"),
        "mod_description" to project.property("mod_description")
    )
    inputs.properties(replaceProperties)
    expand(replaceProperties)
    from("src/main/templates")
    into("build/generated/sources/modMetadata")
}
// Include the output of "generateModMetadata" as an input directory for the build
// this works with both building through Gradle and the IDE.
sourceSets.main.get().resources.srcDir(generateModMetadata)
// To avoid having to run "generateModMetadata" manually, make it run on every project reload
neoForge.ideSyncTask(generateModMetadata)

// Fast development build — compiles code only, skips JAR packaging.
// Serves as the compilation prerequisite for runClient and runServer.
// Workflow: devBuild (check errors) → runClient / runServer (launch game)
tasks.register("devBuild") {
    description = "Fast dev build: compile + resources only, no JAR packaging"
    group = "build"
    dependsOn("classes", "processResources")
}

// Wire devBuild as the compilation step for dev run tasks.
// Since runClient/runServer already depend on classes+processResources transitively,
// this is mostly for explicit ordering — but ensures devBuild stays the single
// compilation entry point for all dev workflows.
tasks.named("runClient") { dependsOn("devBuild") }
tasks.named("runServer") { dependsOn("devBuild") }

// 保证测试插件 mod 的 classes / processResources 输出在启动前就位
// （MDG 会把 source set 的输出目录整体塞进 -Dfml.modFolders）。
tasks.matching { it.name in listOf("runClient", "runServer", "runData", "runGameTestServer") }
    .configureEach {
        dependsOn(loaderTest.classesTaskName, loaderTest.processResourcesTaskName)
    }

// Example configuration to allow publishing using the maven-publish plugin
publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            artifact(sourcesJar)
        }
    }
    repositories {
        maven {
            url = uri(project.projectDir.resolve("repo"))
        }
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8" // Use the UTF-8 charset for Java compilation
}

tasks.processResources {
    from("COPYING", "COPYING.LESSER")
}

// 统一所有 Copy 类任务（processResources / generateModMetadata / jar 等）的过滤字符集。
// filteringCharset 默认取 Gradle daemon JVM 的默认字符集（命令行可能是 GBK，IDEA 里是 UTF-8），
// 环境一换就会让任务输入指纹变化，导致没改文件也触发全量重跑，因此显式固定为 UTF-8。
allprojects {
    tasks.withType<AbstractCopyTask>().configureEach {
        filteringCharset = "UTF-8"
    }
}

tasks.named("createMinecraftArtifacts") {
    dependsOn(tasks.named("generateModMetadata"))
}

// IDEA no longer automatically downloads sources/javadoc jars for dependencies, so we need to explicitly enable the behavior.
idea {
    module {
        isDownloadSources = true
        isDownloadJavadoc = true
    }
}

kotlin {
    jvmToolchain(21)
}

// Pure math regression checks, without bootstrapping Minecraft or a test framework.
val checkDirectAim by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.turret.DirectAimMathTestKt")
}
tasks.check { dependsOn(checkDirectAim) }

val checkVehicleSkeleton by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    // Use the same remapped SBM/MAE dependencies as production; the test rejects client classes.
    classpath += sourceSets.main.get().compileClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeletonTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
tasks.check { dependsOn(checkVehicleSkeleton) }

val checkVehicleShotPose by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleShotPoseValidationTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
tasks.check { dependsOn(checkVehicleShotPose) }

val checkVehicleSeatBone by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath + sourceSets.main.get().compileClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSeatBoneTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
tasks.check { dependsOn(checkVehicleSeatBone) }

val checkVehicleDismountBone by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath + sourceSets.main.get().compileClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleDismountBoneTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
tasks.check { dependsOn(checkVehicleDismountBone) }

val checkVehicleCameraBone by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath + sourceSets.main.get().compileClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleCameraBoneTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
tasks.check { dependsOn(checkVehicleCameraBone) }

val checkVehicleShootPosBone by tasks.registering(JavaExec::class) {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath + sourceSets.main.get().compileClasspath
    mainClass.set("com.atsuishio.superbwarfare.entity.vehicle.model.VehicleShootPosBoneTestKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
tasks.check { dependsOn(checkVehicleShootPosBone) }
