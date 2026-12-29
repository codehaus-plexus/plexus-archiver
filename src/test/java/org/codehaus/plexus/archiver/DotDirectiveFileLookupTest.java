/*
 * Copyright MojoHaus and Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package org.codehaus.plexus.archiver;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.codehaus.plexus.archiver.diags.TrackingArchiver;
import org.codehaus.plexus.util.FileUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Compares the dot files that {@link DotDirectiveArchiveFinalizer} reads with the ones plexus-utils finds.
 */
class DotDirectiveFileLookupTest {

    @TempDir
    private Path tempDir;

    @ParameterizedTest
    @ValueSource(
            strings = {
                ".plxarc",
                ".PLXARC",
                "",
                "*.ext",
                "?plxarc",
                "sub/",
                "sub/.plx",
                "sub\\.plx",
                "**/.plx",
                ".plxarc,other",
                " other ",
                "missing"
            })
    void sameFilesInTheSameOrder(String prefix) throws IOException {
        List<String> names = List.of(
                ".plxarc",
                ".plxarc-2",
                ".plxarc.ext",
                "other",
                "otherwise",
                "CVS",
                ".gitignore",
                "sub/.plxarc",
                "sub/deeper/.plxarc",
                ".plxarc-dir/inside");
        for (int i = 0; i < names.size(); i++) {
            Path file = tempDir.resolve(names.get(i));
            Files.createDirectories(file.getParent());
            // each file names a directory of its own, which shows which files were read
            Files.createDirectories(tempDir.resolve("d" + i));
            Files.writeString(file, "d" + i + "\n");
        }

        List<File> expected = FileUtils.getFiles(tempDir.toFile(), prefix + "*", null).stream()
                .map(file -> {
                    try {
                        return new File(
                                tempDir.toFile(),
                                Files.readString(file.toPath()).trim());
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                })
                .toList();

        TrackingArchiver archiver = new TrackingArchiver();
        new DotDirectiveArchiveFinalizer(tempDir.toFile(), prefix).finalizeArchiveCreation(archiver);

        assertEquals(
                expected,
                archiver.added.stream()
                        .map(addition -> ((FileSet) addition.resource).getDirectory())
                        .toList());
    }

    @Test
    void missingDirectoryIsRejected() {
        DotDirectiveArchiveFinalizer finalizer =
                new DotDirectiveArchiveFinalizer(tempDir.resolve("missing").toFile());

        assertThrows(IllegalStateException.class, () -> finalizer.finalizeArchiveCreation(new TrackingArchiver()));
    }
}
