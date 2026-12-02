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

package com.palantir.baseline.plugins.javaversions;

import com.google.common.primitives.Ints;
import com.google.common.primitives.Shorts;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Which bytecode major versions a jar's classes are compiled to. For each version, it keeps the first class in the jar
 * compiled to it, so a failure can name an example. Classes under {@code META-INF/versions} are left out, since a JVM
 * loads those only when it runs that Java version or newer.
 *
 * <p>Written one version a line, the version then the class's entry name:
 *
 * <pre>
 * 52 org/springframework/cglib/core/AbstractClassGenerator.class
 * 61 org/springframework/core/SpringVersion.class
 * </pre>
 */
record BytecodeVersions(SortedMap<Integer, String> exampleClassesByMajorVersion) {
    private static final int BYTECODE_IDENTIFIER = 0xCAFEBABE;

    /** The magic number (u4), then the minor and major versions (u2 each). */
    private static final int BYTES_PER_CLASS_FILE_HEADER = 8;

    private static final int MAJOR_VERSION_START = 6;

    /** Matched anywhere in the entry name, since some jars relocate a multi-release directory, such as gradle-api. */
    private static final String MULTI_RELEASE_DIRECTORY = "META-INF/versions";

    BytecodeVersions {
        exampleClassesByMajorVersion = Collections.unmodifiableSortedMap(new TreeMap<>(exampleClassesByMajorVersion));
    }

    /** A class in the jar and its bytecode major version. */
    record ExampleClass(int majorVersion, String entryName) {
        String describe() {
            return entryName + " has bytecode major version " + majorVersion;
        }
    }

    /** The class of the highest version above {@code maxMajorVersion}, if the jar has one. */
    Optional<ExampleClass> highestAbove(int maxMajorVersion) {
        SortedMap<Integer, String> tooHigh = exampleClassesByMajorVersion.tailMap(maxMajorVersion + 1);
        if (tooHigh.isEmpty()) {
            return Optional.empty();
        }
        int highest = tooHigh.lastKey();
        return Optional.of(new ExampleClass(highest, tooHigh.get(highest)));
    }

    static BytecodeVersions ofJar(Path jar) throws IOException {
        SortedMap<Integer, String> exampleClassesByMajorVersion = new TreeMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName();
                if (entry.isDirectory()
                        || !entryName.endsWith(".class")
                        || entryName.contains(MULTI_RELEASE_DIRECTORY)) {
                    continue;
                }
                try (InputStream classFile = zip.getInputStream(entry)) {
                    majorVersion(classFile.readNBytes(BYTES_PER_CLASS_FILE_HEADER))
                            .ifPresent(
                                    majorVersion -> exampleClassesByMajorVersion.putIfAbsent(majorVersion, entryName));
                }
            }
        }
        return new BytecodeVersions(exampleClassesByMajorVersion);
    }

    /** Writes one line per major version, the version then its example class, in the format above. */
    void write(Path bytecodeVersionsFile) throws IOException {
        List<String> lines = exampleClassesByMajorVersion.entrySet().stream()
                .map(entry -> entry.getKey() + " " + entry.getValue())
                .toList();
        Files.write(bytecodeVersionsFile, lines, StandardCharsets.UTF_8);
    }

    /** Reads a file that {@link #write} wrote. */
    static BytecodeVersions read(Path bytecodeVersionsFile) throws IOException {
        SortedMap<Integer, String> exampleClassesByMajorVersion = new TreeMap<>();
        for (String line : Files.readAllLines(bytecodeVersionsFile, StandardCharsets.UTF_8)) {
            // The entry name may contain spaces, so split at the first one only
            int separator = line.indexOf(' ');
            int majorVersion = Integer.parseInt(line.substring(0, separator));
            String exampleClass = line.substring(separator + 1);
            exampleClassesByMajorVersion.put(majorVersion, exampleClass);
        }
        return new BytecodeVersions(exampleClassesByMajorVersion);
    }

    private static OptionalInt majorVersion(byte[] header) {
        // A file named .class that's too short or lacks the magic number isn't a class, such as a placeholder
        if (header.length < BYTES_PER_CLASS_FILE_HEADER || Ints.fromByteArray(header) != BYTECODE_IDENTIFIER) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(0xFFFF & Shorts.fromBytes(header[MAJOR_VERSION_START], header[MAJOR_VERSION_START + 1]));
    }
}
