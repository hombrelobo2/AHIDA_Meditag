plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.meditag"
    compileSdk = 35

    defaultConfig {
        // Paquete propio: convive en el móvil con la app original MediTag (com.meditag)
        applicationId = "org.ahida.meditag"
        minSdk = 26
        targetSdk = 35
        versionCode = 28
        versionName = "1.13.1"
    }

    // Firma de publicación: la clave privada NO está en el repositorio. En GitHub Actions
    // se reconstruye desde los secretos SIGNING_* (ver .github/workflows/build.yml).
    val releaseKeystore = System.getenv("SIGNING_KEYSTORE_FILE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                // trim(): al pegar un secreto en GitHub es fácil que se cuele un espacio o un salto de línea.
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")?.trim()
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")?.trim()
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")?.trim()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
}

// ---------------------------------------------------------------------------
// Traducciones: i18n/XX.po (formato gettext, como Flask-Babel) -> values-XX/strings.xml
// Se generan en cada compilación; no hace falta Python ni herramientas externas.
// Textos vacíos o marcados «fuzzy» se omiten: la app muestra el castellano.
// ---------------------------------------------------------------------------
abstract class PoToAndroidStrings : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val poDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private fun unescapePo(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                out.append(when (val n = s[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> n }); i += 2
            } else { out.append(c); i++ }
        }
        return out.toString()
    }

    private fun escapeAndroid(s: String): String {
        val sb = StringBuilder()
        s.forEachIndexed { i, c ->
            when (c) {
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\t' -> sb.append("\\t")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '@', '?' -> if (i == 0) sb.append('\\').append(c) else sb.append(c)
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private val placeholder = Regex("%\\d+\\$[sd]")

    @TaskAction
    fun run() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        poDir.get().asFile.listFiles { f -> f.name.endsWith(".po") }?.sortedBy { it.name }?.forEach { po ->
            val lang = po.name.removeSuffix(".po")
            val entries = linkedMapOf<String, String>()
            var cur = mutableMapOf<String, String>()
            var field: String? = null
            var fuzzy = false
            fun close() {
                val key = cur["msgctxt"]; val src = cur["msgid"] ?: ""; val tr = cur["msgstr"] ?: ""
                if (key != null && tr.isNotEmpty() && !fuzzy) {
                    // Seguridad: no aceptar marcadores (%1$d…) que no existan en el original
                    val bad = placeholder.findAll(tr).map { it.value }.toSet() - placeholder.findAll(src).map { it.value }.toSet()
                    if (bad.isEmpty()) entries[key] = tr
                    else logger.warn("i18n: $lang.po «$key» usa marcadores que no están en el original: $bad (se ignora)")
                }
                cur = mutableMapOf(); field = null; fuzzy = false
            }
            po.readLines(Charsets.UTF_8).map { it.trim() }.forEach { line ->
                when {
                    line.isEmpty() -> close()
                    line.startsWith("#,") && "fuzzy" in line -> fuzzy = true
                    line.startsWith("#") -> {}
                    else -> {
                        val m = Regex("^(msgctxt|msgid|msgstr)\\s+\"(.*)\"$").find(line)
                        if (m != null) { field = m.groupValues[1]; cur[field!!] = unescapePo(m.groupValues[2]) }
                        else if (line.startsWith("\"") && line.endsWith("\"") && field != null)
                            cur[field!!] = cur[field!!] + unescapePo(line.substring(1, line.length - 1))
                    }
                }
            }
            close()
            val dir = File(out, "values-$lang").apply { mkdirs() }
            File(dir, "strings.xml").writeText(buildString {
                append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
                append("<!-- GENERADO desde i18n/${po.name}. No editar: edita el .po -->\n<resources>\n")
                entries.forEach { (k, v) ->
                    val fmt = if (k == "date_pattern") " formatted=\"false\"" else ""
                    append("    <string name=\"$k\"$fmt>${escapeAndroid(v)}</string>\n")
                }
                append("</resources>\n")
            }, Charsets.UTF_8)
            logger.lifecycle("i18n: values-$lang ← ${po.name} (${entries.size} textos)")
        }
    }
}

val poToAndroidStrings = tasks.register<PoToAndroidStrings>("poToAndroidStrings") {
    poDir.set(rootProject.layout.projectDirectory.dir("i18n"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(poToAndroidStrings, PoToAndroidStrings::outputDir)
    }
}
