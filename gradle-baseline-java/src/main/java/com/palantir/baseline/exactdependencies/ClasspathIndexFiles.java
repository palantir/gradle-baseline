/*
 * (c) Copyright 2026 Palantir Technologies Inc. All rights reserved.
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
package com.palantir.baseline.exactdependencies;

import com.palantir.baseline.classindex.ClassIndex;
import com.palantir.baseline.classindex.ClassIndexTransform;
import com.palantir.baseline.classuniqueness.JarLabel;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import one.util.streamex.StreamEx;
import org.gradle.api.artifacts.ArtifactCollection;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ModuleVersionIdentifier;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.artifacts.result.DependencyResult;
import org.gradle.api.artifacts.result.ResolutionResult;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.result.ResolvedDependencyResult;
import org.gradle.api.artifacts.type.ArtifactTypeDefinition;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;

/** The class indexes of the jars and classes directories of the classpaths an exact-dependencies check looks at. */
public abstract class ClasspathIndexFiles {
    /** The artifacts' {@link ClassIndex} files, which artifacts with the same name and contents share. */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract ConfigurableFileCollection getClassIndexes();

    /**
     * Each artifact with its index file, in classpath order. Gradle tracks them through {@link #getClassIndexes()} and
     * {@link #getArtifacts()}.
     */
    @Internal
    public abstract ListProperty<ArtifactIndexFile> getArtifactIndexFiles();

    /** Each artifact, in classpath order. */
    @Input
    public final Provider<List<ClasspathArtifact>> getArtifacts() {
        return getArtifactIndexFiles().map(artifactIndexFiles -> artifactIndexFiles.stream()
                .map(ArtifactIndexFile::artifact)
                .toList());
    }

    public final void from(Configuration configuration) {
        // File dependencies are left out: they have no coordinates to report or ignore them by
        ArtifactCollection indexes = configuration
                .getIncoming()
                .artifactView(view -> {
                    view.attributes(attributes -> attributes.attribute(
                            ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ClassIndexTransform.ARTIFACT_TYPE));
                    view.componentFilter(component -> component instanceof ModuleComponentIdentifier
                            || component instanceof ProjectComponentIdentifier);
                })
                .getArtifacts();
        ResolutionResult resolutionResult = configuration.getIncoming().getResolutionResult();
        // getAllComponents() is only on the resolution result, so it's called once the root component is resolved
        Provider<Components> components = resolutionResult
                .getRootComponent()
                .map(root -> Components.of(root, resolutionResult.getAllComponents()));

        getClassIndexes().from(indexes.getArtifactFiles());
        getArtifactIndexFiles()
                .addAll(indexes.getResolvedArtifacts().zip(components, ClasspathIndexFiles::artifactIndexFiles));
    }

    /** Loads the artifacts' indexes, minus the class names. */
    public final ClasspathIndex load() {
        Map<File, ClassIndex> indexesByFile = new HashMap<>();
        List<ClasspathIndex.IndexedArtifact> indexedArtifacts = getArtifactIndexFiles().get().stream()
                .map(artifactIndexFile -> new ClasspathIndex.IndexedArtifact(
                        artifactIndexFile.artifact(),
                        indexesByFile.computeIfAbsent(
                                artifactIndexFile.indexFile(), ClasspathIndexFiles::readClassIndex)))
                .toList();
        return new ClasspathIndex(indexedArtifacts);
    }

    private static ClassIndex readClassIndex(File indexFile) {
        try {
            return ClassIndex.read(indexFile.toPath());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the class index " + indexFile, e);
        }
    }

    private static List<ArtifactIndexFile> artifactIndexFiles(
            Set<ResolvedArtifactResult> artifacts, Components components) {
        return artifacts.stream()
                .map(artifact -> {
                    ComponentIdentifier componentId = artifact.getId().getComponentIdentifier();
                    String fileName = ClassIndexTransform.artifactFileName(artifact.getFile());
                    // Not null: the artifact view keeps only modules and projects, which always have coordinates
                    ModuleVersionIdentifier coordinates =
                            components.coordinatesByComponent().get(componentId);
                    ClasspathArtifact classpathArtifact = new ClasspathArtifact(
                            coordinates.getGroup(),
                            coordinates.getName(),
                            JarLabel.classifier(coordinates.getName(), coordinates.getVersion(), fileName)
                                    .orElse(null),
                            fileName,
                            fileName + " (" + componentId.getDisplayName() + ")",
                            componentId instanceof ProjectComponentIdentifier project ? project.getProjectPath() : null,
                            components.firstLevel().contains(componentId));
                    return new ArtifactIndexFile(classpathArtifact, artifact.getFile());
                })
                .toList();
    }

    /**
     * An artifact and its index file. Public because the configuration cache restores records through their public
     * constructor.
     */
    public record ArtifactIndexFile(ClasspathArtifact artifact, File indexFile) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    /**
     * What the classpath's resolution result says about the components the artifacts belong to. Public because the
     * configuration cache restores records through their public constructor.
     *
     * @param coordinatesByComponent the coordinates of each component that has them. Gradle's API allows a component
     *     without coordinates, though modules and projects always have them.
     * @param firstLevel the components the classpath depends on directly
     */
    public record Components(
            Map<ComponentIdentifier, ModuleVersionIdentifier> coordinatesByComponent,
            Set<ComponentIdentifier> firstLevel) {
        static Components of(ResolvedComponentResult root, Set<ResolvedComponentResult> allComponents) {
            return new Components(
                    StreamEx.of(allComponents)
                            .filter(component -> component.getModuleVersion() != null)
                            .toMap(ResolvedComponentResult::getId, ResolvedComponentResult::getModuleVersion),
                    StreamEx.of(root.getDependencies())
                            .remove(DependencyResult::isConstraint)
                            .select(ResolvedDependencyResult.class)
                            .map(dependency -> dependency.getSelected().getId())
                            .toSet());
        }
    }
}
