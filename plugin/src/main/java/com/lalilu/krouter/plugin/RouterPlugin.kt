package com.lalilu.krouter.plugin

import com.google.devtools.ksp.gradle.KspExtension
import com.lalilu.krouter.BuildConfig
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class RouterPlugin : Plugin<Project> {
    companion object {
        const val KSP_ID = "com.google.devtools.ksp"
        const val COMPILER_NOTATION =
            "${BuildConfig.pluginGroup}:compiler:${BuildConfig.pluginVersion}"
        const val EXTRA_ANNOTATIONS_PROP = "krouter.collect.annotations"
    }

    override fun apply(target: Project) {
        target.afterEvaluate { _ ->
            val targetInjectProjectName =
                target.extensions.extraProperties
                    .runCatching { get("targetInjectProjectName") }
                    .getOrNull()

            // 若不存在则直接返回
            if (targetInjectProjectName == null) {
                println("Target inject project name not found")
                return@afterEvaluate
            }

            val collectAnnotations =
                target.extensions.extraProperties
                    .runCatching { get(EXTRA_ANNOTATIONS_PROP) }
                    .getOrNull() as? String

            val isInjectProject: (Project) -> Boolean = {
                it.name == targetInjectProjectName
            }

            // 获取需要注入的project
            val targetInjectProject =
                target.takeIf(isInjectProject)
                    ?: target.subprojects.firstOrNull(isInjectProject)

            // 若不存在则直接返回
            if (targetInjectProject == null) {
                println("Target inject project not found")
                return@afterEvaluate
            }

            target.logger.info("KRouter Applied to ${targetInjectProject.name}")

            configureRouterProject(targetInjectProject, "inject", collectAnnotations)
            goThroughProjectDependency(
                root = targetInjectProject,
                doInject = { targetInjectProject != it },
                collectAnnotations = collectAnnotations,
            )
        }
    }
}

fun setUpKSP(project: Project) {
    val isKmpProject =
        runCatching {
            project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        }.getOrNull() != null

    if (isKmpProject) {
        val kmpExtension = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        kmpExtension.kspDependenciesForAllTargets {
            ksp(RouterPlugin.COMPILER_NOTATION)
        }
    } else {
        project.dependencies.add("ksp", RouterPlugin.COMPILER_NOTATION)
    }
}

/** Configure reachable production projects once, discovering edges after each project is evaluated. */
fun goThroughProjectDependency(
    root: Project,
    doInject: (project: Project) -> Boolean = { true },
    collectAnnotations: String? = null,
) {
    val visited = mutableSetOf<String>()
    val pending = ArrayDeque<Project>()

    fun drain() {
        while (pending.isNotEmpty()) {
            val project = pending.removeFirst()
            if (!visited.add(project.path)) continue
            if (doInject(project)) configureRouterProject(project, "collect", collectAnnotations)
            if (project.state.executed) {
                pending.addAll(mainSourceDependencies(project))
            } else {
                project.afterEvaluate {
                    pending.addAll(mainSourceDependencies(project))
                    drain()
                }
            }
        }
    }

    pending.add(root)
    drain()
    // All declarations are now visible. Distinguish shared dependencies from real source cycles.
    root.gradle.projectsEvaluated { collectMainSourceProjects(root) }
}

private fun configureRouterProject(
    project: Project,
    type: String,
    collectAnnotations: String?,
) {
    project.plugins.apply(RouterPlugin.KSP_ID)
    val extension = project.extensions.getByType(KspExtension::class.java)
    extension.arg("kRouterType", type)
    if (collectAnnotations != null) extension.arg(RouterPlugin.EXTRA_ANNOTATIONS_PROP, collectAnnotations)
    if (project.state.executed) {
        setUpKSP(project)
    } else {
        project.afterEvaluate { setUpKSP(project) }
    }
}

/** Read declared source dependency buckets; never resolve tooling or test classpaths. */
internal fun mainSourceDependencies(project: Project): List<Project> =
    project.configurations
        .filter { configuration ->
            val name = configuration.name
            !name.startsWith("test", ignoreCase = true) &&
                !name.contains("Test") &&
                listOf("api", "implementation", "compileOnly", "runtimeOnly")
                    .any { name.endsWith(it, ignoreCase = true) }
        }.flatMap { it.dependencies.withType(ProjectDependency::class.java) }
        .mapNotNull { project.rootProject.findProject(it.path) }
        .distinctBy { it.path }
        .sortedBy { it.path }

/** Iterative DFS: diamonds visit once, true source cycles fail with the entire cycle path. */
internal fun collectMainSourceProjects(root: Project): List<Project> {
    val complete = mutableSetOf<String>()
    val active = linkedSetOf<String>()
    val projects = mutableListOf<Project>()
    val stack = ArrayDeque<Pair<Project, Boolean>>()
    stack.addLast(root to false)
    while (stack.isNotEmpty()) {
        val (project, leaving) = stack.removeLast()
        if (leaving) {
            active.remove(project.path)
            complete.add(project.path)
            continue
        }
        if (project.path in complete) continue
        if (!active.add(project.path)) {
            val cycle = active.dropWhile { it != project.path } + project.path
            throw org.gradle.api.GradleException(
                "KRouter: circular main-source project dependency: ${cycle.joinToString(" -> ")}",
            )
        }
        projects.add(project)
        stack.addLast(project to true)
        mainSourceDependencies(project).asReversed().forEach { stack.addLast(it to false) }
    }
    return projects
}
