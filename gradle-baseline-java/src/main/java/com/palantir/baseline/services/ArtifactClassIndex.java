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

package com.palantir.baseline.services;

import com.palantir.baseline.plugins.BaselineExactDependencies;
import java.io.File;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

public abstract class ArtifactClassIndex implements BuildService<BuildServiceParameters.None>, AutoCloseable {
    public static final String NAME = "baselineExactDependenciesArtifactClassIndex";

    private final Map<Path, Set<String>> classesByPath = new ConcurrentHashMap<>();

    public final Set<String> classesIn(File artifactFile) {
        return classesIn(artifactFile, BaselineExactDependencies::analyzeClasses);
    }

    final Set<String> classesIn(File artifactFile, Function<File, Set<String>> analyzer) {
        Path normalized = artifactFile.toPath().toAbsolutePath().normalize();
        return classesByPath.computeIfAbsent(normalized, _path -> Set.copyOf(analyzer.apply(artifactFile)));
    }

    @Override
    public final void close() {
        classesByPath.clear();
    }
}
