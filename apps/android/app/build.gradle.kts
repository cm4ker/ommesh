import groovy.json.JsonGenerator
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

@Suppress("UNCHECKED_CAST")
val repoVersion = (
    JsonSlurper().parseText(
        providers.fileContents(rootProject.layout.projectDirectory.file("../../package.json")).asText.get()
    ) as Map<String, Any>
)["version"] as String
val appVersion = providers.environmentVariable("MESHNET_VERSION").orNull ?: repoVersion
val buildNumberStr = providers.environmentVariable("ANDROID_VERSION_CODE").orNull ?: "1"
val buildNumber = buildNumberStr.toIntOrNull()?.takeIf { it in 1..2_100_000_000 }
    ?: throw GradleException("ANDROID_VERSION_CODE must be an integer from 1 to 2100000000.")
val debugStore = providers.environmentVariable("ANDROID_DEBUG_KEYSTORE_PATH").orNull

val signingProps = Properties().apply {
    val text = providers.fileContents(rootProject.layout.projectDirectory.file("keystore.properties")).asText.orNull
    if (text != null) load(text.reader())
}
fun signingValue(envName: String, propName: String): String? =
    providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(propName)?.takeIf { it.isNotBlank() }

val uploadStore = signingValue("ANDROID_KEYSTORE_PATH", "storeFile")
val uploadStorePassword = signingValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
val uploadAlias = signingValue("ANDROID_KEY_ALIAS", "keyAlias")
val uploadKeyPassword = signingValue("ANDROID_KEY_PASSWORD", "keyPassword")
val uploadSigningParts = listOf(uploadStore, uploadStorePassword, uploadAlias, uploadKeyPassword)
val hasUploadKey = uploadSigningParts.all { it != null }
if (!hasUploadKey && uploadSigningParts.any { it != null }) {
    throw GradleException(
        "Incomplete Android upload keystore configuration: set ANDROID_KEYSTORE_PATH, " +
            "ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD together."
    )
}
val forPlayEnv = providers.environmentVariable("MESHNET_FOR_PLAY").orNull?.trim()?.lowercase()
val forPlay = when (forPlayEnv) {
    "1", "true", "yes" -> true
    "0", "false", "no" -> false
    else -> hasUploadKey
}

val rustOut = layout.buildDirectory.dir("rust").get().asFile
val cliI18nOut = layout.buildDirectory.dir("generated/cli-i18n").get().asFile
val webAssetsOut = layout.buildDirectory.dir("generated/web-assets").get().asFile
val rustAbis = providers.gradleProperty("rustAbis").orNull
    ?.split(",")
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }
    ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val rustProfile = providers.gradleProperty("rustProfile").orNull
    ?.trim()
    ?.lowercase()
    ?.takeIf { it == "debug" || it == "release" }
    ?: "release"
val skipRust = providers.gradleProperty("skipRust").orNull
    ?.equals("true", ignoreCase = true) == true

