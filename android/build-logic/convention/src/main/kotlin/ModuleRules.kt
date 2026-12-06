import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.kotlin.dsl.withType

/**
 * Dependency rules between modules:
 * - :core:* never depends on :feature:* or :app
 * - :feature:* never depends on another :feature:* or :app
 * Only :app wires features together.
 */
internal fun Project.enforceModuleRules() {
    val self = path
    configurations.configureEach {
        val configuration = name
        dependencies.withType<ProjectDependency>().configureEach {
            val target = path
            val allowed = when {
                target == self -> true
                target == ":app" -> false
                target.startsWith(":feature:") -> false
                else -> true
            }
            if (!allowed) {
                throw GradleException(
                    "$self must not depend on $target ($configuration). " +
                        "Features talk to each other only through core modules; :app wires them together."
                )
            }
        }
    }
}
