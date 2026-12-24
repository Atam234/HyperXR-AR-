import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import com.android.build.api.instrumentation.*
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// HyperMagic Clear: a small, separate AR viewer for phones with little memory. No installing
// or patching of other apps, no access to all files; see docs/CLEAR.md.
// Signed with the repository's shared key like the other apps here, so an update installs over an
// older copy. Google Play needs a private key: put clear.storeFile and clear.password (alias
// "clear") in local.properties, which is never in the repository.
val signing = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.hypermagic.clear"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hypermagic.clear"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "1.2.0"
    }

    signingConfigs {
        create("release") {
            val path = signing.getProperty("clear.storeFile")
            storeFile = if (path != null) file(path) else rootProject.file("keystore/hyperxr-debug.jks")
            storePassword = signing.getProperty("clear.password") ?: "android"
            keyAlias = if (path != null) "clear" else "androiddebugkey"
            keyPassword = storePassword
        }
    }

    buildTypes {
        debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }
        release {
            // -PclearX86 adds the emulator's kind, to test exactly what is shipped
            isDebuggable = project.hasProperty("clearX86")
            ndk { abiFilters += listOf("arm64-v8a") + if (project.hasProperty("clearX86")) listOf("x86_64") else emptyList() }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources { noCompress += "task" }
    // smaller to download; Android unpacks it once
    packaging { jniLibs { useLegacyPackaging = true } }

    // find.js: the script that finds a button by its name, the same as in the full app
    sourceSets["main"].assets.srcDir(rootProject.file("app/src/main/assets/pageext"))
    testOptions { unitTests.isReturnDefaultValues = true }
}

// MediaPipe reports usage to Google. This app promises that nothing leaves the phone, so the reporter
// is swapped for MediaPipe's own empty one, and its sending service is left out (see the manifest).
abstract class NoReports : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className == "com.google.mediapipe.tasks.core.logging.TasksStatsLoggerFactory"
    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor = Swap(nextClassVisitor)
    class Swap(next: ClassVisitor) : ClassVisitor(Opcodes.ASM9, next) {
        override fun visitMethod(access: Int, name: String?, descriptor: String?, signature: String?, exceptions: Array<out String>?): MethodVisitor =
            object : MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                override fun visitMethodInsn(op: Int, owner: String, n: String, d: String, itf: Boolean) =
                    super.visitMethodInsn(op, owner.replace("TasksStatsProtoLogger", "TasksStatsDummyLogger"), n, d.replace("TasksStatsProtoLogger", "TasksStatsDummyLogger"), itf)
            }
    }
}
androidComponents.onVariants { v ->
    v.instrumentation.transformClassesWith(NoReports::class.java, InstrumentationScope.ALL) {}
    v.instrumentation.setAsmFramesComputationMode(FramesComputationMode.COPY_FRAMES)
}

// only the hand model of the full app's models
val handModel by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/assets/models")) { include("hand_landmarker.task") }
    into(layout.buildDirectory.dir("handModel/models"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("handModel"))
tasks.matching { (it.name.startsWith("merge") && it.name.endsWith("Assets")) || it.name.contains("lint", true) }.configureEach { dependsOn(handModel) }

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(libs.mediapipe.tasks.vision)
    testImplementation(libs.junit)
}
