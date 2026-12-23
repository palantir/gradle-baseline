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

import com.google.common.io.Files;
import java.io.Serializable;
import org.jspecify.annotations.Nullable;

/**
 * A jar or classes directory on a classpath the exact-dependencies checks look at, identified the way their messages
 * and ignores show it.
 *
 * <p>The nullable fields are nullable rather than {@code Optional}s because the configuration cache stores this record
 * with Java serialization, which {@code Optional} doesn't support.
 *
 * @param classifier the classifier in the artifact's file name, such as {@code tests} for {@code foo-1.0-tests.jar}
 * @param fileName the name of the jar, such as {@code foo-1.0.jar}, or of the classes directory, such as {@code main}
 * @param displayName how Gradle shows the artifact, such as {@code foo-1.0.jar (g:foo:1.0)}
 * @param projectPath the path of the project the artifact comes from, such as {@code :foo}
 * @param firstLevel whether the classpath depends on the artifact's component directly, rather than transitively
 */
public record ClasspathArtifact(
        String group,
        String name,
        @Nullable String classifier,
        String fileName,
        String displayName,
        @Nullable String projectPath,
        boolean firstLevel)
        implements Serializable {
    private static final long serialVersionUID = 1L;

    /** The artifact's component, such as {@code g:foo}, which the artifacts of each classifier share. */
    public String component() {
        return group + ":" + name;
    }

    /** How ignores name the artifact: {@code g:foo}, or {@code g:foo::tests} for one with a classifier. */
    public String coordinates() {
        return classifier == null ? component() : component() + "::" + classifier;
    }

    /** {@code jar} for a jar, and empty for a classes directory. */
    public String extension() {
        return Files.getFileExtension(fileName);
    }

    boolean isJar() {
        return fileName.endsWith(".jar");
    }

    /** {@code project(':foo') <-- main} for a project's artifact, and {@link #coordinates()} otherwise. */
    public String dependencyStringWithName() {
        return projectPath == null ? coordinates() : "project('%s') <-- %s".formatted(projectPath, fileName);
    }
}
