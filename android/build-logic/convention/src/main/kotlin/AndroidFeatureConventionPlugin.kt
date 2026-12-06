import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/** A feature module: Compose UI on top of the core modules. */
class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("rc.android.library")
        pluginManager.apply("rc.android.compose")

        dependencies {
            add("implementation", project(":core:protocol"))
            add("implementation", project(":core:ui"))
        }
    }
}
