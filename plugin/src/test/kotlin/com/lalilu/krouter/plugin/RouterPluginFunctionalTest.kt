package com.lalilu.krouter.plugin

import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RouterPluginFunctionalTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun fixture(cycle: Boolean = false): File {
        val directory = temporary.newFolder()
        File(
            directory,
            "settings.gradle",
        ).writeText("rootProject.name = 'fixture'; include 'app', 'left', 'right', 'shared', 'tools', 'testOnly'")
        File(directory, "gradle.properties").writeText("org.gradle.jvmargs=-Xmx768m\norg.gradle.workers.max=2\n")
        File(directory, "build.gradle").writeText(
            """
            plugins { id 'io.github.cy745.KRouter.plugin' }
            ext.targetInjectProjectName = 'app'
            ext.set('krouter.collect.annotations', 'sample.CustomAnnotation')
            tasks.register('verifyRouter') {
                doLast {
                    ['app', 'left', 'right', 'shared'].each { name ->
                        def p = project(':' + name)
                        def args = p.extensions.getByName('ksp').arguments
                        assert args.kRouterType == (name == 'app' ? 'inject' : 'collect')
                        assert args['krouter.collect.annotations'] == 'sample.CustomAnnotation'
                        def processors = p.configurations.getByName('kspJvm').dependencies.findAll {
                            it.group == 'io.github.cy745.KRouter' && it.name == 'compiler'
                        }
                        assert processors.size() == 1 : 'Duplicate or missing processor for ' + name
                    }
                    ['tools', 'testOnly'].each { name ->
                        assert !project(':' + name).plugins.hasPlugin('com.google.devtools.ksp')
                    }
                    println 'ROUTER_CONFIGURATION_VERIFIED'
                }
            }
            """.trimIndent(),
        )
        for (name in listOf("app", "left", "right", "shared", "tools", "testOnly")) {
            val module = File(directory, name).apply { mkdirs() }
            val dependencies =
                when (name) {
                    "app" -> "implementation project(':left'); implementation project(':right')"
                    "left", "right" -> "implementation project(':shared')"
                    "shared" -> if (cycle) "implementation project(':app')" else ""
                    else -> ""
                }
            val tooling =
                if (name == "shared") {
                    """
                configurations.create('swiftPMDependenciesForLockFilesMetadataClasspath')
                configurations.create('swiftPMDependenciesForLockFilesMetadataClasspathDependencies')
                dependencies {
                    add('swiftPMDependenciesForLockFilesMetadataClasspath', project(':app'))
                    add('swiftPMDependenciesForLockFilesMetadataClasspathDependencies', project(':tools'))
                }
            """
                } else {
                    ""
                }
            val test =
                if (name ==
                    "app"
                ) {
                    "kotlin.sourceSets.jvmTest.dependencies { implementation project(':testOnly') }"
                } else {
                    ""
                }
            File(module, "build.gradle").writeText(
                """
                plugins { id 'org.jetbrains.kotlin.multiplatform' }
                kotlin { jvm(); sourceSets.commonMain.dependencies { $dependencies } }
                $tooling
                $test
                """.trimIndent(),
            )
        }
        return directory
    }

    @Test fun `real Gradle lifecycle configures transitive diamond once and ignores SwiftPM and tests`() {
        val result =
            GradleRunner
                .create()
                .withProjectDir(fixture())
                .withPluginClasspath()
                .withArguments("verifyRouter", "--stacktrace", "--no-configuration-cache")
                .build()
        assertTrue(result.output.contains("ROUTER_CONFIGURATION_VERIFIED"))
    }

    @Test fun `real Gradle source cycle fails with actionable path`() {
        val result =
            GradleRunner
                .create()
                .withProjectDir(fixture(cycle = true))
                .withPluginClasspath()
                .withArguments("verifyRouter", "--stacktrace", "--no-configuration-cache")
                .buildAndFail()
        assertTrue(
            result.output.contains(
                "KRouter: circular main-source project dependency: :app -> :left -> :shared -> :app",
            ),
        )
        assertFalse(result.output.contains("StackOverflowError"))
    }
}
