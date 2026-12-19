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

import com.google.common.collect.ImmutableSetMultimap;
import com.google.common.collect.SetMultimap;
import com.google.common.collect.Streams;
import com.palantir.baseline.plugins.BaselineExactDependencies;
import com.palantir.baseline.services.ArtifactClassIndex;
import com.palantir.gradle.failurereports.exceptions.ExceptionWithSuggestion;
import java.io.File;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.maven.shared.dependency.analyzer.DependencyUsage;
import org.gradle.api.DefaultTask;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ResolvedArtifact;
import org.gradle.api.artifacts.ResolvedConfiguration;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.services.ServiceReference;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

public abstract class CheckImplicitDependenciesTask extends DefaultTask {

    private static final Comparator<ResolvedArtifact> ARTIFACT_COMPARATOR =
            Comparator.comparing(artifact -> artifact.getId().getDisplayName());

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final ListProperty<Configuration> dependenciesConfigurations;

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final Property<FileCollection> sourceClasses;

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final SetProperty<String> ignore;

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final Property<String> suggestionConfigurationName;

    public CheckImplicitDependenciesTask() {
        setGroup("Verification");
        setDescription("Ensures all dependencies are explicitly declared, not just transitively provided");
        dependenciesConfigurations = getProject().getObjects().listProperty(Configuration.class);
        dependenciesConfigurations.set(Collections.emptyList());
        sourceClasses = getProject().getObjects().property(FileCollection.class);
        ignore = getProject().getObjects().setProperty(String.class);
        ignore.set(Collections.emptySet());
        suggestionConfigurationName = getProject().getObjects().property(String.class);
    }

    @ServiceReference(ArtifactClassIndex.NAME)
    public abstract Property<ArtifactClassIndex> getArtifactClassIndex();

    @TaskAction
    public final void checkImplicitDependencies() {
        Set<ResolvedConfiguration> resolvedConfigurations = dependenciesConfigurations.get().stream()
                .map(Configuration::getResolvedConfiguration)
                .collect(Collectors.toSet());

        Map<String, Set<ResolvedArtifact>> classToArtifacts = new HashMap<>();
        resolvedConfigurations.stream()
                .flatMap(configuration -> configuration.getResolvedArtifacts().stream())
                .filter(artifact ->
                        BaselineExactDependencies.VALID_ARTIFACT_EXTENSIONS.contains(artifact.getExtension()))
                .forEach(artifact -> {
                    for (String clazz : classesIn(artifact.getFile())) {
                        classToArtifacts
                                .computeIfAbsent(clazz, _ignored -> new HashSet<>())
                                .add(artifact);
                    }
                });

        Set<ResolvedArtifact> declaredArtifacts = resolvedConfigurations.stream()
                .flatMap(resolved -> resolved.getFirstLevelModuleDependencies().stream())
                .flatMap(dependency -> dependency.getModuleArtifacts().stream())
                .filter(dependency ->
                        BaselineExactDependencies.VALID_ARTIFACT_EXTENSIONS.contains(dependency.getExtension()))
                .collect(Collectors.toSet());

        SetMultimap<List<ResolvedArtifact>, DependencyUsage> necessaryArtifacts = dependencyUsages()
                .collect(ImmutableSetMultimap.toImmutableSetMultimap(
                        usage -> classToArtifacts.getOrDefault(usage.getDependencyClass(), Set.of()).stream()
                                .toList(),
                        Function.identity()));

        Set<List<ResolvedArtifact>> usedButUndeclared = necessaryArtifacts.keySet().stream()
                .filter(artifacts -> !artifacts.isEmpty())
                .filter(artifacts -> artifacts.stream().noneMatch(this::isArtifactFromCurrentProject))
                .filter(artifacts -> artifacts.stream().noneMatch(this::shouldIgnore))
                .filter(artifacts -> artifacts.stream().noneMatch(declaredArtifacts::contains))
                .collect(Collectors.toUnmodifiableSet());

        usedButUndeclared.forEach(artifacts -> {
            necessaryArtifacts.get(artifacts).forEach(usage -> {
                getLogger()
                        .info("Found implicit dependency `{}` in `{}`.", usage.getDependencyClass(), usage.getUsedBy());
            });
        });

        if (!usedButUndeclared.isEmpty()) {
            String suggestion = usedButUndeclared.stream()
                    // Select a single deterministic artifact for the suggestion
                    .map(artifacts ->
                            artifacts.stream().min(ARTIFACT_COMPARATOR).orElseThrow())
                    .map(this::getSuggestionString)
                    .sorted()
                    .collect(Collectors.joining("\n", "    dependencies {\n", "\n    }"));
            throw new ExceptionWithSuggestion(
                    String.format(
                            "Found %d implicit dependencies - consider adding the following explicit "
                                    + "dependencies to '%s', or avoid using classes from these jars:\n%s",
                            usedButUndeclared.size(), buildFile(), suggestion),
                    buildFile().toString());
        }
    }

