import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ktlint)
}

val ktlintPluginId = libs.plugins.ktlint.get().pluginId
val ktlintVersion = libs.versions.ktlint.engine

subprojects {
    apply(plugin = ktlintPluginId)
}

allprojects {
    extensions.configure<KtlintExtension> {
        version.set(ktlintVersion)
    }
}
