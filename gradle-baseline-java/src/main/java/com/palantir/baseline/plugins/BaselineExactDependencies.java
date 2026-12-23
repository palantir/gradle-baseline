/*
 * (c) Copyright 2019 Palantir Technologies Inc. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.palantir.baseline.plugins;

import com.palantir.baseline.classindex.ClassIndexPlugin;
import com.palantir.baseline.tasks.CheckImplicitDependenciesParentTask;
import com.palantir.baseline.tasks.CheckImplicitDependenciesTask;
import com.palantir.baseline.tasks.CheckUnusedDependenciesParentTask;
import com.palantir.baseline.tasks.CheckUnusedDependenciesTask;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.commons.lang3.StringUtils;
import org.apache.maven.shared.dependency.analyzer.ClassesPatterns;
import org.apache.maven.shared.dependency.analyzer.DependencyAnalyzer;
import org.apache.maven.shared.dependency.analyzer.DependencyUsage;
import org.apache.maven.shared.dependency.analyzer.asm.ASMDependencyAnalyzer;
import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

/** Validates that java projects declare exactly the dependencies they rely on, no more and no less. */
public final class BaselineExactDependencies implements Plugin<Project> {

    private static final DependencyAnalyzer CLASS_FILE_ANALYZER = new ASMDependencyAnalyzer();

    @Override
    public void apply(Project project) {
        project.getPluginManager().withPlugin("java", plugin -> {
            project.getPluginManager().apply(ClassIndexPlugin.class);
            TaskProvider<CheckUnusedDependenciesParentTask> checkUnusedDependencies =
                    project.getTasks().register("checkUnusedDependencies", CheckUnusedDependenciesParentTask.class);
            TaskProvider<CheckImplicitDependenciesParentTask> checkImplicitDependencies =
                    project.getTasks().register("checkImplicitDependencies", CheckImplicitDependenciesParentTask.class);

            project.getExtensions()
                    .getByType(JavaPluginExtension.class)
                    .getSourceSets()
                    .configureEach(sourceSet ->
                            configureSourceSet(project, sourceSet, checkUnusedDependencies, checkImplicitDependencies));
        });
    }

    @SuppressWarnings("for-rollout:TaskDependsOn")
    private static void configureSourceSet(
            Project project,
            SourceSet sourceSet,
            TaskProvider<CheckUnusedDependenciesParentTask> checkUnusedDependencies,
            TaskProvider<CheckImplicitDependenciesParentTask> checkImplicitDependencies) {
        NamedDomainObjectProvider<Configuration> implementation =
                project.getConfigurations().named(sourceSet.getImplementationConfigurationName());
        NamedDomainObjectProvider<Configuration> compileClasspath =
                project.getConfigurations().named(sourceSet.getCompileClasspathConfigurationName());

        @SuppressWarnings("for-rollout:TaskDependsOn")
        TaskProvider<CheckUnusedDependenciesTask> sourceSetUnusedDependencies = project.getTasks()
                .register(
                        checkUnusedDependenciesNameForSourceSet(sourceSet), CheckUnusedDependenciesTask.class, task -> {
                            task.dependsOn(sourceSet.getClassesTaskName());
                            task.getSourceClasses()
                                    .setFrom(sourceSet.getOutput().getClassesDirs());
                            task.getClasspath().from(compileClasspath.get());
                            task.getBuildFileToEdit().set(buildFileToEdit(project));
                            task.withDeclaredDependenciesFrom(implementation);

                            // ignore intra-project dependencies, which are typically added automatically for things
                            // like test fixtures
                            task.ignore(project.provider(() ->
                                    Set.of(ignoreCoordinate(project.getGroup().toString(), project.getName()))));

                            // this is liberally applied to ease the Java8 -> 11 transition
                            task.ignore("javax.annotation", "javax.annotation-api");

                            // this is typically used instead of junit-jupiter-api to simplify configuration
                            task.ignore("org.junit.jupiter", "junit-jupiter");

                            // pick up ignores configured globally on the parent task
                            task.ignore(checkUnusedDependencies.flatMap(CheckUnusedDependenciesParentTask::getIgnore));
                        });
        checkUnusedDependencies.configure(task -> task.dependsOn(sourceSetUnusedDependencies));
        @SuppressWarnings("for-rollout:TaskDependsOn")
        TaskProvider<CheckImplicitDependenciesTask> sourceSetCheckImplicitDependencies = project.getTasks()
                .register(
                        "checkImplicitDependencies" + StringUtils.capitalize(sourceSet.getName()),
                        CheckImplicitDependenciesTask.class,
                        task -> {
                            task.dependsOn(sourceSet.getClassesTaskName());
                            task.setSourceClasses(sourceSet.getOutput().getClassesDirs());
                            task.getClasspath().from(compileClasspath.get());
                            task.getCheckedProjectPath().set(project.getPath());
                            task.getBuildFileToEdit().set(buildFileToEdit(project));
                            task.suggestionConfigurationName(sourceSet.getImplementationConfigurationName());

                            task.ignore("org.slf4j", "slf4j-api");

                            // pick up ignores configured globally on the parent task
                            task.ignore(
                                    checkImplicitDependencies.flatMap(CheckImplicitDependenciesParentTask::getIgnore));
                        });
        checkImplicitDependencies.configure(task -> task.dependsOn(sourceSetCheckImplicitDependencies));
    }

    static String checkUnusedDependenciesNameForSourceSet(SourceSet sourceSet) {
        return "checkUnusedDependencies" + StringUtils.capitalize(sourceSet.getName());
    }

    /** Given a {@code com/palantir/product/Foo.class} file, what other classes does it import/reference. */
    public static Stream<DependencyUsage> dependencyUsages(File classFile) {
        try {

            return BaselineExactDependencies.CLASS_FILE_ANALYZER
                    .analyzeUsages(classFile.toURI().toURL(), new ClassesPatterns())
                    .stream();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to analyze " + classFile, e);
        }
    }

    private static String buildFileToEdit(Project project) {
        return project.getRootDir()
                .toPath()
                .relativize(project.getBuildFile().toPath())
                .toString();
    }

    public static String ignoreCoordinate(String group, String name) {
        return group + ":" + name;
    }
}
