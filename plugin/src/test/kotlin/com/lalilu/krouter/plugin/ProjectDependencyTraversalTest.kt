package com.lalilu.krouter.plugin

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.*
import org.junit.Test

class ProjectDependencyTraversalTest {
    private val root = ProjectBuilder.builder().withName("fixture").build()

    private fun project(name: String): Project =
        ProjectBuilder
            .builder()
            .withParent(root)
            .withName(name)
            .build()

    private fun edge(
        from: Project,
        to: Project,
        bucket: String = "commonMainImplementation",
    ) {
        from.configurations.maybeCreate(bucket)
        from.dependencies.add(bucket, to)
    }

    @Test fun `SwiftPM reverse edges and test-only projects are ignored`() {
        val app = project("app")
        val common = project("common")
        val unrelated = project("unrelated")
        edge(app, common)
        edge(common, app, "swiftPMDependenciesForLockFilesMetadataClasspath")
        edge(common, unrelated, "swiftPMDependenciesForLockFilesMetadataClasspathDependencies")
        edge(app, unrelated, "jvmTestImplementation")
        edge(app, unrelated, "androidDeviceTestImplementation")
        edge(app, unrelated, "testFixturesApi")
        edge(app, unrelated, "kspJvm")
        assertEquals(listOf(":app", ":common"), collectMainSourceProjects(app).map { it.path })
    }

    @Test fun `diamond and duplicate declaration buckets visit shared project once`() {
        val app = project("app")
        val left = project("left")
        val right = project("right")
        val shared = project("shared")
        edge(app, left)
        edge(app, left, "jvmMainApi")
        edge(app, right)
        edge(left, shared)
        edge(right, shared)
        assertEquals(listOf(":app", ":left", ":shared", ":right"), collectMainSourceProjects(app).map { it.path })
    }

    @Test fun `real source cycle reports its path rather than overflowing`() {
        val app = project("app")
        val media = project("media")
        edge(app, media)
        edge(media, app)
        val error = assertThrows(GradleException::class.java) { collectMainSourceProjects(app) }
        assertTrue(error.message!!.contains(":app -> :media -> :app"))
    }

    @Test fun `self dependency is a source cycle`() {
        val app = project("app")
        edge(app, app)
        assertTrue(
            assertThrows(GradleException::class.java) {
                collectMainSourceProjects(app)
            }.message!!.contains(":app -> :app"),
        )
    }

    @Test fun `all production buckets include JVM Android and KMP declarations`() {
        val app = project("app")
        val buckets =
            listOf(
                "api",
                "implementation",
                "compileOnly",
                "runtimeOnly",
                "commonMainApi",
                "jvmMainImplementation",
                "debugImplementation",
                "iosMainCompileOnly",
            )
        buckets.forEachIndexed { index, bucket -> edge(app, project("lib$index"), bucket) }
        assertEquals(buckets.size + 1, collectMainSourceProjects(app).size)
    }

    @Test fun `deep chain does not use the JVM call stack`() {
        val app = project("app")
        var previous = app
        repeat(1000) { index ->
            val next = project("lib$index")
            edge(previous, next)
            previous = next
        }
        assertEquals(1001, collectMainSourceProjects(app).size)
    }
}
