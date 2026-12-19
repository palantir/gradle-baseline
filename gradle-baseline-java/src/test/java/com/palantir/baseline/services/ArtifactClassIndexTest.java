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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.inject.Inject;
import org.gradle.api.services.BuildServiceParameters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ArtifactClassIndexTest {

    private static final class TestArtifactClassIndex extends ArtifactClassIndex {
        @Inject
        @Override
        public BuildServiceParameters.None getParameters() {
            return null;
        }
    }

    @Test
    void caches_analyzed_classes_per_normalized_path(@TempDir Path tempDir) {
        TestArtifactClassIndex index = new TestArtifactClassIndex();
        File jar = tempDir.resolve("example.jar").toFile();
        File unnormalizedJar = new File(tempDir.toFile(), "./example.jar");
        AtomicInteger calls = new AtomicInteger();

        Set<String> first = index.classesIn(jar, _file -> {
            calls.incrementAndGet();
            return Set.of("com.example.Foo", "com.example.Bar");
        });
        Set<String> second = index.classesIn(unnormalizedJar, _file -> {
            calls.incrementAndGet();
            return Set.of("com.example.ShouldNotBeCalled");
        });

        assertThat(calls).hasValue(1);
        assertThat(first).containsExactlyInAnyOrder("com.example.Foo", "com.example.Bar");
        assertThat(second).isEqualTo(first);
    }

    @Test
    void close_clears_cached_entries(@TempDir Path tempDir) {
        TestArtifactClassIndex index = new TestArtifactClassIndex();
        File jar = tempDir.resolve("example.jar").toFile();
        AtomicInteger calls = new AtomicInteger();

        Set<String> beforeClose = index.classesIn(jar, _file -> {
            calls.incrementAndGet();
            return Set.of("com.example.Old");
        });
        index.close();
        Set<String> afterClose = index.classesIn(jar, _file -> {
            calls.incrementAndGet();
            return Set.of("com.example.New");
        });

        assertThat(calls).hasValue(2);
        assertThat(beforeClose).containsExactly("com.example.Old");
        assertThat(afterClose).containsExactly("com.example.New");
    }

    @Test
    void different_files_are_cached_independently(@TempDir Path tempDir) {
        TestArtifactClassIndex index = new TestArtifactClassIndex();
        File jarA = tempDir.resolve("a.jar").toFile();
        File jarB = tempDir.resolve("b.jar").toFile();

        Set<String> classesA = index.classesIn(jarA, _file -> Set.of("com.example.A"));
        Set<String> classesB = index.classesIn(jarB, _file -> Set.of("com.example.B"));

        assertThat(classesA).containsExactly("com.example.A");
        assertThat(classesB).containsExactly("com.example.B");
    }
}
