import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")

        extensions.configure<LibraryExtension> {
            namespace = defaultNamespace
            compileSdk {
                version = release(Config.COMPILE_SDK) { minorApiLevel = Config.COMPILE_SDK_MINOR }
            }
            defaultConfig {
                minSdk = Config.MIN_SDK
            }
            compileOptions {
                sourceCompatibility = Config.JAVA
                targetCompatibility = Config.JAVA
            }
        }

        dependencies {
            add("testImplementation", libs.findLibrary("junit").get())
        }

        enforceModuleRules()
    }
}
