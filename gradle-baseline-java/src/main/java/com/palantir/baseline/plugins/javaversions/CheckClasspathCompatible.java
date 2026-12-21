/*
 * (c) Copyright 2024 Palantir Technologies Inc. All rights reserved.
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

import com.palantir.baseline.plugins.javaversions.BytecodeVersions.ExampleClass;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.gradle.api.DefaultTask;
import org.gradle.api.artifacts.ArtifactCollection;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.component.ComponentIdentifier;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.artifacts.type.ArtifactTypeDefinition;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.specs.Spec;
import org.gradle.api.specs.Specs;
import org.gradle.api.tasks.Console;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/** Fails if a jar on a classpath has classes compiled for a newer Java than {@link #getJavaVersion()}. */
@DisableCachingByDefault(because = """
    Checking the bytecode versions is faster than fetching the result from a remote build cache\
    """)
public abstract class CheckClasspathCompatible extends DefaultTask {
    private static final String GRADLE_API_JAR_PREFIX = "gradle-api-";

    @Console
    public abstract Property<String> getClasspathName();

    @Input
    public abstract Property<ChosenJavaVersion> getJavaVersion();

    /**
     * The {@link BytecodeVersions} of each jar, in classpath order. Set with {@link #from}, together with {@link
     * #getBytecodeVersionsArtifacts()}.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract ConfigurableFileCollection getBytecodeVersions();

    /**
     * The resolved {@link #getBytecodeVersions()}, which tell the failure message which component each jar is. Set with
     * {@link #from}, together with {@link #getBytecodeVersions()}.
     */
    @Internal
    public abstract SetProperty<ResolvedArtifactResult> getBytecodeVersionsArtifacts();

    /** Written when the classpath is compatible, so the task is up to date until the classpath or version changes. */
    @OutputFile
    public abstract RegularFileProperty getMarkerFile();

    /** Checks every jar of {@code configuration}. */
    public final void from(Configuration configuration) {
        from(configuration, Specs.satisfyAll());
    }

    /** Checks the jars of {@code configuration}'s components that match {@code componentFilter}. */
    public final void from(Configuration configuration, Spec<? super ComponentIdentifier> componentFilter) {
        ArtifactCollection bytecodeVersions = configuration
                .getIncoming()
                .artifactView(view -> {
                    view.attributes(attributes -> attributes.attribute(
                            ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, BytecodeVersionsTransform.ARTIFACT_TYPE));
                    view.componentFilter(componentFilter);
                })
                .getArtifacts();
        getBytecodeVersions().from(bytecodeVersions.getArtifactFiles());
        getBytecodeVersionsArtifacts().set(bytecodeVersions.getResolvedArtifacts());
    }

    @TaskAction
    public final void action() throws IOException {
        int maxMajorVersion = getJavaVersion().get().asBytecodeMajorVersion();

        List<String> exampleBadClassesPerJar = new ArrayList<>();
        for (ResolvedArtifactResult bytecodeVersionsArtifact :
                getBytecodeVersionsArtifacts().get()) {
            File bytecodeVersionsFile = bytecodeVersionsArtifact.getFile();
            // The Gradle API jar comes from the Gradle that runs the build, which provides it at runtime, so its
            // bytecode doesn't depend on the project's Java version
            if (BytecodeVersionsTransform.jarFileName(bytecodeVersionsFile).startsWith(GRADLE_API_JAR_PREFIX)) {
                continue;
            }
            BytecodeVersions.read(bytecodeVersionsFile.toPath())
                    .highestAbove(maxMajorVersion)
                    .map(ExampleClass::describe)
                    .ifPresent(exampleBadClass ->
                            exampleBadClassesPerJar.add(jarName(bytecodeVersionsArtifact) + ": " + exampleBadClass));
        }

        if (!exampleBadClassesPerJar.isEmpty()) {
            throw new RuntimeException(String.format(
                    """
                    The %s classpath has the following jars which contain classes that have too high a java language \
                    version. We're expecting the bytecode major version to be no more than %d for java language \
                    version %d. Examples classes in each jar:

                    %s\
                    """,
                    getClasspathName().get(),
                    maxMajorVersion,
                    getJavaVersion().get().javaLanguageVersion().asInt(),
                    String.join("\n", exampleBadClassesPerJar)));
        }

        Files.writeString(getMarkerFile().get().getAsFile().toPath(), "");
    }

    /**
     * The jar's file name and, unless it's a file dependency, its component, such as {@code spring-core-6.1.5.jar
     * (org.springframework:spring-core:6.1.5)} or {@code app.jar (project :app)}.
     */
    private static String jarName(ResolvedArtifactResult bytecodeVersionsArtifact) {
        String jarFileName = BytecodeVersionsTransform.jarFileName(bytecodeVersionsArtifact.getFile());
        String component =
                bytecodeVersionsArtifact.getId().getComponentIdentifier().getDisplayName();
        return jarFileName.equals(component) ? jarFileName : jarFileName + " (" + component + ")";
    }
}
