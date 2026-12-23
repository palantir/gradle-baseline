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

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.gradle.api.artifacts.transform.InputArtifact;
import org.gradle.api.artifacts.transform.TransformAction;
import org.gradle.api.artifacts.transform.TransformOutputs;
import org.gradle.api.artifacts.transform.TransformParameters;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

/**
 * Writes the {@link ClassIndex} of a project's classes directory, which is what a compile classpath has for a project
 * dependency. Indexing the directory rather than the project's jar keeps compile classpath checks from building jars.
 */
@DisableCachingByDefault(because = "Indexing a classes directory is faster than fetching its index from a cache")
public abstract class ClassDirectoryIndexTransform implements TransformAction<TransformParameters.None> {
    /** Marks the index of a classes directory, such as {@code main.java.cdi} for {@code build/classes/java/main}. */
    static final String DIRECTORY_EXTENSION = ".cdi";

    @InputArtifact
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract Provider<FileSystemLocation> getInputArtifact();

    @Override
    public final void transform(TransformOutputs outputs) {
        File directory = getInputArtifact().get().getAsFile();
        // A source set with no sources has no classes directory. It still gets an (empty) index, so a dependency on it
        // stays visible, for example to be reported as unused.
        // The language directory makes the name unique: a project with Java and Scala sources has two directories
        // called main, and Gradle drops one of two transformed artifacts with the same name from its resolved artifacts
        String indexName = directory.getName() + "." + directory.getParentFile().getName() + DIRECTORY_EXTENSION;
        try {
            ClassIndex.writeDirectory(
                    directory.toPath(), outputs.file(indexName).toPath());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to index the classes of " + directory, e);
        }
    }
}
