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
package org.codehaus.plexus.archiver;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.stream.Stream;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Changes directories between entries to ensure cached spellings never replace filesystem validation. */
class ExtractionPathCacheTest {
    /** Temporary directory containing the extraction roots, link targets, and source fixture. */
    @TempDir
    Path temp;

    /** A sequence of archive entries and filesystem changes to perform during one extraction. */
    @FunctionalInterface
    private interface Entries {
        /**
         * Runs the sequence against the active extractor.
         *
         * @param extractor the extractor whose directory cache is active
         * @throws IOException if an entry or fixture operation fails
         */
        void extract(Extractor extractor) throws IOException;
    }

    /** Exercises the shared extraction code with an in-memory entry stream. */
    private static class Extractor extends AbstractUnArchiver {
        /** The entry sequence supplied by the current test. */
        Entries entries;

        /** Runs the configured sequence and reports I/O failures as extraction failures. */
        @Override
        protected void execute() {
            try {
                entries.extract(this);
            } catch (IOException e) {
                throw new ArchiverException("Cannot extract fixture", e);
            }
        }

        /**
         * Runs the same fixture sequence through the explicit-directory extraction entry point.
         *
         * @param path the archive prefix supplied by the test
         * @param outputDirectory the destination supplied by the test
         */
        @Override
        protected void execute(String path, File outputDirectory) {
            execute();
        }

        /**
         * Extracts a one-byte regular file into the configured destination.
         *
         * @param name the entry name passed to the shared extractor
         * @throws IOException if resolving or writing the file fails
         */
        void write(String name) throws IOException {
            extractFile(
                    getSourceFile(),
                    getDestDirectory(),
                    new ByteArrayInputStream(new byte[] {1}),
                    name,
                    new Date(),
                    false,
                    null,
                    null,
                    null);
        }

        /**
         * Starts an extraction through the selected public entry point.
         *
         * @param explicitDirectory whether to pass the configured destination to the extraction call
         */
        void run(boolean explicitDirectory) {
            if (explicitDirectory) {
                extract("", getDestDirectory());
            } else {
                extract();
            }
        }
    }

    /**
     * Configures a fixture extractor with a temporary source file.
     *
     * @param root the destination directory
     * @return the extractor to which the test can assign an entry sequence
     * @throws IOException if the temporary source file cannot be created
     */
    private Extractor extractor(Path root) throws IOException {
        Extractor extractor = new Extractor();
        extractor.setDestDirectory(root.toFile());
        extractor.setSourceFile(Files.createTempFile(temp, "source", ".archive").toFile());
        return extractor;
    }

    /**
     * Creates a symbolic link for the fixture, skipping the test if link creation is unavailable.
     *
     * @param link the path at which to create the link
     * @param target the target stored in the link
     * @throws IOException handled as a skipped test if link creation fails
     */
    private void symlink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "Symbolic links unavailable: " + e);
        }
    }

    /**
     * Checks that replacing a previously used directory with a link cannot redirect the next write outside the root.
     *
     * @param explicitDirectory whether to pass the destination explicitly to the extraction call
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void observesDirectoryReplacedBySymlinkWithinExtraction(boolean explicitDirectory) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Extractor extractor = extractor(root);
        extractor.entries = current -> {
            current.write("parent/first");
            Files.move(root.resolve("parent"), root.resolve("saved"));
            symlink(root.resolve("parent"), outside);
            assertThrows(ArchiverException.class, () -> current.write("parent/new/file"));
            assertArrayEquals(new byte[] {1}, Files.readAllBytes(root.resolve("saved/first")));
        };
        extractor.run(explicitDirectory);
        try (Stream<Path> files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
    }

    /**
     * Checks that the next sibling resolves to the moved directory when its old name becomes a link.
     *
     * @param explicitDirectory whether to pass the destination explicitly to the extraction call
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resolvesExistingParentAgainAfterAncestorMoves(boolean explicitDirectory) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path parent = Files.createDirectory(root.resolve("parent"));
        Files.createDirectory(parent.resolve("nested"));
        Extractor extractor = extractor(root);
        extractor.entries = current -> {
            current.write("parent/nested/first");
            Path moved = Files.move(parent, root.resolve("moved"));
            symlink(parent, moved);

            Path sibling = current.resolveExtractionPath(root.toFile(), "parent/nested/second");
            assertEquals(moved.resolve("nested").toRealPath().resolve("second"), sibling);
        };
        extractor.run(explicitDirectory);
    }

    /**
     * Checks a formerly missing parent again when it appears as a symbolic link between entries.
     *
     * @param explicitDirectory whether to pass the destination explicitly to the extraction call
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void observesPreviouslyMissingParent(boolean explicitDirectory) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Extractor extractor = extractor(root);
        extractor.entries = current -> {
            current.write("missing/../first");
            symlink(root.resolve("missing"), outside);
            assertThrows(ArchiverException.class, () -> current.write("missing/new/file"));
        };
        extractor.run(explicitDirectory);
        try (Stream<Path> files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
    }

    /**
     * Verifies that a reused extractor observes the current link target after both failed and successful runs.
     *
     * @param explicitDirectory whether to pass the destination explicitly to the extraction call
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void canReuseExtractorAfterFailureAndSuccess(boolean explicitDirectory) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path first = Files.createDirectory(root.resolve("first"));
        Path second = Files.createDirectory(root.resolve("second"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path link = root.resolve("link");
        symlink(link, first);
        Extractor extractor = extractor(root);
        extractor.entries = current -> {
            current.write("link/before");
            Files.delete(link);
            symlink(link, outside);
            current.write("link/rejected");
        };
        assertThrows(ArchiverException.class, () -> extractor.run(explicitDirectory));
        assertTrue(Files.exists(first.resolve("before")));

        Files.delete(link);
        symlink(link, second);
        extractor.entries = current -> current.write("link/after");
        extractor.run(explicitDirectory);
        assertTrue(Files.exists(second.resolve("after")));

        Files.delete(link);
        symlink(link, first);
        extractor.entries = current -> current.write("link/reused");
        extractor.run(explicitDirectory);
        assertTrue(Files.exists(first.resolve("reused")));
        assertFalse(Files.exists(second.resolve("reused")));
        try (Stream<Path> files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
    }
}
