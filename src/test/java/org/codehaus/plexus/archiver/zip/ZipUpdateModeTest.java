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

package org.codehaus.plexus.archiver.zip;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import org.codehaus.plexus.archiver.ArchiverException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ZipUpdateModeTest {

    @TempDir
    private Path tempDir;

    @Test
    void updateReplacesTheArchiveAndRemovesTheTemporaryFile() throws IOException {
        Path first = Files.writeString(tempDir.resolve("first.txt"), "first");
        Path second = Files.writeString(tempDir.resolve("second.txt"), "second");
        Path directory = Files.createDirectory(tempDir.resolve("out"));
        Path zip = directory.resolve("archive.zip");

        ZipArchiver archiver = new ZipArchiver();
        archiver.addFile(first.toFile(), "first.txt");
        archiver.setDestFile(zip.toFile());
        archiver.createArchive();

        ZipArchiver update = new ZipArchiver();
        update.setUpdateMode(true);
        update.addFile(second.toFile(), "second.txt");
        update.setDestFile(zip.toFile());
        update.createArchive();

        try (ZipFile result = new ZipFile(zip.toFile())) {
            assertNotNull(result.getEntry("second.txt"));
        }
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(List.of(zip), files.toList());
        }
    }

    @Test
    void failedUpdateRestoresTheOldArchive() throws IOException {
        Path first = Files.writeString(tempDir.resolve("first.txt"), "first");
        Path second = Files.writeString(tempDir.resolve("second.txt"), "second");
        Path directory = Files.createDirectory(tempDir.resolve("out"));
        Path zip = directory.resolve("archive.zip");

        ZipArchiver archiver = new ZipArchiver();
        archiver.addFile(first.toFile(), "first.txt");
        archiver.setDestFile(zip.toFile());
        archiver.createArchive();
        byte[] original = Files.readAllBytes(zip);

        ZipArchiver update = new ZipArchiver() {
            @Override
            protected void initZipOutputStream(ConcurrentJarCreator zOut) throws IOException {
                throw new IOException("failure after the old archive was renamed");
            }
        };
        update.setUpdateMode(true);
        update.addFile(second.toFile(), "second.txt");
        update.setDestFile(zip.toFile());

        assertThrows(ArchiverException.class, update::createArchive);
        assertArrayEquals(original, Files.readAllBytes(zip));
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(List.of(zip), files.toList());
        }
    }
}
