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
package com.palantir.baseline.classindex;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.type.ArtifactTypeDefinition;
import org.gradle.api.attributes.LibraryElements;

/**
 * Makes {@link ClassIndex}es available from any configuration, through an artifact view that asks for
 * {@link ClassIndexTransform#ARTIFACT_TYPE}.
 *
 * <p>Each project that resolves class indexes registers the transforms, but the indexes themselves are shared: Gradle
 * keeps them in its transforms cache, so each jar is indexed once per machine. Each plugin that reads class indexes
 * applies this one, so a project that applies several still registers the transforms once: Gradle fails on two
 * registrations that produce the same artifact type.
 *
 * <ul>
 *   <li>A runtime classpath, which asks for jars, gets the index of each jar, project jars included.
 *   <li>A compile classpath, which asks for classes, gets the index of each external jar and of each project's classes
 *       directory, so its projects' jars aren't built.
 * </ul>
 */
public final class ClassIndexPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        project.getDependencies()
                .getAttributesSchema()
                .attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE)
                .getCompatibilityRules()
                .add(IndexableArtifactTypeRule.class);
        project.getDependencies().registerTransform(ClassIndexTransform.class, spec -> {
            spec.getFrom()
                    .attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ClassIndexTransform.INPUT_ARTIFACT_TYPE)
                    // Leaves out a project's classes and resources directories, so its jar is indexed instead
                    .attribute(
                            LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                            project.getObjects().named(LibraryElements.class, LibraryElements.JAR));
            spec.getTo().attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ClassIndexTransform.ARTIFACT_TYPE);
        });
        project.getDependencies().registerTransform(ClassDirectoryIndexTransform.class, spec -> {
            spec.getFrom()
                    .attribute(
                            ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ArtifactTypeDefinition.JVM_CLASS_DIRECTORY)
                    .attribute(
                            LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                            project.getObjects().named(LibraryElements.class, LibraryElements.CLASSES));
            spec.getTo().attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ClassIndexTransform.ARTIFACT_TYPE);
        });
    }
}
