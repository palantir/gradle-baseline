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

import com.google.common.io.Files;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.gradle.api.artifacts.transform.InputArtifact;
import org.gradle.api.artifacts.transform.TransformAction;
import org.gradle.api.artifacts.transform.TransformOutputs;
import org.gradle.api.artifacts.transform.TransformParameters;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

/** Writes the {@link ClassIndex} of a jar. */
@DisableCachingByDefault(because = """
    Indexing a jar is faster than fetching its index from a remote build cache, and the local transforms \
    cache already shares indexes between projects and builds\
    """)
public abstract class ClassIndexTransform implements TransformAction<TransformParameters.None> {
    /** The artifact type of class indexes. */
    public static final String ARTIFACT_TYPE = "baseline-class-index";

    /** The artifact type the transform takes, which {@link IndexableArtifactTypeRule} matches with any other. */
    public static final String INPUT_ARTIFACT_TYPE = "baseline-class-index-input";

    private static final String JAR_EXTENSION = ".jar";

    /** Appended to the jar's file name, which the check needs to recover the jar's classifier. */
    static final String EXTENSION = ".cui";

    private static final Logger log = Logging.getLogger(ClassIndexTransform.class);

    @InputArtifact
    @PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract Provider<FileSystemLocation> getInputArtifact();

    @Override
    public final void transform(TransformOutputs outputs) {
        File jar = getInputArtifact().get().getAsFile();
        if (!jar.exists()) {
            // For example, the jar of a project whose jar task is disabled. Without an output, the jar is skipped.
            log.info("Skipping non-existent jar {}", jar);
            return;
        }
        if (!jar.getName().endsWith(JAR_EXTENSION)) {
            // The transform takes artifacts of every type, such as aars, zips and native libraries
            log.info("Skipping {}, which isn't a jar", jar);
            return;
        }
        try {
            ClassIndex.write(
                    jar.toPath(), outputs.file(jar.getName() + EXTENSION).toPath());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to index the classes of " + jar, e);
        }
    }

    /** The name of the jar the given index was written for: {@code foo-1.0.jar} for {@code foo-1.0.jar.cui}. */
    public static String jarFileName(File index) {
        return Files.getNameWithoutExtension(index.getName());
    }

    /**
     * The name of the jar or classes directory the given index was written for: {@code foo-1.0.jar} for
     * {@code foo-1.0.jar.cui}, and {@code main} for {@code main.java.cdi}.
     */
    public static String artifactFileName(File index) {
        String name = index.getName();
        if (name.endsWith(ClassDirectoryIndexTransform.DIRECTORY_EXTENSION)) {
            return name.substring(0, name.indexOf('.'));
        }
        return jarFileName(index);
    }
}