android {
    namespace = "dev.cm4ker.meshnet.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.cm4ker.meshnet"
        minSdk = 24
        targetSdk = 36
        versionCode = buildNumber
        versionName = appVersion
        buildConfigField("boolean", "FOR_PLAY", forPlay.toString())

        ndk {
            abiFilters.addAll(rustAbis)
        }
    }

    signingConfigs {
        if (!debugStore.isNullOrBlank()) {
            getByName("debug") {
                storeFile = file(debugStore)
            }
        }
        if (hasUploadKey) {
            create("release") {
                storeFile = File(uploadStore!!).let { if (it.isAbsolute) it else rootProject.file(uploadStore) }
                storePassword = uploadStorePassword
                keyAlias = uploadAlias
                keyPassword = uploadKeyPassword
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(File(rustOut, "jniLibs"))
            java.srcDir(File(rustOut, "kotlin"))
            resources.srcDir(cliI18nOut)
            assets.srcDir(webAssetsOut)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildTypes {
        debug {
            isCrunchPngs = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasUploadKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

val rustWorkspace = rootProject.file("../../crates")
val rustCore = File(rustWorkspace, "meshcore-core")
val hostOs = providers.systemProperty("os.name").get().lowercase()
val hostArch = providers.systemProperty("os.arch").get().lowercase()
val jvmRustTarget: String? = when {
    hostOs.contains("win") && (hostArch == "amd64" || hostArch == "x86_64") -> "x86_64-pc-windows-msvc"
    hostOs.contains("win") && (hostArch == "aarch64" || hostArch == "arm64") -> "aarch64-pc-windows-msvc"
    hostOs.contains("mac") && (hostArch == "aarch64" || hostArch == "arm64") -> "aarch64-apple-darwin"
    hostOs.contains("mac") && (hostArch == "amd64" || hostArch == "x86_64") -> "x86_64-apple-darwin"
    hostOs.contains("linux") && (hostArch == "amd64" || hostArch == "x86_64") -> "x86_64-unknown-linux-gnu"
    hostOs.contains("linux") && (hostArch == "aarch64" || hostArch == "arm64") -> "aarch64-unknown-linux-gnu"
    else -> null
}
val rustHostLibDir = if (jvmRustTarget != null) {
    File(rustWorkspace, "target/$jvmRustTarget/debug")
} else {
    File(rustWorkspace, "target/debug")
}

val buildHostRustCore = tasks.register<Exec>("buildHostRustCore") {
    description = "Builds host cdylib of crates/meshcore-core matching the JVM architecture so unit tests run real Rust UniFFI."
    workingDir = rustCore
    inputs.dir(File(rustCore, "src"))
    inputs.dir(File(rustWorkspace, "meshcore-protocol/src"))
    inputs.dir(File(rustWorkspace, "meshcore-domain/src"))
    inputs.dir(File(rustWorkspace, "meshcore-session/src"))
    inputs.files(
        File(rustCore, "Cargo.toml"),
        File(rustWorkspace, "Cargo.toml"),
        File(rustWorkspace, "Cargo.lock")
    )
    val hostLibName = when {
        hostOs.contains("win") -> "meshcore_core.dll"
        hostOs.contains("mac") -> "libmeshcore_core.dylib"
        else -> "libmeshcore_core.so"
    }
    outputs.file(File(rustHostLibDir, hostLibName))
    val args = mutableListOf("cargo", "build", "--locked", "--lib")
    if (jvmRustTarget != null) {
        args.addAll(listOf("--target", jvmRustTarget))
    }
    commandLine(args)
}

val buildRustCore = tasks.register<Exec>("buildRustCore") {
    description = "Builds crates/meshcore-core for Android ABIs via cargo-ndk."
    workingDir = rustCore
    inputs.property("rustAbis", rustAbis.joinToString(","))
    inputs.property("rustProfile", rustProfile)
    inputs.dir(File(rustCore, "src"))
    inputs.dir(File(rustWorkspace, "meshcore-protocol/src"))
    inputs.dir(File(rustWorkspace, "meshcore-domain/src"))
    inputs.dir(File(rustWorkspace, "meshcore-session/src"))
    inputs.files(
        File(rustCore, "Cargo.toml"),
        File(rustWorkspace, "Cargo.toml"),
        File(rustWorkspace, "Cargo.lock")
    )
    outputs.dir(File(rustOut, "jniLibs"))

    val skipRustFlag = skipRust
    val expectedLibs = rustAbis.map { File(rustOut, "jniLibs/$it/libmeshcore_core.so") }
    onlyIf { !skipRustFlag || expectedLibs.any { !it.isFile } }

    val args = mutableListOf("cargo", "ndk")
    for (abi in rustAbis) {
        args.add("-t")
        args.add(abi)
    }
    args.addAll(
        buildList {
            add("--platform")
            add("24")
            add("-o")
            add(File(rustOut, "jniLibs").path)
            add("build")
            if (rustProfile == "release") {
                add("--release")
            }
            add("--locked")
        }
    )
    commandLine(args)
}

val bindRustCore = tasks.register<Exec>("bindRustCore") {
    description = "Generates UniFFI Kotlin bindings from libmeshcore_core.so."
    dependsOn(buildRustCore)
    workingDir = rustCore
    inputs.dir(File(rustOut, "jniLibs"))
    inputs.file(File(rustCore, "uniffi.toml"))
    outputs.dir(File(rustOut, "kotlin"))

    val skipRustFlag = skipRust
    val kotlinBindingsDir = File(rustOut, "kotlin")
    onlyIf {
        if (!skipRustFlag) return@onlyIf true
        val hasBindings = kotlinBindingsDir.isDirectory &&
            kotlinBindingsDir.walkTopDown().any { it.isFile && it.extension == "kt" }
        !hasBindings
    }

    val primaryAbi = if (rustAbis.contains("arm64-v8a")) "arm64-v8a" else rustAbis.first()
    commandLine(
        "cargo", "run", "-q", "--locked", "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
        "generate", "--library", File(rustOut, "jniLibs/$primaryAbi/libmeshcore_core.so").path,
        "--language", "kotlin", "--no-format", "--out-dir", kotlinBindingsDir.path
    )
}

val syncCliI18n = tasks.register("syncCliI18n") {
    description = "Syncs canonical Web i18n JSON bundles (en + ru) from apps/web/src/i18n into Android resources."
    val i18nRoot = rootProject.file("../../apps/web/src/i18n")
    val outDir = File(cliI18nOut, "i18n")
    val langs = listOf("en", "ru")
    val areas = listOf("app", "apps", "chats", "cli", "common", "connect", "contacts", "mesh", "node", "notices", "radio", "tools")
    for (lang in langs) {
        for (area in areas) {
            inputs.file(File(i18nRoot, "$lang/$area.json"))
        }
    }
    outputs.files(
        File(outDir, "en.json"),
        File(outDir, "ru.json"),
        File(outDir, "cli_en.json"),
        File(outDir, "cli_ru.json")
    )
    doLast {
        outDir.mkdirs()
        for (lang in langs) {
            val allMerged = linkedMapOf<String, Any>()
            val cliMerged = linkedMapOf<String, String>()
            for (area in areas) {
                val f = File(i18nRoot, "$lang/$area.json")
                if (!f.exists()) continue
                @Suppress("UNCHECKED_CAST")
                val map = JsonSlurper().parse(f) as Map<String, Any?>
                for ((k, v) in map) {
                    if (v != null) {
                        allMerged["$area.$k"] = v
                    }
                    if (area == "cli" && v is String) {
                        cliMerged["cli.$k"] = v
                    } else if (area == "node" && k.startsWith("cli.") && v is String) {
                        cliMerged["node.$k"] = v
                    }
                }
            }
            File(outDir, "$lang.json").writeText(JsonOutput.toJson(allMerged), Charsets.UTF_8)
            File(outDir, "cli_$lang.json").writeText(JsonOutput.toJson(cliMerged), Charsets.UTF_8)
        }
    }
}

val webRoot = rootProject.file("../../apps/web")

val syncWebBackgrounds = tasks.register("syncWebBackgrounds") {
    description = "Syncs 8 canonical chat background patterns (800px light & dark WebP) into generated/web-assets/backgrounds."
    val srcDir = File(webRoot, "src/backgrounds")
    val outDir = File(webAssetsOut, "backgrounds")
    val patterns = listOf("doodles", "planets", "botanical", "science", "blocks", "expedition", "damask", "confetti")
    val variants = listOf("light", "dark")

    for (pattern in patterns) {
        for (variant in variants) {
            inputs.file(File(srcDir, "$pattern-$variant-800.webp"))
        }
    }
    outputs.dir(outDir)

    doLast {
        outDir.mkdirs()
        val expected = hashSetOf<String>()
        for (pattern in patterns) {
            for (variant in variants) {
                val src = File(srcDir, "$pattern-$variant-800.webp")
                if (!src.isFile) {
                    throw GradleException("Missing web chat background asset: ${src.path}")
                }
                val dstName = "$pattern-$variant.webp"
                expected.add(dstName)
                src.copyTo(File(outDir, dstName), overwrite = true)
            }
        }
        outDir.listFiles()?.forEach { f ->
            if (f.name !in expected) f.deleteRecursively()
        }
    }
}

val syncWebEmoji = tasks.register("syncWebEmoji") {
    description = "Syncs localized emoji search catalogs (en.json, ru.json) into generated/web-assets/emoji."
    val srcDir = File(webRoot, "src/emoji")
    val outDir = File(webAssetsOut, "emoji")
    val langs = listOf("en", "ru")

    for (lang in langs) {
        inputs.file(File(srcDir, "$lang.json"))
    }
    outputs.dir(outDir)

    doLast {
        outDir.mkdirs()
        val expected = hashSetOf<String>()
        for (lang in langs) {
            val src = File(srcDir, "$lang.json")
            if (!src.isFile) {
                throw GradleException("Missing web emoji catalog: ${src.path}")
            }
            val dstName = "$lang.json"
            expected.add(dstName)
            src.copyTo(File(outDir, dstName), overwrite = true)
        }
        outDir.listFiles()?.forEach { f ->
            if (f.name !in expected) f.deleteRecursively()
        }
    }
}

val syncWebInfo = tasks.register("syncWebInfo") {
    description = "Syncs About / People / Privacy / News data and generates sorted news/index.json into generated/web-assets/info."
    val peopleJson = File(webRoot, "src/lib/people.json")
    val peopleDir = File(webRoot, "public/people")
    val privacyHtml = File(webRoot, "public/privacy.html")
    val newsDir = File(webRoot, "src/news")
    val outDir = File(webAssetsOut, "info")

    inputs.file(peopleJson)
    inputs.dir(peopleDir)
    inputs.file(privacyHtml)
    inputs.dir(newsDir)
    outputs.dir(outDir)

    doLast {
        outDir.mkdirs()
        if (!peopleJson.isFile) throw GradleException("Missing ${peopleJson.path}")
        if (!privacyHtml.isFile) throw GradleException("Missing ${privacyHtml.path}")

        peopleJson.copyTo(File(outDir, "people.json"), overwrite = true)
        privacyHtml.copyTo(File(outDir, "privacy.html"), overwrite = true)

        val outPeopleDir = File(outDir, "people")
        outPeopleDir.mkdirs()
        val expectedPeople = hashSetOf<String>()
        peopleDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { src ->
            expectedPeople.add(src.name)
            src.copyTo(File(outPeopleDir, src.name), overwrite = true)
        }
        outPeopleDir.listFiles()?.forEach { f ->
            if (f.name !in expectedPeople) f.deleteRecursively()
        }

        val outNewsDir = File(outDir, "news")
        outNewsDir.mkdirs()
        val semverPattern = Regex("""^(\d+)\.(\d+)\.(\d+)\.json$""")
        val newsFiles = newsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.sortedWith { a, b ->
                val ma = semverPattern.matchEntire(a.name)
                val mb = semverPattern.matchEntire(b.name)
                if (ma != null && mb != null) {
                    val maj = mb.groupValues[1].toInt().compareTo(ma.groupValues[1].toInt())
                    if (maj != 0) return@sortedWith maj
                    val min = mb.groupValues[2].toInt().compareTo(ma.groupValues[2].toInt())
                    if (min != 0) return@sortedWith min
                    mb.groupValues[3].toInt().compareTo(ma.groupValues[3].toInt())
                } else {
                    b.name.compareTo(a.name)
                }
            }
            ?: emptyList()

        val expectedNews = hashSetOf("index.json")
        val indexList = mutableListOf<String>()
        for (src in newsFiles) {
            expectedNews.add(src.name)
            indexList.add(src.name)
            src.copyTo(File(outNewsDir, src.name), overwrite = true)
        }
        val compactJson = JsonGenerator.Options().disableUnicodeEscaping().build()
        File(outNewsDir, "index.json").writeText(compactJson.toJson(indexList), Charsets.UTF_8)

        outNewsDir.listFiles()?.forEach { f ->
            if (f.name !in expectedNews) f.deleteRecursively()
        }
    }
}

val syncWebMiniApps = tasks.register("syncWebMiniApps") {
    description = "Extracts the 4 canonical built-in offline .omapp bundles and emits builtin_index.json into generated/web-assets/miniapps."
    val srcDir = File(webRoot, "src/lib/miniapps")
    val outDir = File(webAssetsOut, "miniapps")
    val bundleFiles = listOf(
        "chessBundle.ts",
        "checkersBundle.ts",
        "battleshipBundle.ts",
        "loraCalcBundle.ts"
    )

    for (bundle in bundleFiles) {
        inputs.file(File(srcDir, bundle))
    }
    outputs.dir(outDir)

    doLast {
        outDir.mkdirs()
        val compactJson = JsonGenerator.Options().disableUnicodeEscaping().build()
        val declMarker = Regex("""export\s+const\s+\w+Package\s*:\s*MiniAppPackage\s*=\s*""")
        val expected = hashSetOf("builtin_index.json")
        val catalogApps = mutableListOf<Map<String, Any?>>()

        for (bundleName in bundleFiles) {
            val src = File(srcDir, bundleName)
            if (!src.isFile) {
                throw GradleException("Missing built-in mini-app bundle: ${src.path}")
            }
            val text = src.readText(Charsets.UTF_8)
            val marker = declMarker.find(text)
                ?: throw GradleException("Could not find MiniAppPackage export in ${src.path}")
            val openBrace = text.indexOf('{', marker.range.last)
            val closeBrace = text.lastIndexOf('}')
            if (openBrace < 0 || closeBrace <= openBrace) {
                throw GradleException("Malformed MiniAppPackage JSON object in ${src.path}")
            }
            val rawObject = text.substring(openBrace, closeBrace + 1)
            @Suppress("UNCHECKED_CAST")
            val pkg = JsonSlurper().parseText(rawObject) as? Map<String, Any?>
                ?: throw GradleException("Failed to parse MiniAppPackage JSON in ${src.path}")

            if (pkg["format"] != "omapp-v1") {
                throw GradleException("Unexpected format in ${src.path}: ${pkg["format"]}")
            }
            @Suppress("UNCHECKED_CAST")
            val manifest = pkg["manifest"] as? Map<String, Any?>
                ?: throw GradleException("Missing manifest in ${src.path}")
            val id = (manifest["id"] as? String)?.trim().orEmpty()
            val html = (pkg["html"] as? String).orEmpty()
            val iconSvg = (pkg["iconSvg"] as? String).orEmpty()
            if (id.isEmpty() || html.isBlank() || !iconSvg.contains("<svg")) {
                throw GradleException("Invalid built-in mini-app package in ${src.path}")
            }

            val omappFileName = "$id.omapp"
            val omappBytes = compactJson.toJson(pkg).toByteArray(Charsets.UTF_8)
            if (omappBytes.size > 512 * 1024) {
                throw GradleException("Built-in mini-app $id exceeds 512 KiB (${omappBytes.size} bytes)")
            }
            val sha256Hex = MessageDigest.getInstance("SHA-256")
                .digest(omappBytes)
                .joinToString("") { "%02x".format(it) }

            expected.add(omappFileName)
            File(outDir, omappFileName).writeBytes(omappBytes)

            val entry = linkedMapOf<String, Any?>(
                "id" to id,
                "appId" to (manifest["appId"] as Number).toInt(),
                "version" to manifest["version"],
                "name" to manifest["name"]
            )
            if (manifest["description"] != null) {
                entry["description"] = manifest["description"]
            }
            entry["author"] = manifest["author"]
            entry["scope"] = manifest["scope"]
            if (manifest["minProtocol"] != null) {
                entry["minProtocol"] = (manifest["minProtocol"] as Number).toInt()
            }
            entry["permissions"] = manifest["permissions"]
            entry["verified"] = true
            entry["sizeBytes"] = omappBytes.size
            entry["sha256"] = sha256Hex
            entry["iconSvg"] = iconSvg
            entry["file"] = omappFileName
            catalogApps.add(entry)
        }

        val indexDoc = linkedMapOf<String, Any>(
            "schema" to 1,
            "updatedAt" to "",
            "apps" to catalogApps
        )
        File(outDir, "builtin_index.json").writeText(compactJson.toJson(indexDoc), Charsets.UTF_8)

        outDir.listFiles()?.forEach { f ->
            if (f.name !in expected) f.deleteRecursively()
        }
    }
}

val syncWebAssets = tasks.register("syncWebAssets") {
    description = "Syncs all canonical Web assets (backgrounds, emoji, info/news/people, offline mini-apps) into Android assets."
    dependsOn(syncWebBackgrounds, syncWebEmoji, syncWebInfo, syncWebMiniApps)
}

tasks.named("preBuild") {
    dependsOn(bindRustCore, syncCliI18n, syncWebAssets)
}

tasks.withType<Test>().configureEach {
    dependsOn(buildHostRustCore, bindRustCore, syncCliI18n, syncWebAssets)
    systemProperty("jna.library.path", rustHostLibDir.absolutePath)
    systemProperty("ommesh.webAssetsDir", webAssetsOut.absolutePath)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // JNA runtime required by UniFFI Kotlin bindings (AAR for Android, JAR for host JVM tests)
    implementation("net.java.dev.jna:jna:5.17.0@aar")

    testImplementation("net.java.dev.jna:jna:5.17.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
