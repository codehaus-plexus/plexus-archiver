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

package org.codehaus.plexus.archiver.manager;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipMethod;
import org.codehaus.plexus.archiver.Archiver;
import org.codehaus.plexus.archiver.ArchiverException;
import org.codehaus.plexus.archiver.TestSupport;
import org.codehaus.plexus.archiver.UnArchiver;
import org.codehaus.plexus.archiver.tar.TarArchiver;
import org.codehaus.plexus.archiver.tar.TarUnArchiver;
import org.codehaus.plexus.archiver.util.DefaultArchivedFileSet;
import org.codehaus.plexus.archiver.xz.XZArchiver;
import org.codehaus.plexus.archiver.zip.ZipUnArchiver;
import org.codehaus.plexus.archiver.zstd.ZstdArchiver;
import org.codehaus.plexus.components.io.resources.PlexusIoArchivedResourceCollection;
import org.codehaus.plexus.components.io.resources.PlexusIoCompressedFileResourceCollection;
import org.codehaus.plexus.components.io.resources.PlexusIoResource;
import org.codehaus.plexus.components.io.resources.PlexusIoResourceCollection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs in its own Surefire execution, without {@code org.tukaani:xz} and {@code com.github.luben:zstd-jni}
 * on the class path. Every other run skips it.
 */
@Tag("without-optional-compressors")
@EnabledIfSystemProperty(named = "withoutOptionalCompressors", matches = "true")
class WithoutOptionalCompressorsTest extends TestSupport {

    private static final List<String> XZ_HINTS = List.of("tar.xz", "txz", "xz");

    private static final List<String> ZSTD_HINTS = List.of("tar.zst", "tzst", "zst");

    @TempDir
    private Path tempDir;

    private Path source;

    @BeforeEach
    void createSource() throws IOException {
        source = Files.writeString(tempDir.resolve("in.txt"), "content");
    }

