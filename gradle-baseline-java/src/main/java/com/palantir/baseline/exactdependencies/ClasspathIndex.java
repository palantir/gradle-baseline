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
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The class indexes of a classpath's artifacts, loaded to find which artifacts define a class.
 *
 * <p>A class name is looked up by its 64-bit hash alone. Two distinct names share a hash with a chance of about 1 in
 * 2<sup>64</sup>, so even a check that looks up 10,000 classes in a million indexed ones gets a false hit about once in
 * 2 billion runs. Confirming hits by name would mean reading the names section, most of each index, of nearly every
 * artifact a project uses.
 *
 * <p>Like Maven's dependency analyzer, which these checks used before, it doesn't see classes in jars whose names have
 * a {@code -}, such as {@code package-info}, {@code module-info} and classes under {@code META-INF/versions/}.
 */
public final class ClasspathIndex {
    private final List<IndexedArtifact> artifacts;

    record IndexedArtifact(ClasspathArtifact artifact, ClassIndex index) {}

    ClasspathIndex(List<IndexedArtifact> artifacts) {
        this.artifacts = artifacts;
    }

    /** Every artifact on the classpath, in classpath order. */
    public List<ClasspathArtifact> artifacts() {
        return artifacts.stream().map(IndexedArtifact::artifact).toList();
    }

    /** The artifacts that define the class with the given dotted name, in classpath order. */
    public List<ClasspathArtifact> definingArtifacts(String className) {
        long nameHash = ClassIndex.nameHashOf(className);
        boolean visibleInJars = visibleInJars(className);
        return artifacts.stream()
                .filter(artifact -> visibleInJars || !artifact.artifact().isJar())
                .filter(artifact -> artifact.index().containsNameHash(nameHash))
                .map(IndexedArtifact::artifact)
                .toList();
    }

    /** The artifacts that define at least one of the classes with the given dotted names. */
    public Set<ClasspathArtifact> artifactsDefiningAnyOf(Collection<String> classNames) {
        long[] allHashes = classNames.stream().mapToLong(ClassIndex::nameHashOf).toArray();
        long[] jarHashes = classNames.stream()
                .filter(ClasspathIndex::visibleInJars)
                .mapToLong(ClassIndex::nameHashOf)
                .toArray();
        return artifacts.stream()
                .filter(artifact ->
                        definesAny(artifact.index(), artifact.artifact().isJar() ? jarHashes : allHashes))
                .map(IndexedArtifact::artifact)
                .collect(Collectors.toSet());
    }

    private static boolean definesAny(ClassIndex index, long[] nameHashes) {
        for (long nameHash : nameHashes) {
            if (index.containsNameHash(nameHash)) {
                return true;
            }
        }
        return false;
    }

    /** Maven's analyzer skips jar entries with a {@code -} in their path, though not files in a classes directory. */
    private static boolean visibleInJars(String className) {
        return className.indexOf('-') == -1;
    }
}
