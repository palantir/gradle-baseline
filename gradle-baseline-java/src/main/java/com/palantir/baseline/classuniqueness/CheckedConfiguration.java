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
package com.palantir.baseline.classuniqueness;

import com.palantir.baseline.classindex.ClassIndex;
import com.palantir.baseline.classindex.ClassIndexTransform;
import com.palantir.baseline.classuniqueness.ConflictFinder.Jar;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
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
import org.gradle.api.artifacts.result.ResolutionResult;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.artifacts.type.ArtifactTypeDefinition;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;

/** The jars of one configuration whose classes are checked for uniqueness. */
public abstract class CheckedConfiguration {
    @Input
    public abstract Property<String> getConfigurationName();

    /** The jars' {@link ClassIndex} files, which jars with the same name and contents share. */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract ConfigurableFileCollection getClassIndexes();

    /** Each jar's label with its index file, in classpath order. Gradle tracks them through the two getters below. */
    @Internal
    public abstract ListProperty<JarIndexFile> getJarIndexFiles();

    /**
     * How the lock file shows each jar, such as {@code com.google.guava:guava} or {@code g:bar (classifier=tests)}, in
     * classpath order.
     */
    @Input
    public final Provider<List<JarLabel>> getJarLabels() {
        return getJarIndexFiles()
                .map(jarIndexFiles ->
                        jarIndexFiles.stream().map(JarIndexFile::label).toList());
    }

    public final void from(Configuration configuration) {
        // File dependencies are left out: they have no coordinates to show in the lock file.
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
        // getAllComponents() resolves the graph when called, so it's called once the root component is needed
        Provider<Map<ComponentIdentifier, ModuleVersionIdentifier>> coordinates = resolutionResult
                .getRootComponent()
                .map(_root -> StreamEx.of(resolutionResult.getAllComponents())
                        .filter(component -> component.getModuleVersion() != null)
                        .toMap(ResolvedComponentResult::getId, ResolvedComponentResult::getModuleVersion));

        getConfigurationName().set(configuration.getName());
        getClassIndexes().from(indexes.getArtifactFiles());
        getJarIndexFiles().set(indexes.getResolvedArtifacts().zip(coordinates, CheckedConfiguration::jarIndexFiles));
    }

    /** Loads the jars' indexes, minus the class names. */
    public final List<Jar> loadJars() throws IOException {
        Map<File, ClassIndex> indexesByFile = new HashMap<>();
        List<Jar> jars = new ArrayList<>();
        for (JarIndexFile jarIndexFile : getJarIndexFiles().get()) {
            ClassIndex index = indexesByFile.get(jarIndexFile.indexFile());
            if (index == null) {
                index = ClassIndex.read(jarIndexFile.indexFile().toPath());
                indexesByFile.put(jarIndexFile.indexFile(), index);
            }
            jars.add(new Jar(jarIndexFile.label(), index));
        }
        return jars;
    }

    private static List<JarIndexFile> jarIndexFiles(
            Set<ResolvedArtifactResult> artifacts, Map<ComponentIdentifier, ModuleVersionIdentifier> coordinates) {
        return artifacts.stream()
                .map(artifact -> {
                    String jarName = ClassIndexTransform.jarFileName(artifact.getFile());
                    ModuleVersionIdentifier jarCoordinates =
                            coordinates.get(artifact.getId().getComponentIdentifier());
                    // Gradle allows a component to have no module version (getModuleVersion() is nullable), though
                    // modules and projects have one. Such a jar is shown by its file name.
                    JarLabel label =
                            jarCoordinates == null ? new JarLabel(jarName) : JarLabel.of(jarCoordinates, jarName);
                    return new JarIndexFile(label, artifact.getFile());
                })
                .toList();
    }

    /**
     * A jar's label and its index file. Public because the configuration cache restores records through their public
     * constructor.
     */
    public record JarIndexFile(JarLabel label, File indexFile) implements Serializable {
        private static final long serialVersionUID = 1L;
    }
}
