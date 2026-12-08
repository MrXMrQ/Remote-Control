import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/** Shared Android settings for all modules. */
internal object Config {
    const val APPLICATION_ID = "de.mrxmrq.remotecontrol"
    const val COMPILE_SDK = 37
    const val COMPILE_SDK_MINOR = 1
    const val TARGET_SDK = 37
    const val MIN_SDK = 29
    val JAVA = JavaVersion.VERSION_17
}

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

/** Namespace from the project path, e.g. :core:protocol -> de.mrxmrq.remotecontrol.core.protocol */
internal val Project.defaultNamespace: String
    get() = Config.APPLICATION_ID + path.replace(':', '.').replace('-', '_')