    private Set<String> classesIn(File artifactFile) {
        if (getArtifactClassIndex().isPresent()) {
            return getArtifactClassIndex().get().classesIn(artifactFile);
        }
        return BaselineExactDependencies.analyzeClasses(artifactFile);
    }

    private String getSuggestionString(ResolvedArtifact artifact) {
        String artifactNameString;
        if (artifact.getId().getComponentIdentifier()
                instanceof ProjectComponentIdentifier projectComponentIdentifier) {
            artifactNameString = String.format("project('%s')", projectComponentIdentifier.getProjectPath());
        } else {
            artifactNameString = String.format(
                    "'%s:%s'",
                    artifact.getModuleVersion().getId().getGroup(),
                    artifact.getModuleVersion().getId().getName());
        }
        return String.format("        %s %s", suggestionConfigurationName.get(), artifactNameString);
    }

    /**
     * Return true if the resolved artifact is derived from a project in the current build rather than an external jar.
     */
    private boolean isArtifactFromCurrentProject(ResolvedArtifact artifact) {
        if (artifact.getId().getComponentIdentifier()
                instanceof ProjectComponentIdentifier projectComponentIdentifier) {
            return projectComponentIdentifier
                    .getProjectPath()
                    .equals(getProject().getPath());
        }

        return false;
    }

    /** All classes which are mentioned in this project's source code. */
    private Stream<DependencyUsage> dependencyUsages() {
        return Streams.stream(sourceClasses.get().iterator()).flatMap(BaselineExactDependencies::dependencyUsages);
    }

    @SuppressWarnings("for-rollout:IllegalMethodCalledDuringTaskExecution")
    private Path buildFile() {
        return getProject()
                .getRootDir()
                .toPath()
                .relativize(getProject().getBuildFile().toPath());
    }

    private boolean shouldIgnore(ResolvedArtifact artifact) {
        return ignore.get().contains(BaselineExactDependencies.asString(artifact));
    }

    @Classpath
    public final ListProperty<Configuration> getDependenciesConfigurations() {
        return dependenciesConfigurations;
    }

    public final void dependenciesConfiguration(Configuration dependenciesConfiguration) {
        this.dependenciesConfigurations.add(Objects.requireNonNull(dependenciesConfiguration));
    }

    @Classpath
    public final Provider<FileCollection> getSourceClasses() {
        return sourceClasses;
    }

    public final void setSourceClasses(FileCollection newClasses) {
        this.sourceClasses.set(getProject().files(newClasses));
    }

    public final void ignore(Provider<Set<String>> value) {
        ignore.set(value);
    }

    public final void ignore(String group, String name) {
        ignore.add(BaselineExactDependencies.ignoreCoordinate(group, name));
    }

    @Input
    public final Provider<Set<String>> getIgnored() {
        return ignore;
    }

    @Input
    public final Provider<String> getSuggestionConfigurationName() {
        return suggestionConfigurationName;
    }

    public final void suggestionConfigurationName(String newSuggestionConfigurationName) {
        this.suggestionConfigurationName.set(Objects.requireNonNull(newSuggestionConfigurationName));
    }
}
