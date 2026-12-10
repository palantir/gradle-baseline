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
import com.palantir.baseline.exactdependencies.ClasspathArtifact;
import com.palantir.baseline.exactdependencies.ClasspathIndex;
import com.palantir.baseline.exactdependencies.ClasspathIndexFiles;
import com.palantir.baseline.plugins.BaselineExactDependencies;
import com.palantir.gradle.failurereports.exceptions.ExceptionWithSuggestion;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.TaskAction;

public abstract class CheckImplicitDependenciesTask extends DefaultTask {

    private static final Comparator<ClasspathArtifact> ARTIFACT_COMPARATOR =
            Comparator.comparing(ClasspathArtifact::displayName);

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final Property<FileCollection> sourceClasses;

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final SetProperty<String> ignore;

    @SuppressWarnings("for-rollout:GradleTypesAsFields")
    private final Property<String> suggestionConfigurationName;

    public CheckImplicitDependenciesTask() {
        setGroup("Verification");
        setDescription("Ensures all dependencies are explicitly declared, not just transitively provided");
        sourceClasses = getProject().getObjects().property(FileCollection.class);
        ignore = getProject().getObjects().setProperty(String.class);
        ignore.set(Collections.emptySet());
        suggestionConfigurationName = getProject().getObjects().property(String.class);
        getOutputs().upToDateWhen(_task -> true);
    }

    /** The classpath whose classes the source may only use if a first-level dependency defines them. */
    @Nested
    public abstract ClasspathIndexFiles getClasspath();

    /** The path of the project being checked, whose own artifacts never need declaring. */
    @Input
    public abstract Property<String> getCheckedProjectPath();

    /** The build file, relative to the root project, that the failure message asks users to add dependencies to. */
    @Internal
    public abstract Property<String> getBuildFileToEdit();

    @TaskAction
    public final void checkImplicitDependencies() {
        ClasspathIndex classpathIndex = getClasspath().load();

        Set<ClasspathArtifact> declaredArtifacts = classpathIndex.artifacts().stream()
                .filter(ClasspathArtifact::firstLevel)
                .collect(Collectors.toSet());

        Map<String, List<ClasspathArtifact>> definingArtifactsByClass = new HashMap<>();
        SetMultimap<List<ClasspathArtifact>, DependencyUsage> necessaryArtifacts = dependencyUsages()
                .collect(ImmutableSetMultimap.toImmutableSetMultimap(
                        usage -> definingArtifactsByClass.computeIfAbsent(
                                usage.getDependencyClass(), classpathIndex::definingArtifacts),
                        Function.identity()));

        Set<List<ClasspathArtifact>> usedButUndeclared = necessaryArtifacts.keySet().stream()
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
                            usedButUndeclared.size(), getBuildFileToEdit().get(), suggestion),
                    getBuildFileToEdit().get());
        }
    }

    private String getSuggestionString(ClasspathArtifact artifact) {
        String artifactNameString = artifact.projectPath() == null
                ? String.format("'%s'", artifact.component())
                : String.format("project('%s')", artifact.projectPath());
        return String.format("        %s %s", suggestionConfigurationName.get(), artifactNameString);
    }

    /**
     * Return true if the artifact is derived from the project being checked rather than an external jar.
     */
    private boolean isArtifactFromCurrentProject(ClasspathArtifact artifact) {
        return getCheckedProjectPath().get().equals(artifact.projectPath());
    }

    /** All classes which are mentioned in this project's source code. */
    private Stream<DependencyUsage> dependencyUsages() {
        return Streams.stream(sourceClasses.get().iterator()).flatMap(BaselineExactDependencies::dependencyUsages);
    }

    private boolean shouldIgnore(ClasspathArtifact artifact) {
        return ignore.get().contains(artifact.coordinates());
    }

    public final void dependenciesConfiguration(Configuration dependenciesConfiguration) {
        getClasspath().from(Objects.requireNonNull(dependenciesConfiguration));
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
