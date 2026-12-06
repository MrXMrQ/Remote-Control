import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")

        extensions.configure<ApplicationExtension> {
            namespace = Config.APPLICATION_ID
            compileSdk {
                version = release(Config.COMPILE_SDK) { minorApiLevel = Config.COMPILE_SDK_MINOR }
            }
            defaultConfig {
                applicationId = Config.APPLICATION_ID
                minSdk = Config.MIN_SDK
                targetSdk = Config.TARGET_SDK
            }
            compileOptions {
                sourceCompatibility = Config.JAVA
                targetCompatibility = Config.JAVA
            }
        }
    }
}