    @Test
    void librariesAreAbsent() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.tukaani.xz.XZInputStream"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.github.luben.zstd.ZstdInputStream"));
    }

    private Stream<ArchiverManager> managers() throws Exception {
        return Stream.of(new ServiceLoaderArchiverManager(), lookup(ArchiverManager.class));
    }

    @Test
    void everyComponentCanStillBeCreated() throws Exception {
        for (ArchiverManager manager : managers().toList()) {
            assertContainsOptionalHints(manager.getAvailableArchivers());
            assertContainsOptionalHints(manager.getAvailableUnArchivers());
            assertContainsOptionalHints(manager.getAvailableResourceCollections());
            for (String hint : manager.getAvailableArchivers()) {
                manager.getArchiver(hint);
            }
            for (String hint : manager.getAvailableUnArchivers()) {
                manager.getUnArchiver(hint);
            }
            for (String hint : manager.getAvailableResourceCollections()) {
                manager.getResourceCollection(hint);
            }
        }
    }

    private static void assertContainsOptionalHints(Collection<String> hints) {
        assertTrue(hints.containsAll(XZ_HINTS), hints::toString);
        assertTrue(hints.containsAll(ZSTD_HINTS), hints::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "jar", "tar", "tar.gz", "tar.bz2", "tar.snappy"})
    void otherFormatsStillWork(String hint) throws Exception {
        int run = 0;
        for (ArchiverManager manager : managers().toList()) {
            Path archive = tempDir.resolve(run + "." + hint);
            Archiver archiver = manager.getArchiver(hint);
            archiver.addFile(source.toFile(), "in.txt");
            archiver.setDestFile(archive.toFile());
            archiver.createArchive();

            File output = Files.createDirectory(tempDir.resolve("out" + run++)).toFile();
            UnArchiver unArchiver = manager.getUnArchiver(hint);
            unArchiver.setSourceFile(archive.toFile());
            unArchiver.setDestDirectory(output);
            unArchiver.extract();
            assertEquals("content", Files.readString(output.toPath().resolve("in.txt")));
        }
    }

    static Stream<String> optionalHints() {
        return Stream.concat(XZ_HINTS.stream(), ZSTD_HINTS.stream());
    }

    private static String artifact(String hint) {
        return XZ_HINTS.contains(hint) ? "org.tukaani:xz" : "com.github.luben:zstd-jni";
    }

    private static void assertNamesArtifact(String artifact, ArchiverException e) {
        assertTrue(e.getMessage().contains(artifact), e.getMessage());
    }

    @ParameterizedTest
    @MethodSource("optionalHints")
    void creationFailsWithoutLeavingAFile(String hint) throws Exception {
        for (ArchiverManager manager : managers().toList()) {
            Path archive = tempDir.resolve("new." + hint);
            Archiver archiver = manager.getArchiver(hint);
            archiver.addFile(source.toFile(), "in.txt");
            archiver.setDestFile(archive.toFile());

            assertNamesArtifact(artifact(hint), assertThrows(ArchiverException.class, archiver::createArchive));
            assertFalse(Files.exists(archive));
        }
    }

    @ParameterizedTest
    @MethodSource("optionalHints")
    void extractionFailsWithoutLeavingAFile(String hint) throws Exception {
        Path archive = Files.write(tempDir.resolve("broken." + hint), new byte[32]);
        for (ArchiverManager manager : managers().toList()) {
            UnArchiver unArchiver = manager.getUnArchiver(hint);
            unArchiver.setSourceFile(archive.toFile());
            Path output = tempDir.resolve("output");
            if (hint.equals("xz") || hint.equals("zst")) {
                unArchiver.setDestFile(output.toFile());
            } else {
                Files.createDirectories(output);
                unArchiver.setDestDirectory(output.toFile());
            }

            assertNamesArtifact(artifact(hint), assertThrows(ArchiverException.class, unArchiver::extract));
            if (Files.isDirectory(output)) {
                try (Stream<Path> files = Files.list(output)) {
                    assertEquals(0, files.count());
                }
            } else {
                assertFalse(Files.exists(output));
            }
        }
    }

    @ParameterizedTest
    @MethodSource("optionalHints")
    void resourceCollectionFails(String hint) throws Exception {
        File archive =
                Files.write(tempDir.resolve("broken." + hint), new byte[32]).toFile();
        for (ArchiverManager manager : managers().toList()) {
            PlexusIoResourceCollection collection = manager.getResourceCollection(hint);
            if (collection instanceof PlexusIoArchivedResourceCollection archived) {
                archived.setFile(archive);
            } else {
                ((PlexusIoCompressedFileResourceCollection) collection).setFile(archive);
            }

            assertNamesArtifact(artifact(hint), assertThrows(ArchiverException.class, () -> readAll(collection)));
        }
    }

    private static void readAll(PlexusIoResourceCollection collection) throws IOException {
        var resources = collection.getResources();
        while (resources.hasNext()) {
            PlexusIoResource resource = resources.next();
            try (InputStream contents = resource.getContents()) {
                contents.readAllBytes();
            }
        }
    }

    @Test
    void directlyConstructedArchiversFailTheSameWay() {
        for (TarArchiver.TarCompressionMethod method :
                Set.of(TarArchiver.TarCompressionMethod.xz, TarArchiver.TarCompressionMethod.zstd)) {
            TarArchiver archiver = new TarArchiver();
            archiver.setCompression(method);
            assertCreationFails(archiver, method.name().equals("xz") ? "org.tukaani:xz" : "com.github.luben:zstd-jni");
        }
        assertCreationFails(new XZArchiver(), "org.tukaani:xz");
        assertCreationFails(new ZstdArchiver(), "com.github.luben:zstd-jni");
    }

    private void assertCreationFails(Archiver archiver, String artifact) {
        Path archive = tempDir.resolve("direct.bin");
        archiver.addFile(source.toFile(), "in.txt");
        archiver.setDestFile(archive.toFile());
        assertNamesArtifact(artifact, assertThrows(ArchiverException.class, archiver::createArchive));
        assertFalse(Files.exists(archive));
    }

    @Test
    void existingDestinationIsLeftAlone() throws IOException {
        byte[] previous = "previous".getBytes(StandardCharsets.UTF_8);
        Path archive = Files.write(tempDir.resolve("old.tar.zst"), previous);
        TarArchiver archiver = new TarArchiver();
        archiver.setCompression(TarArchiver.TarCompressionMethod.zstd);
        archiver.addFile(source.toFile(), "in.txt");
        archiver.setDestFile(archive.toFile());

        assertThrows(ArchiverException.class, archiver::createArchive);
        assertArrayEquals(previous, Files.readAllBytes(archive));
    }

    @Test
    void tarUnArchiverConfiguredDirectlyFails() throws IOException {
        TarUnArchiver unArchiver = new TarUnArchiver(
                Files.write(tempDir.resolve("broken.tar"), new byte[32]).toFile());
        unArchiver.setCompression(TarUnArchiver.UntarCompressionMethod.XZ);
        unArchiver.setDestDirectory(tempDir.resolve("out").toFile());

        assertNamesArtifact("org.tukaani:xz", assertThrows(ArchiverException.class, unArchiver::extract));
    }

    @ParameterizedTest
    @ValueSource(strings = {"tar.xz", "txz", "tar.zst", "tzst"})
    void addingAnArchivedFileSetLeavesTheDestinationAlone(String hint) throws Exception {
        byte[] previous = "previous".getBytes(StandardCharsets.UTF_8);
        File nested =
                Files.write(tempDir.resolve("nested." + hint), new byte[32]).toFile();
        for (ArchiverManager manager : managers().toList()) {
            for (String outer : List.of("zip", "tar", "tar.gz")) {
                Path archive = Files.write(tempDir.resolve("old." + outer), previous);
                Archiver archiver = manager.getArchiver(outer);
                archiver.setDestFile(archive.toFile());
                archiver.addFile(source.toFile(), "in.txt");

                assertNamesArtifact(
                        hint.endsWith("xz") ? "org.tukaani:xz" : "com.github.luben:zstd-jni",
                        assertThrows(
                                ArchiverException.class,
                                () -> archiver.addArchivedFileSet(DefaultArchivedFileSet.archivedFileSet(nested))));
                assertArrayEquals(previous, Files.readAllBytes(archive));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"XZ", "ZSTD", "ZSTD_DEPRECATED"})
    void zipEntryFailsInAResourceCollection(String method) throws Exception {
        Path zip = zipWithEntry(method);
        for (ArchiverManager manager : managers().toList()) {
            PlexusIoResourceCollection collection = manager.getResourceCollection("zip");
            ((PlexusIoArchivedResourceCollection) collection).setFile(zip.toFile());

            assertNamesArtifact(
                    method.equals("XZ") ? "org.tukaani:xz" : "com.github.luben:zstd-jni",
                    assertThrows(ArchiverException.class, () -> readAll(collection)));
        }
    }

    private Path zipWithEntry(String method) throws IOException {
        Path zip = tempDir.resolve("in.zip");
        ZipArchiveEntry entry = new ZipArchiveEntry("in.txt");
        entry.setMethod(ZipMethod.valueOf(method).getCode());
        entry.setSize(4);
        entry.setCompressedSize(4);
        entry.setCrc(0);
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(zip);
                InputStream raw = new ByteArrayInputStream(new byte[4])) {
            out.addRawArchiveEntry(entry, raw);
        }
        return zip;
    }

    @ParameterizedTest
    @ValueSource(strings = {"XZ", "ZSTD", "ZSTD_DEPRECATED"})
    void zipEntryFailsWithoutLeavingAFile(String method) throws IOException {
        Path zip = zipWithEntry(method);
        ZipUnArchiver unArchiver = new ZipUnArchiver(zip.toFile());
        Path output = Files.createDirectory(tempDir.resolve("unzipped"));
        unArchiver.setDestDirectory(output.toFile());

        assertNamesArtifact(
                method.equals("XZ") ? "org.tukaani:xz" : "com.github.luben:zstd-jni",
                assertThrows(ArchiverException.class, unArchiver::extract));
        assertFalse(Files.exists(output.resolve("in.txt")));
    }
}
