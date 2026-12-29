/*
 * Copyright 2026 The plexus developers.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.codehaus.plexus.archiver.tar;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.io.IOUtils;
import org.codehaus.plexus.archiver.Archiver;
import org.codehaus.plexus.archiver.ArchiverException;
import org.codehaus.plexus.archiver.UnArchiver;
import org.codehaus.plexus.archiver.manager.ServiceLoaderArchiverManager;
import org.codehaus.plexus.archiver.util.DefaultArchivedFileSet;
import org.codehaus.plexus.components.io.fileselectors.FileSelector;
import org.codehaus.plexus.components.io.resources.PlexusIoResourceCollection;
import org.codehaus.plexus.components.io.resources.proxy.PlexusIoProxyResourceCollection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TarStreamTest {
    @TempDir
    Path temp;

    private final ServiceLoaderArchiverManager manager = new ServiceLoaderArchiverManager();
    private final byte[] contents = {1, 2, 3};
    private InputStream stream;

    static Stream<Arguments> formats() {
        return Stream.of("tar", "tar.gz", "tar.bz2", "tar.snappy", "tar.xz", "tar.zst")
                .flatMap(format -> Stream.of(Arguments.of(format, false), Arguments.of(format, true)));
    }

    private File createTar(String format) throws Exception {
        File source = temp.resolve("source." + format).toFile();
        Archiver archiver = manager.getArchiver(source);
        archiver.setDestFile(source);
        archiver.addFile(Files.write(temp.resolve("input"), contents).toFile(), "data");
        archiver.createArchive();
        return source;
    }

    @Test
    void closesSourceWhenDecompressorFailsToOpen() throws Exception {
        IOException failure = new IOException("invalid header");
        TarFile tar = new TarFile(Files.createFile(temp.resolve("input.tar")).toFile()) {
            @Override
            protected InputStream getInputStream(File file) throws IOException {
                stream = super.getInputStream(file);
                throw failure;
            }
        };
        assertSame(failure, assertThrows(IOException.class, tar::getEntries));
        assertThrows(IOException.class, stream::read);
    }

    @Test
    void selectorReadsEntryNamedInPlatformEncoding() throws Exception {
        String name = "caf\u00e9";
        Charset charset = Charset.defaultCharset();
        assumeTrue(charset.newEncoder().canEncode(name));
        Path source = temp.resolve("source.tar");
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(source), charset.name())) {
            TarArchiveEntry entry = new TarArchiveEntry(name);
            entry.setSize(contents.length);
            out.putArchiveEntry(entry);
            out.write(contents);
            out.closeArchiveEntry();
        }
        byte[] selected = new byte[contents.length];
        TarUnArchiver extractor = new TarUnArchiver(source.toFile());
        extractor.setDestDirectory(Files.createDirectory(temp.resolve("output")).toFile());
        extractor.setFileSelectors(new FileSelector[] {
            file -> {
                try (InputStream in = file.getContents()) {
                    IOUtils.readFully(in, selected);
                }
                return true;
            }
        });

        extractor.extract();

        assertArrayEquals(contents, selected);
    }

    @ParameterizedTest
    @MethodSource("formats")
    void closesSelectorStream(String format, boolean fail) throws Exception {
        File source = createTar(format);
        UnArchiver extractor = manager.getUnArchiver(source);
        extractor.setSourceFile(source);
        Path output = Files.createDirectory(temp.resolve("output"));
        extractor.setDestDirectory(output.toFile());
        IOException failure = new IOException("selector failed");
        extractor.setFileSelectors(new FileSelector[] {
            file -> {
                stream = file.getContents();
                assertEquals(1, stream.read());
                if (fail) {
                    throw failure;
                }
                return true;
            }
        });

        if (fail) {
            assertSame(
                    failure,
                    assertThrows(ArchiverException.class, extractor::extract).getCause());
        } else {
            extractor.extract();
            assertArrayEquals(contents, Files.readAllBytes(output.resolve("data")));
        }
        assertThrows(IOException.class, stream::read);
    }

    @ParameterizedTest
    @MethodSource("formats")
    void closesArchivedFileSet(String format, boolean fail) throws Exception {
        File source = createTar(format);
        TarArchiver archiver = new TarArchiver() {
            @Override
            public void addResources(PlexusIoResourceCollection collection) {
                PlexusIoTarFileResourceCollection tar =
                        (PlexusIoTarFileResourceCollection) ((PlexusIoProxyResourceCollection) collection).getSrc();
                TarFile reader = tar.newTarFile(source);
                tar.tarFile = new TarFile(source) {
                    @Override
                    protected InputStream getInputStream(File file) throws IOException {
                        // Observe the stream below the TAR reader, where EOF and close are distinguishable.
                        stream = new BufferedInputStream(reader.getInputStream(file));
                        return stream;
                    }
                };
                super.addResources(collection);
            }
        };
        archiver.setDestFile(temp.resolve("output.tar").toFile());
        DefaultArchivedFileSet files = new DefaultArchivedFileSet(source);
        IllegalStateException failure = new IllegalStateException("selector failed");
        if (fail) {
            files.setFileSelectors(new FileSelector[] {
                file -> {
                    throw failure;
                }
            });
        }
        archiver.addArchivedFileSet(files);

        if (fail) {
            assertSame(failure, assertThrows(IllegalStateException.class, archiver::createArchive));
        } else {
            archiver.createArchive();
        }
        assertThrows(IOException.class, stream::read);
    }

    @Test
    void leavesCallerCollectionOpen() throws Exception {
        boolean[] closed = new boolean[1];
        PlexusIoTarFileResourceCollection collection = new PlexusIoTarFileResourceCollection() {
            @Override
            public void close() throws IOException {
                closed[0] = true;
                super.close();
            }
        };
        collection.setFile(createTar("tar"));
        TarArchiver archiver = new TarArchiver();
        archiver.setDestFile(temp.resolve("output.tar").toFile());
        archiver.addResources(collection);
        archiver.createArchive();
        assertFalse(closed[0]);
        collection.close();
    }
}
