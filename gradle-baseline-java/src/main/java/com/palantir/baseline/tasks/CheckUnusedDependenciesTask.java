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

package com.palantir.baseline.tasks;

import com.google.common.collect.Streams;
import com.palantir.baseline.exactdependencies.ClasspathArtifact;
import com.palantir.baseline.exactdependencies.ClasspathIndex;
import com.palantir.baseline.exactdependencies.ClasspathIndexFiles;
import com.palantir.baseline.plugins.BaselineExactDependencies;
import com.palantir.gradle.failurereports.exceptions.ExceptionWithSuggestion;
import java.io.Serializable;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.inject.Inject;
import org.apache.maven.shared.dependency.analyzer.DependencyUsage;
import org.gradle.api.DefaultTask;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.DependencyArtifact;
import org.gradle.api.artifacts.ModuleDependency;
import org.gradle.api.attributes.Usage;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.TaskAction;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.Nullable;

public abstract class CheckUnusedDependenciesTask extends DefaultTask {

    @Input
    public abstract SetProperty<String> getIgnored();

    /** The classpath whose first-level dependencies must each define a class the source uses. */
    @Nested
    public abstract ClasspathIndexFiles getClasspath();

    @Input
    protected abstract SetProperty<ExplicitDependency> getExplicitDependencies();

    @Classpath
    public abstract ConfigurableFileCollection getSourceClasses();

    /** The build file, relative to the root project, that the failure message asks users to remove dependencies from. */
    @Internal
    public abstract Property<String> getBuildFileToEdit();

    @Inject
    protected abstract ObjectFactory getObjectFactory();

    private final Usage consistentVersionsUsage;

    public CheckUnusedDependenciesTask() {
        setGroup("Verification");
        setDescription("Ensures no extraneous dependencies are declared");
        consistentVersionsUsage = getObjectFactory().newInstance(Usage.class, "consistent-versions-usage");
        getOutputs().upToDateWhen(_task -> true);
    }

    @TaskAction
    public final void checkUnusedDependencies() {
        ClasspathIndex classpathIndex = getClasspath().load();

        // A dependency counts as declared if one of its artifacts matches the declaration, and then they all do
        Set<ExplicitDependency> explicitlyDeclaredDependencies =
                getExplicitDependencies().get();
        Set<String> declaredComponents = classpathIndex.artifacts().stream()
                .filter(ClasspathArtifact::firstLevel)
                .filter(artifact -> explicitlyDeclaredDependencies.contains(ExplicitDependency.from(artifact)))
                .map(ClasspathArtifact::component)
                .collect(Collectors.toSet());
        Set<ClasspathArtifact> declaredArtifacts = classpathIndex.artifacts().stream()
                .filter(artifact -> artifact.firstLevel() && declaredComponents.contains(artifact.component()))
                .collect(Collectors.toSet());

        Set<String> usedClasses = Streams.stream(getSourceClasses().iterator())
                .flatMap(BaselineExactDependencies::dependencyUsages)
                .map(DependencyUsage::getDependencyClass)
                .collect(Collectors.toSet());
        Set<String> necessaryArtifactsDeclaration = classpathIndex.artifactsDefiningAnyOf(usedClasses).stream()
                .map(ClasspathArtifact::coordinates)
                .collect(Collectors.toSet());

        Set<ClasspathArtifact> possiblyUnusedArtifacts = declaredArtifacts.stream()
                .filter(artifact -> !necessaryArtifactsDeclaration.contains(artifact.coordinates()))
                .collect(Collectors.toSet());
        getLogger()
                .debug(
                        "Possibly unused dependencies: {}",
                        possiblyUnusedArtifacts.stream()
                                .map(ClasspathArtifact::coordinates)
                                .sorted()
                                .collect(Collectors.toList()));
        List<ClasspathArtifact> unusedArtifacts = possiblyUnusedArtifacts.stream()
                .filter(artifact -> !getIgnored().get().contains(artifact.coordinates()))
                .sorted(Comparator.comparing(ClasspathArtifact::coordinates))
                .toList();
        if (!unusedArtifacts.isEmpty()) {
            // TODO(dfox): don't print warnings for jars that define service loaded classes (e.g. meta-inf)
            StringBuilder builder = new StringBuilder();
            builder.append(String.format(
                    "Found %s dependencies unused during compilation, please delete them from '%s':",
                    unusedArtifacts.size(), getBuildFileToEdit().get()));
            for (ClasspathArtifact artifact : unusedArtifacts) {
                builder.append("\n\t").append(artifact.dependencyStringWithName());
            }
            throw new ExceptionWithSuggestion(
                    builder.toString(), getBuildFileToEdit().get());
        }
    }

    private boolean isNotGcvDependency(ModuleDependency dependency) {
        return !consistentVersionsUsage.equals(dependency.getAttributes().getAttribute(Usage.USAGE_ATTRIBUTE));
    }

    public final void dependenciesConfiguration(Configuration dependenciesConfiguration) {
        getClasspath().from(Objects.requireNonNull(dependenciesConfiguration));
    }

    public final void ignore(Provider<Set<String>> value) {
        getIgnored().addAll(value);
    }

    public final void ignore(String group, String name) {
        getIgnored().add(BaselineExactDependencies.ignoreCoordinate(group, name));
    }

    public final void withDeclaredDependenciesFrom(Provider<Configuration> configuration) {
        Predicate<ModuleDependency> isNotGcvDependency = this::isNotGcvDependency;
        getExplicitDependencies().addAll(configuration.map(conf -> new Iterable<ExplicitDependency>() {
            @Override
            public @NotNull Iterator<ExplicitDependency> iterator() {
                return conf.getDependencies().withType(ModuleDependency.class).stream()
                        .filter(isNotGcvDependency)
                        .flatMap(ExplicitDependency::from)
                        .iterator();
            }
        }));
    }

    // public because it needs to be able to be accessed by Gradle when Configuration Cache is enabled.
    public record ExplicitDependency(
            String group,
            String name,
            @Nullable String classifier,
            @Nullable String extension) implements Serializable {

        private static Stream<ExplicitDependency> from(ModuleDependency dependency) {
            if (!dependency.getArtifacts().isEmpty()) {
                return dependency.getArtifacts().stream()
                        .map(artifact -> new ExplicitDependency(
                                dependency.getGroup(),
                                dependency.getName(),
                                artifact.getClassifier(),
                                artifact.getExtension()));
            }

            return Stream.of(
                    new ExplicitDependency(
                            dependency.getGroup(), dependency.getName(), null, DependencyArtifact.DEFAULT_TYPE),
                    new ExplicitDependency(dependency.getGroup(), dependency.getName(), null, ""));
        }

        private static ExplicitDependency from(ClasspathArtifact artifact) {
            return new ExplicitDependency(
                    artifact.group(), artifact.name(), artifact.classifier(), artifact.extension());
        }
    }
}
