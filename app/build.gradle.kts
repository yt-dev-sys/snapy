import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.awt.Color

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
// The CI passes the git tag as -PversionName=1.2.3. Local builds fall back to 1.0.0.
val appVersionName: String = providers.gradleProperty("versionName").getOrElse("1.0.0")
val appVersionCode: Int = Regex("""(\d+)\.(\d+)\.(\d+)""").find(appVersionName)?.destructured
    ?.let { (major, minor, patch) -> major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt() }
    ?: 1

/** Builds the launcher and notification icons from icon/icon.png on every build. */
abstract class GenerateIconsTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceImage: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val backgroundFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private fun draw(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return out
    }

    /** Scales down in halves first, which keeps small icons sharp. */
    private fun scale(src: BufferedImage, w: Int, h: Int): BufferedImage {
        var cur = src
        while (cur.width / 2 >= w && cur.height / 2 >= h) {
            cur = draw(cur, cur.width / 2, cur.height / 2)
        }
        return draw(cur, w, h)
    }

    /** Fits the content, centered, into a square canvas using `fraction` of its size. */
    private fun onCanvas(content: BufferedImage, canvas: Int, fraction: Double): BufferedImage {
        val target = canvas * fraction
        val ratio = min(target / content.width, target / content.height)
        val w = max(1, (content.width * ratio).roundToInt())
        val h = max(1, (content.height * ratio).roundToInt())
        val out = BufferedImage(canvas, canvas, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(scale(content, w, h), (canvas - w) / 2, (canvas - h) / 2, null)
        g.dispose()
        return out
    }

    private fun save(img: BufferedImage, file: File) {
        file.parentFile.mkdirs()
        ImageIO.write(img, "png", file)
    }

    private fun dot(): BufferedImage {
        val out = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillOval(4, 4, 56, 56)
        g.dispose()
        return out
    }

    @TaskAction
    fun generate() {
        val raw = ImageIO.read(sourceImage.get().asFile)
            ?: throw GradleException("icon/icon.png is not a readable image")
        val w = raw.width
        val h = raw.height
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g0 = img.createGraphics()
        g0.drawImage(raw, 0, 0, null)
        g0.dispose()

        // Transparent background, or a picture with its own background?
        val corners = listOf(
            img.getRGB(0, 0), img.getRGB(w - 1, 0),
            img.getRGB(0, h - 1), img.getRGB(w - 1, h - 1)
        )
        val transparent = corners.any { (it ushr 24) < 200 }

        var refR = 0
        var refG = 0
        var refB = 0
        for (c in corners) {
            refR += (c shr 16) and 0xFF
            refG += (c shr 8) and 0xFF
            refB += c and 0xFF
        }
        refR /= 4
        refG /= 4
        refB /= 4

        // Launcher background color
        val custom = backgroundFile.orNull?.asFile?.readText()?.trim()?.removePrefix("#")
        val validCustom = custom != null && custom.length == 6 &&
                custom.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        val bgRgb: Int = when {
            validCustom -> custom!!.toInt(16)
            !transparent -> (refR shl 16) or (refG shl 8) or refB
            else -> 0x08111A
        }

        // White silhouette of the picture (used for notifications and the themed icon)
        val mask = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = img.getRGB(x, y)
                val a = if (transparent) {
                    p ushr 24
                } else {
                    val dr = abs(((p shr 16) and 0xFF) - refR)
                    val dg = abs(((p shr 8) and 0xFF) - refG)
                    val db = abs((p and 0xFF) - refB)
                    val diff = max(dr, max(dg, db))
                    if (diff < 24) 0 else min(255, diff * 4)
                }
                mask.setRGB(x, y, (a shl 24) or 0xFFFFFF)
                if (a > 16) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val hasContent = maxX >= minX && maxY >= minY
        val cropW = maxX - minX + 1
        val cropH = maxY - minY + 1
        val cropImg = if (hasContent) img.getSubimage(minX, minY, cropW, cropH) else img
        val iconMask = if (hasContent) mask.getSubimage(minX, minY, cropW, cropH) else dot()

        val res = outputDir.get().asFile
        res.deleteRecursively()
        res.mkdirs()

        // Launcher foreground: 432 px = 108 dp at xxxhdpi, artwork kept inside the safe zone
        val foreground = if (transparent) onCanvas(cropImg, 432, 0.61) else onCanvas(img, 432, 0.667)
        save(foreground, File(res, "drawable-nodpi/ic_snap_foreground.png"))

        // Single-color layer for Android 13+ themed icons
        save(onCanvas(iconMask, 432, 0.61), File(res, "drawable-nodpi/ic_snap_mono.png"))

        // Notification icons: 24 dp at each density
        val sizes = mapOf("mdpi" to 24, "hdpi" to 36, "xhdpi" to 48, "xxhdpi" to 72, "xxxhdpi" to 96)
        for ((density, px) in sizes) {
            save(onCanvas(iconMask, px, 20.0 / 24), File(res, "drawable-$density/ic_stat_snap.png"))
        }

        File(res, "values").mkdirs()
        File(res, "values/ic_snap_colors.xml").writeText(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                    "<resources>\n" +
                    "    <color name=\"ic_snap_bg\">#%06X</color>\n".format(bgRgb) +
                    "</resources>\n"
        )

        File(res, "mipmap-anydpi").mkdirs()
        File(res, "mipmap-anydpi/ic_snap_launcher.xml").writeText(
            """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_snap_bg" />
    <foreground android:drawable="@drawable/ic_snap_foreground" />
    <monochrome android:drawable="@drawable/ic_snap_mono" />
</adaptive-icon>
"""
        )
    }
}



android {
    namespace = "com.youssef.snap"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.youssef.snap"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName


        ndk {
            abiFilters += listOf("x86_64", "arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (System.getenv("KEYSTORE_PATH") != null)
            signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

}

dependencies {
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation(platform(libs.androidx.compose.bom))
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}


androidComponents {
    onVariants { variant ->
        val taskName = "generate${variant.name.replaceFirstChar { it.uppercase() }}Icons"
        val generate = tasks.register<GenerateIconsTask>(taskName) {
            sourceImage.set(rootProject.layout.projectDirectory.file("icon/icon.png"))
            val bgFile = rootProject.layout.projectDirectory.file("icon/background.txt").asFile
            if (bgFile.exists()) backgroundFile.set(bgFile)
        }
        variant.sources.res?.addGeneratedSourceDirectory(generate, GenerateIconsTask::outputDir)
    }
}
