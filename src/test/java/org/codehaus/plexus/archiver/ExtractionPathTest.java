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
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveOutputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.io.IOUtils;
import org.codehaus.plexus.archiver.gzip.GZipUnArchiver;
import org.codehaus.plexus.archiver.jar.JarUnArchiver;
import org.codehaus.plexus.archiver.manager.ServiceLoaderArchiverManager;
import org.codehaus.plexus.archiver.tar.TarUnArchiver;
import org.codehaus.plexus.archiver.zip.ZipUnArchiver;
import org.codehaus.plexus.components.io.filemappers.FileMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.codehaus.plexus.archiver.TestFiles.readString;
import static org.codehaus.plexus.archiver.TestFiles.writeString;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Exercises the shared path policy through both archive readers and the protected extraction hook. */
class ExtractionPathTest {
    /** The modification time assigned to fixture entries, in milliseconds since the epoch. */
    private static final long ENTRY_TIME_MILLIS = 1234567000000L;

    /** The extraction entry point exercised by a fixture. */
    enum Format {
        /** The protected extraction hook, supplied with an in-memory member. */
        SHARED,
        /** The TAR reader. */
        TAR,
        /** The ZIP reader. */
        ZIP,
        /** The JAR reader, using a ZIP-format fixture. */
        JAR
    }

    /** The archive member type written by the fixture. */
    enum Kind {
        /** A regular file with UTF-8 content. */
        FILE,
        /** A directory entry. */
        DIRECTORY,
        /** A symbolic link whose value specifies its target. */
        SYMLINK
    }

    /** Temporary directory for archives, extraction roots, and link targets. */
    @TempDir
    Path temp;

    /**
     * Supplies ordinary entry types for each extraction entry point.
     *
     * @return the combinations of format and regular-file or directory entry
     */
    private static Stream<Arguments> ordinaryEntries() {
        return Arrays.stream(Format.values())
                .flatMap(format -> Stream.of(Kind.FILE, Kind.DIRECTORY).map(kind -> Arguments.of(format, kind)));
    }

    /**
     * Supplies final-link collisions for both overwrite settings.
     *
     * @return the format, entry type, target location, and overwrite setting
     */
    private static Stream<Arguments> finalLinks() {
        return Arrays.stream(Format.values())
                .flatMap(format -> Arrays.stream(Kind.values())
                        .flatMap(kind -> Stream.of("inside", "outside", "missing")
                                .flatMap(target -> Stream.of(false, true)
                                        .map(overwrite -> Arguments.of(format, kind, target, overwrite)))));
    }

    /**
     * Supplies Windows paths rooted on the current drive with each supported slash spelling.
     *
     * @return the format, slash spelling, and whether the mapped path is inside the root
     */
    private static Stream<Arguments> windowsRootedMappings() {
        return Arrays.stream(Format.values())
                .flatMap(format -> Stream.of("rooted", "rooted-forward")
                        .flatMap(spelling ->
                                Stream.of(false, true).map(contained -> Arguments.of(format, spelling, contained))));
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
     * Creates an NTFS directory junction named {@code assets} using the native Windows command.
     *
     * @param directory the directory in which to create the junction
     * @param target the directory to which the junction will point
     * @return the junction path
     * @throws IOException if the file store cannot be inspected or the command cannot be started or read
     * @throws InterruptedException if interrupted while waiting for the command
     */
    private Path assetsJunction(Path directory, Path target) throws IOException, InterruptedException {
        assumeTrue("NTFS".equalsIgnoreCase(Files.getFileStore(directory).type()), "Requires an NTFS volume");
        Process mklink = new ProcessBuilder(
                        "cmd.exe",
                        "/d",
                        "/c",
                        "mklink",
                        "/j",
                        "assets",
                        directory.relativize(target).toString())
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start();
        String output = IOUtils.toString(mklink.getInputStream(), StandardCharsets.UTF_8);
        assertEquals(0, mklink.waitFor(), output);
        return directory.resolve("assets");
    }

    /**
     * Maps a neutral member name to the requested destination so the archive writer cannot rewrite it.
     *
     * @param format the extraction entry point to exercise
     * @param root the extraction directory
     * @param name the destination name returned by the fixture's mapper
     * @param kind the archive member type
     * @param value the file contents or symbolic-link target, ignored for directories
     * @throws IOException if the archive fixture cannot be created or written
     */
    private void extract(Format format, Path root, String name, Kind kind, String value) throws IOException {
        extract(format, root.toFile(), name, kind, value);
    }

    private void extract(Format format, File root, String name, Kind kind, String value) throws IOException {
        String member = kind == Kind.DIRECTORY ? "member/" : "member";
        prepareMember(format, root, member, kind, value, ignored -> name).extract();
    }

    /**
     * Builds a single-member fixture for the selected reader or shared extraction hook.
     *
     * @param format the extraction entry point to exercise
     * @param root the extraction directory
     * @param member the literal name passed to the archive writer or shared extraction hook
     * @param kind the archive member type
     * @param value the file contents or symbolic-link target, ignored for directories
     * @param mappers the file mappers in application order
     * @return the configured extractor
     * @throws IOException if the archive fixture cannot be created
     */
    private AbstractUnArchiver prepareMember(
            Format format, Path root, String member, Kind kind, String value, FileMapper... mappers)
            throws IOException {
        return prepareMember(format, root.toFile(), member, kind, value, mappers);
    }

    private AbstractUnArchiver prepareMember(
            Format format, File root, String member, Kind kind, String value, FileMapper... mappers)
            throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        Path archive = Files.createTempFile(temp, "path", ".archive");
        AbstractUnArchiver extractor;
        if (format == Format.TAR) {
            try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(archive))) {
                byte type = (byte) (kind == Kind.FILE ? '0' : kind == Kind.DIRECTORY ? '5' : '2');
                TarArchiveEntry entry = new TarArchiveEntry(member, type);
                entry.setModTime(ENTRY_TIME_MILLIS);
                entry.setMode(0755);
                if (kind == Kind.FILE) {
                    entry.setSize(bytes.length);
                } else if (kind == Kind.SYMLINK) {
                    entry.setLinkName(value);
                }
                out.putArchiveEntry(entry);
                if (kind == Kind.FILE) {
                    out.write(bytes);
                }
                out.closeArchiveEntry();
            }
            extractor = new TarUnArchiver();
        } else if (format == Format.ZIP || format == Format.JAR) {
            try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(Files.newOutputStream(archive))) {
                ZipArchiveEntry entry = new ZipArchiveEntry(member);
                entry.setUnixMode((kind == Kind.SYMLINK ? 0120000 : kind == Kind.DIRECTORY ? 0040000 : 0100000) | 0755);
                entry.setTime(ENTRY_TIME_MILLIS);
                out.putArchiveEntry(entry);
                if (kind != Kind.DIRECTORY) {
                    out.write(bytes);
                }
                out.closeArchiveEntry();
            }
            extractor = format == Format.JAR ? new JarUnArchiver() : new ZipUnArchiver();
        } else {
            extractor = new AbstractUnArchiver() {
                /** Passes the synthetic member and its metadata directly to the shared extraction hook. */
                @Override
                protected void execute() {
                    try {
                        extractFile(
                                getSourceFile(),
                                getDestDirectory(),
                                new ByteArrayInputStream(bytes),
                                member,
                                new Date(ENTRY_TIME_MILLIS),
                                kind == Kind.DIRECTORY,
                                0755,
                                kind == Kind.SYMLINK ? value : null,
                                getFileMappers());
                    } catch (IOException e) {
                        throw new ArchiverException("Cannot extract fixture", e);
                    }
                }

                /**
                 * Rejects partial extraction for this single-member fixture.
                 *
                 * @param path the requested archive prefix
                 * @param outputDirectory the requested destination directory
                 * @throws UnsupportedOperationException whenever partial extraction is requested
                 */
                @Override
                protected void execute(String path, File outputDirectory) {
                    throw new UnsupportedOperationException();
                }
            };
        }
        extractor.setSourceFile(archive.toFile());
        extractor.setDestDirectory(root);
        extractor.setFileMappers(mappers);
        return extractor;
    }

    /**
     * Checks that an invalid mapped name is reported with its original spelling and parsing cause.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(
            value = Format.class,
            names = {"TAR", "ZIP"})
    void reportsInvalidMappedEntryName(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        String name = "dir/bad\0name";
        ArchiverException failure =
                assertThrows(ArchiverException.class, () -> extract(format, root, name, Kind.FILE, "content"));
        assertTrue(failure.getMessage().contains(name), failure::getMessage);
        assertInstanceOf(InvalidPathException.class, failure.getCause());
        assertFalse(Files.exists(root.resolve("dir")));
    }

    /**
     * Checks that a literal question mark is reported as invalid on Windows and preserved on Unix.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(
            value = Format.class,
            names = {"TAR", "ZIP"})
    void handlesQuestionMarkInArchiveEntryName(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        String name = "dir/what?.txt";
        if (OS.WINDOWS.isCurrentOs()) {
            ArchiverException failure = assertThrows(
                    ArchiverException.class,
                    () -> prepareMember(format, root, name, Kind.FILE, "content")
                            .extract());
            assertTrue(failure.getMessage().contains(name), failure::getMessage);
            assertInstanceOf(InvalidPathException.class, failure.getCause());
            assertFalse(Files.exists(root.resolve("dir")));
        } else {
            prepareMember(format, root, name, Kind.FILE, "content").extract();
            assertEquals("content", readString(root.resolve(name)));
        }
    }

    /**
     * A missing leaf must not hide the physical location of an existing symlinked parent on Windows.
     *
     * @param format the extraction entry point to exercise
     * @param kind the archive member type
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @MethodSource("ordinaryEntries")
    void rejectsOutsideParentBeforeCreatingDirectories(Format format, Kind kind) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        symlink(root.resolve("redirect"), outside);
        assertThrows(ArchiverException.class, () -> extract(format, root, "redirect/new/entry", kind, "replacement"));
        try (Stream<Path> files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
        assertTrue(Files.isSymbolicLink(root.resolve("redirect")));
    }

    /**
     * Checks that a link to an outside parent leaves its existing file intact.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void rejectsOutsideParentWithoutChangingExistingFile(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path file = writeString(outside.resolve("file"), "original");
        symlink(root.resolve("redirect"), outside);
        assertThrows(ArchiverException.class, () -> extract(format, root, "redirect/file", Kind.FILE, "replacement"));
        assertEquals("original", readString(file));
    }

    /**
     * Directory creation must report a file collision instead of silently retaining the regular file.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void rejectsDirectoryOverExistingFile(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path file = writeString(root.resolve("entry"), "original");
        Files.setLastModifiedTime(file, FileTime.fromMillis(1500000000000L));
        Throwable failure =
                assertThrows(ArchiverException.class, () -> extract(format, root, "entry/", Kind.DIRECTORY, ""));
        while (failure.getCause() != null) {
            failure = failure.getCause();
        }
        assertInstanceOf(java.nio.file.FileAlreadyExistsException.class, failure);
        assertEquals("original", readString(file));
        assertEquals(1500000000000L, Files.getLastModifiedTime(file).toMillis());
    }

    /**
     * Checks that a regular file used as a parent produces a directory error and retains its contents.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void rejectsRegularFileAsParent(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path parent = writeString(root.resolve("parent"), "original");

        ArchiverException failure =
                assertThrows(ArchiverException.class, () -> extract(format, root, "parent/file", Kind.FILE, "content"));
        assertInstanceOf(NotDirectoryException.class, failure.getCause());
        assertEquals("original", readString(parent));
    }

    @ParameterizedTest
    @EnumSource(
            value = Format.class,
            names = {"TAR", "ZIP"})
    void rejectsFileAsDestinationDirectory(Format format) throws Exception {
        Path output = writeString(temp.resolve("output"), "original");
        AbstractUnArchiver extractor = prepareMember(format, output, "entry", Kind.FILE, "content");
        assertThrows(ArchiverException.class, extractor::extract);
        assertEquals("original", readString(output));
    }

    @ParameterizedTest
    @EnumSource(
            value = Format.class,
            names = {"TAR", "ZIP"})
    void createsMissingDestinationDirectory(Format format) throws Exception {
        Path root = temp.resolve("missing/out");
        extract(format, root, "nested/file", Kind.FILE, "content");
        assertEquals("content", readString(root.resolve("nested/file")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"gzip", "bzip2", "snappy", "xz", "zst"})
    void singleFileFormatsUseMissingDestinationAsFile(String format) throws Exception {
        ServiceLoaderArchiverManager manager = new ServiceLoaderArchiverManager();
        File archive = temp.resolve("source." + format).toFile();
        Archiver archiver = manager.getArchiver(format);
        archiver.setDestFile(archive);
        archiver.addFile(writeString(temp.resolve("input"), "content").toFile(), "input");
        archiver.createArchive();

        Path output = temp.resolve("out");
        UnArchiver extractor = manager.getUnArchiver(format);
        extractor.setSourceFile(archive);
        extractor.setDestDirectory(output.toFile());
        extractor.extract();
        assertEquals("content", readString(output));
    }

    /**
     * Checks that GZIP reports a non-directory parent while validating the destination.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @Test
    void gzipRejectsInvalidDestinationDuringSharedValidation() throws Exception {
        Path source = temp.resolve("source.gz");
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(source))) {
            gzip.write("content".getBytes(StandardCharsets.UTF_8));
        }
        Path parent = writeString(temp.resolve("parent"), "original");
        GZipUnArchiver extractor = new GZipUnArchiver(source.toFile());
        extractor.setDestFile(parent.resolve("file").toFile());

        ArchiverException failure = assertThrows(ArchiverException.class, extractor::extract);
        assertEquals("Cannot resolve extraction destination", failure.getMessage());
        assertInstanceOf(NotDirectoryException.class, failure.getCause());
        assertEquals("original", readString(parent));
    }

    /**
     * Windows rooted paths can be non-absolute and must retain Path.resolve semantics through mappers.
     *
     * @param format the extraction entry point to exercise
     * @param spelling the backslash or forward-slash spelling of the rooted path
     * @param contained whether the mapped destination lies inside the extraction directory
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @MethodSource("windowsRootedMappings")
    void preservesWindowsRootedMappings(Format format, String spelling, boolean contained) throws Exception {
        assumeTrue(OS.WINDOWS.isCurrentOs(), "Requires Windows path syntax");
        Path root = Files.createDirectory(temp.resolve("root")).toAbsolutePath();
        Path outside = Files.createDirectory(temp.resolve("outside")).toAbsolutePath();
        Path expected = (contained ? root : outside).resolve("file.txt");
        String rooted = "\\" + root.getRoot().relativize(expected);
        String name = spelling.equals("rooted-forward") ? rooted.replace('\\', '/') : rooted;
        Path path = Paths.get(name);
        assertFalse(path.isAbsolute());
        assertNotNull(path.getRoot());
        if (contained) {
            extract(format, root, name, Kind.FILE, "content");
            assertEquals("content", readString(expected));
            try (Stream<Path> files = Files.list(root)) {
                assertEquals(1, files.count());
            }
        } else {
            assertThrows(ArchiverException.class, () -> extract(format, root, name, Kind.FILE, "content"));
            assertFalse(Files.exists(expected));
            try (Stream<Path> files = Files.list(root)) {
                assertEquals(0, files.count());
            }
        }
        try (Stream<Path> files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
    }

    /**
     * Checks contained and outside mappings when the drive's working directory differs from the extraction root.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnabledOnOs(OS.WINDOWS)
    @EnumSource(Format.class)
    void resolvesDriveRelativeMappingsFromDriveWorkingDirectory(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("out")).toAbsolutePath();
        String volume = root.getRoot().toString();
        assumeTrue(volume.length() == 3 && volume.charAt(1) == ':', "Requires a drive-letter destination");
        String drive = volume.substring(0, 2);
        Path driveDirectory = Paths.get(drive).toAbsolutePath();
        assertNotEquals(driveDirectory, root);

        Path expected = root.resolve("file.txt");
        String contained = drive + driveDirectory.relativize(expected);
        extract(format, root, contained, Kind.FILE, "content");
        assertEquals("content", readString(expected));

        // A bare filename on the same drive is relative to the drive directory, outside the extraction root.
        String bareName = temp.getFileName() + "-outside.txt";
        assertThrows(ArchiverException.class, () -> extract(format, root, drive + bareName, Kind.FILE, "content"));
        assertFalse(Files.exists(root.resolve(bareName)));
    }

    /**
     * Both a safe root alias and a contained directory link must work with nonexistent descendants.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void acceptsAliasesWithMissingDescendants(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path real = Files.createDirectory(root.resolve("real"));
        symlink(root.resolve("redirect"), Paths.get("real"));
        Path alias = temp.resolve("alias");
        symlink(alias, root);
        extract(format, alias, "redirect/new/file", Kind.FILE, "relative");
        extract(format, alias, alias.resolve("redirect/other/file").toString(), Kind.FILE, "absolute");
        assertEquals("relative", readString(real.resolve("new/file")));
        assertEquals("absolute", readString(real.resolve("other/file")));
    }

    /**
     * Checks that a file is written to the approved destination after its directory alias disappears.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @Test
    void writesToDestinationApprovedByOverwriteCheck() throws Exception {
        Path target = Files.createDirectory(temp.resolve("target")).toRealPath();
        Path alias = temp.resolve("assets");
        symlink(alias, target);
        Path expected = target.resolve("new/logo.png");
        AbstractUnArchiver extractor = new ZipUnArchiver() {
            /**
             * Removes the directory alias after the overwrite check to verify which destination the writer uses.
             *
             * @param dir the configured extraction directory
             * @param file the resolved destination supplied to the overwrite check
             * @param entryName the mapped archive name
             * @param entryDate the timestamp of the archive entry
             * @return the overwrite decision for the resolved destination
             * @throws IOException if the overwrite check or removal of the alias fails
             */
            @Override
            protected boolean shouldExtractEntry(File dir, File file, String entryName, Date entryDate)
                    throws IOException {
                assertEquals(expected, file.toPath());
                boolean approved = super.shouldExtractEntry(dir, file, entryName, entryDate);
                Files.delete(alias);
                return approved;
            }
        };
        extractor.setOverwrite(false);
        byte[] content = "logo".getBytes(StandardCharsets.UTF_8);
        extractor.extractFile(
                null,
                temp.toFile(),
                new ByteArrayInputStream(content),
                "assets/new/logo.png",
                new Date(ENTRY_TIME_MILLIS),
                false,
                null,
                null,
                null);
        assertArrayEquals(content, Files.readAllBytes(expected));
    }

    /**
     * Extracts a TAR or ZIP fixture containing {@code assets/logo.png}.
     *
     * @param format the TAR or ZIP reader to exercise
     * @param root the extraction directory
     * @param logo the source file to store as the logo
     * @param explicitDirectory whether the archive includes an {@code assets/} directory entry
     * @return the extractor so its case-mismatch warning count can be inspected
     * @throws IOException if the archive fixture cannot be created or written
     */
    private AbstractUnArchiver extractAssets(Format format, Path root, Path logo, boolean explicitDirectory)
            throws IOException {
        Path archive = Files.createTempFile(temp, "assets", ".archive");
        try (OutputStream bytes = Files.newOutputStream(archive);
                ArchiveOutputStream<ArchiveEntry> out =
                        ArchiveStreamFactory.DEFAULT.createArchiveOutputStream(format.name(), bytes)) {
            if (explicitDirectory) {
                out.putArchiveEntry(out.createArchiveEntry(logo.getParent(), "assets/"));
                out.closeArchiveEntry();
            }
            out.putArchiveEntry(out.createArchiveEntry(logo, "assets/logo.png"));
            Files.copy(logo, out);
            out.closeArchiveEntry();
        }
        AbstractUnArchiver extractor = format == Format.TAR ? new TarUnArchiver() : new ZipUnArchiver();
        extractor.setSourceFile(archive.toFile());
        extractor.setDestDirectory(root.toFile());
        extractor.extract();
        return extractor;
    }

    /**
     * Checks extraction and case warnings for a nested file with and without an explicit parent entry.
     *
     * @param format the extraction entry point to exercise
     * @param useJunction whether the existing parent is an NTFS junction
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @CsvSource({"TAR, false", "ZIP, false", "TAR, true", "ZIP, true"})
    void extractsAssetsWithAndWithoutDirectoryEntry(Format format, boolean useJunction) throws Exception {
        assumeTrue(!useJunction || OS.WINDOWS.isCurrentOs(), "Requires Windows for the junction case");
        Path root = Files.createDirectory(temp.resolve("root"));
        Path target = Files.createDirectory(root.resolve(useJunction ? "target" : "assets"));
        Path assets = useJunction ? assetsJunction(root, target) : target;
        try {
            for (boolean explicitDirectory : new boolean[] {false, true}) {
                Path logo = writeString(temp.resolve("logo.png"), explicitDirectory ? "explicit" : "implicit");
                AbstractUnArchiver extractor = extractAssets(format, root, logo, explicitDirectory);
                assertEquals(0, extractor.casingMessageEmitted.get());
                assertTrue(Files.isSameFile(assets, target));
                assertEquals(readString(logo), readString(target.resolve("logo.png")));
            }
        } finally {
            if (useJunction) {
                Files.delete(assets);
            }
        }
    }

    /**
     * Checks that an exactly spelled file reached through a directory symlink produces no case warning.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @Test
    void doesNotWarnAboutCasingThroughDirectorySymlink() throws Exception {
        Path target = Files.createDirectory(temp.resolve("target"));
        symlink(temp.resolve("assets"), target);
        Path logo = writeString(target.resolve("logo.png"), "existing");
        AbstractUnArchiver extractor = extractAssets(Format.ZIP, temp, logo, false);
        assertEquals(0, extractor.casingMessageEmitted.get());
    }

    /**
     * Checks that a filename case difference beneath an NTFS junction produces one warning.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void warnsForDifferentFileCasingUnderJunction() throws Exception {
        Path target = Files.createDirectory(temp.resolve("target"));
        Path logo = writeString(target.resolve("LOGO.PNG"), "existing");
        assumeTrue(Files.exists(target.resolve("logo.png")), "Requires a case-insensitive directory");
        Path assets = assetsJunction(temp, target);
        try {
            AbstractUnArchiver extractor = extractAssets(Format.ZIP, temp, logo, false);
            assertEquals(1, extractor.casingMessageEmitted.get());
        } finally {
            Files.delete(assets);
        }
    }

    /**
     * Checks the resolver's treatment of a junction as a root, parent, or final component.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @EnabledOnOs(OS.WINDOWS)
    @Test
    void checksJunctionPositionBeforeWriting() throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path target = Files.createDirectory(temp.resolve("target"));
        Path link = assetsJunction(root, target);
        try {
            AbstractUnArchiver resolver = new TarUnArchiver();
            assertEquals(target.toRealPath(), resolver.resolveExtractionRoot(link.toFile()));
            assertThrows(ArchiverException.class, () -> resolver.resolveExtractionPath(root.toFile(), "assets/file"));
            for (String entry : new String[] {"root/assets", "root/assets/."}) {
                ArchiverException failure = assertThrows(
                        ArchiverException.class, () -> resolver.resolveExtractionPath(temp.toFile(), entry));
                assertTrue(failure.getMessage().contains("redirected Windows reparse point"), failure::getMessage);
            }
            assertTrue(Files.isSameFile(link, target));
        } finally {
            Files.delete(link);
        }
    }

    /**
     * Checks that file and link entries preserve a junction and that directory entries respect containment.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @EnabledOnOs(OS.WINDOWS)
    @ParameterizedTest
    @EnumSource(
            value = Format.class,
            names = {"TAR", "ZIP"})
    void protectsExistingJunctionDuringExtraction(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path target = Files.createDirectory(temp.resolve("target"));
        Path marker = writeString(target.resolve("keep"), "original");
        Path assets = assetsJunction(root, target);
        try {
            // The target is contained when extracting into temp, but outside the narrower root.
            for (Kind kind : new Kind[] {Kind.FILE, Kind.SYMLINK}) {
                ArchiverException failure =
                        assertThrows(ArchiverException.class, () -> extract(format, temp, "root/assets", kind, "keep"));
                assertTrue(failure.getMessage().contains("redirected Windows reparse point"), failure::getMessage);
            }
            ArchiverException outside =
                    assertThrows(ArchiverException.class, () -> extract(format, root, "assets/", Kind.DIRECTORY, ""));
            assertTrue(outside.getMessage().contains("outside of the target directory"), outside::getMessage);
            assertTrue(Files.isSameFile(assets, target));
            assertEquals("original", readString(marker));
        } finally {
            Files.delete(assets);
        }
    }

    /**
     * Validation and writes must agree on link/.. even when the lexical destination does not exist.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void resolvesRootLinkBeforeParentComponent(Format format) throws Exception {
        Path lexical = Files.createDirectory(temp.resolve("lexical"));
        Path actual = Files.createDirectory(temp.resolve("actual"));
        Path sub = Files.createDirectory(actual.resolve("sub"));
        Path destination = Files.createDirectory(actual.resolve("only"));
        symlink(lexical.resolve("hop"), sub);
        Path root = lexical.resolve("hop/../only");
        extract(format, root, "file", Kind.FILE, "content");
        extract(format, root, root.resolve("absolute").toString(), Kind.FILE, "mapped");
        assertEquals("content", readString(destination.resolve("file")));
        assertEquals("mapped", readString(destination.resolve("absolute")));
        assertFalse(Files.exists(lexical.resolve("only")));
    }

    /**
     * Characters the file name encoding lacks become question marks. No encoding has a lone surrogate, so it
     * stands in for a letter such as an accented one in a non-UTF-8 locale.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    @DisabledOnOs(OS.WINDOWS)
    void replacesCharactersMissingFromFileNameEncoding(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root?"));
        File configured = new File(temp.toFile(), "root\ud800");
        extract(format, configured, "dir\ud800/file\ud800.txt", Kind.FILE, "content");
        extract(format, configured, "dir\ud800/file\ud800.txt", Kind.FILE, "again");
        assertEquals("again", readString(root.resolve("dir?/file?.txt")));
        ArchiverException failure = assertThrows(
                ArchiverException.class,
                () -> extract(format, configured, "\ud800/../../outside\ud800", Kind.FILE, "content"));
        assertTrue(failure.getMessage().startsWith("Entry is outside"), failure::getMessage);
        assertFalse(Files.exists(temp.resolve("outside?")));
    }

    @ParameterizedTest
    @CsvSource({"caf\u00e9, cafe\u0301", "cafe\u0301, caf\u00e9", "K, \u212a", "\u212a, K"})
    void warnsOnlyWhenUnicodeNormalizationCollides(String first, String second) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path probe = Files.createFile(root.resolve(first));
        boolean collide = Files.exists(root.resolve(second));
        Files.delete(probe);

        Path archive = temp.resolve("names.zip");
        try (ZipArchiveOutputStream out = new ZipArchiveOutputStream(Files.newOutputStream(archive))) {
            for (String name : Arrays.asList(first, second)) {
                out.putArchiveEntry(new ZipArchiveEntry(name));
                out.write(name.getBytes(StandardCharsets.UTF_8));
                out.closeArchiveEntry();
            }
        }
        AbstractUnArchiver extractor = new ZipUnArchiver();
        extractor.setSourceFile(archive.toFile());
        extractor.setDestDirectory(root.toFile());
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream err = System.err;
        System.setErr(new PrintStream(log, true, "UTF-8"));
        try {
            extractor.extract();
        } finally {
            System.setErr(err);
        }

        assertEquals(second, readString(root.resolve(second)));
        assertEquals(collide ? second : first, readString(root.resolve(first)));
        assertEquals(0, extractor.casingMessageEmitted.get());
        String warnings = log.toString("UTF-8");
        assertEquals(collide ? 1 : 0, warnings.split("Unicode normalization", -1).length - 1, warnings);
    }

    /**
     * The warning must name the original entry even if the log cannot show its characters.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void warnsAboutReplacedCharacters() throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream err = System.err;
        System.setErr(new PrintStream(log, true, "UTF-8"));
        try {
            extract(Format.TAR, root, "file\ud800.txt", Kind.FILE, "content");
            extract(Format.TAR, root, "plain.txt", Kind.FILE, "content");
        } finally {
            System.setErr(err);
        }
        String warnings = log.toString("UTF-8");
        assertTrue(warnings.contains("Archive entry 'file\\ud800.txt' is written as 'file?.txt'"), warnings);
        assertFalse(warnings.contains("plain.txt"), warnings);
    }

    /**
     * An existing link must stay inside the root whichever Unicode form the directory name is stored in.
     * On macOS the canonical file and the real path can spell the same directory differently.
     *
     * @param form the Unicode form of the directory name
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(
            value = Normalizer.Form.class,
            names = {"NFC", "NFD"})
    void replacesExistingLinkBelowAccentedDirectory(Normalizer.Form form) throws Exception {
        Path root = Files.createDirectories(
                temp.resolve(Normalizer.normalize("\u00dcbung", form)).resolve("root"));
        extract(Format.TAR, root, "file", Kind.FILE, "content");
        symlink(root.resolve("probe"), Paths.get("file"));
        extract(Format.TAR, root, "link", Kind.SYMLINK, "file");
        extract(Format.TAR, root, "link", Kind.SYMLINK, "file");
        assertEquals("content", readString(root.resolve("link")));
    }

    /**
     * A regular file or symlink can replace a final symlink when overwrite is enabled. Its former target is preserved.
     *
     * @param format the extraction entry point to exercise
     * @param kind the archive member type
     * @param location whether the link target is inside the root, outside it, or missing
     * @param overwrite whether replacement is enabled
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @MethodSource("finalLinks")
    void handlesFinalSymlink(Format format, Kind kind, String location, boolean overwrite) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path target = (location.equals("inside") ? root : temp).resolve("target");
        if (!location.equals("missing")) {
            if (kind == Kind.DIRECTORY) {
                Files.createDirectory(target);
            } else {
                writeString(target, "original");
            }
            Files.setLastModifiedTime(target, FileTime.fromMillis(1500000000000L));
        }
        Path link = root.resolve("entry");
        symlink(link, target);
        FileTime linkTime = Files.getLastModifiedTime(link, LinkOption.NOFOLLOW_LINKS);
        Path newTarget = writeString(root.resolve("new-target"), "new target contents");
        FileTime targetTime = FileTime.fromMillis(1500000000000L);
        Files.setLastModifiedTime(newTarget, targetTime);
        String value = kind == Kind.SYMLINK ? "new-target" : "replacement";
        AbstractUnArchiver extractor =
                prepareMember(format, root, kind == Kind.DIRECTORY ? "entry/" : "entry", kind, value);
        extractor.setOverwrite(overwrite);
        if (location.equals("inside") && (kind == Kind.DIRECTORY || (kind == Kind.FILE && !overwrite))) {
            extractor.extract();
            assertEquals(target, Files.readSymbolicLink(link));
        } else if (kind == Kind.DIRECTORY || (kind == Kind.FILE && !overwrite)) {
            assertThrows(ArchiverException.class, extractor::extract);
            assertEquals(target, Files.readSymbolicLink(link));
        } else {
            extractor.extract();
            if (kind == Kind.FILE) {
                assertTrue(Files.isRegularFile(link, LinkOption.NOFOLLOW_LINKS));
                assertEquals("replacement", readString(link));
            } else {
                assertEquals(overwrite ? Paths.get("new-target") : target, Files.readSymbolicLink(link));
                if (!overwrite) {
                    assertEquals(linkTime, Files.getLastModifiedTime(link, LinkOption.NOFOLLOW_LINKS));
                }
            }
        }
        assertEquals("new target contents", readString(newTarget));
        assertEquals(targetTime, Files.getLastModifiedTime(newTarget));
        if (location.equals("missing")) {
            assertFalse(Files.exists(target, LinkOption.NOFOLLOW_LINKS));
        } else if (kind == Kind.DIRECTORY) {
            assertTrue(Files.isDirectory(target));
        } else {
            assertEquals("original", readString(target));
        }
        if (!location.equals("missing") && !(kind == Kind.DIRECTORY && location.equals("inside"))) {
            assertEquals(1500000000000L, Files.getLastModifiedTime(target).toMillis());
        }
    }

    /**
     * A directory entry can use an existing link to a directory inside the root, like the entries below it.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void extractsBelowLinkWithDirectoryEntry(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path shared = Files.createDirectory(root.resolve("shared"));
        Path assets = root.resolve("assets");
        symlink(assets, Paths.get("shared"));

        extract(format, root, "assets/", Kind.DIRECTORY, "");
        extract(format, root, "assets/logo.png", Kind.FILE, "content");

        assertEquals(Paths.get("shared"), Files.readSymbolicLink(assets));
        assertEquals("content", readString(shared.resolve("logo.png")));
    }

    /**
     * A directory entry can name the extraction directory by its configured path, even if that is a link.
     *
     * @param strict whether the extractor rejects links in entry paths
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptsDirectoryEntryNamedLikeLinkedRoot(boolean strict) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path alias = temp.resolve("alias");
        symlink(alias, root);
        TarUnArchiver extractor =
                (TarUnArchiver) prepareMember(Format.TAR, alias, "member/", Kind.DIRECTORY, "", ignored -> alias + "/");
        extractor.setFailOnSymlinkTraversal(strict);

        extractor.extract();

        assertEquals(root, Files.readSymbolicLink(alias));
    }

    /**
     * A strict TAR extractor rejects a directory entry over a link, like the entries below it.
     *
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @Test
    void strictTarRejectsDirectoryEntryOverLink() throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Files.createDirectory(root.resolve("shared"));
        symlink(root.resolve("assets"), Paths.get("shared"));
        TarUnArchiver extractor = (TarUnArchiver) prepareMember(Format.TAR, root, "assets/", Kind.DIRECTORY, "");
        extractor.setFailOnSymlinkTraversal(true);

        ArchiverException failure = assertThrows(ArchiverException.class, extractor::extract);

        assertTrue(failure.getMessage().contains("symbolic link"), failure::getMessage);
    }

    /** A newer archive file must not write through an existing link when overwrite is disabled. */
    @Test
    void rejectsUpdateThroughLink() throws Exception {
        Path target = writeString(temp.resolve("target"), "original");
        Files.setLastModifiedTime(target, FileTime.fromMillis(ENTRY_TIME_MILLIS - 60000));
        Path link = temp.resolve("entry");
        symlink(link, target);
        AbstractUnArchiver extractor = prepareMember(Format.TAR, temp, "entry", Kind.FILE, "replacement");
        extractor.setOverwrite(false);

        assertThrows(ArchiverException.class, extractor::extract);
        assertEquals(target, Files.readSymbolicLink(link));
        assertEquals("original", readString(target));
    }

    /** Subclasses receive the contained target of a final link. */
    @Test
    void resolvesFinalLinkForSubclass() throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path inside = writeString(root.resolve("target"), "original");
        Path outside = writeString(temp.resolve("other"), "other");
        symlink(root.resolve("inside"), inside);
        symlink(root.resolve("outside"), outside);
        AbstractUnArchiver resolver = new ZipUnArchiver();

        assertEquals(inside.toRealPath(), resolver.resolveExtractionPath(root.toFile(), "inside"));
        assertThrows(ArchiverException.class, () -> resolver.resolveExtractionPath(root.toFile(), "outside"));
    }

    /** A replacement link to a relative directory must resolve from the entry's parent, including on Windows. */
    @Test
    void replacesFinalDirectorySymlink() throws Exception {
        Path first = Files.createDirectory(temp.resolve("first"));
        Path second = Files.createDirectory(temp.resolve("second"));
        Path entry = temp.resolve("entry");
        symlink(entry, first);

        extract(Format.TAR, temp, "entry", Kind.SYMLINK, "second");
        assertEquals(Paths.get("second"), Files.readSymbolicLink(entry));
        assertTrue(Files.isSameFile(entry, second));

        extract(Format.TAR, temp, "entry", Kind.FILE, "contents");
        assertTrue(Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS));
        assertEquals("contents", readString(entry));
        assertTrue(Files.isDirectory(first));
        assertTrue(Files.isDirectory(second));
    }

    /** A file that replaces a link gets the same permissions as any other new file. */
    @ParameterizedTest
    @EnumSource(Format.class)
    void replacesLinkWithDefaultPermissions(Format format) throws Exception {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"));
        Path ordinary = Files.createFile(temp.resolve("ordinary"));
        Path entry = temp.resolve("entry");
        symlink(entry, writeString(temp.resolve("target"), "original"));
        AbstractUnArchiver extractor = prepareMember(format, temp, "entry", Kind.FILE, "replacement");
        extractor.setIgnorePermissions(true);

        extractor.extract();

        assertTrue(Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS));
        assertEquals(Files.getPosixFilePermissions(ordinary), Files.getPosixFilePermissions(entry));
    }

    /** A replacement with no archive mode gets ordinary creation permissions. */
    @Test
    void usesDefaultPermissionsWithoutMode() throws Exception {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"));
        Path entry = temp.resolve("entry");
        symlink(entry, writeString(temp.resolve("target"), "original"));
        AbstractUnArchiver extractor = new ZipUnArchiver();
        extractor.extractFile(
                null,
                temp.toFile(),
                new ByteArrayInputStream(new byte[] {1}),
                "entry",
                new Date(ENTRY_TIME_MILLIS),
                false,
                null,
                null,
                null);
        assertTrue(Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS));
        Path ordinary = Files.createFile(temp.resolve("ordinary"));
        assertEquals(Files.getPosixFilePermissions(ordinary), Files.getPosixFilePermissions(entry));
    }

    private static void assertOwnerOnly(Path file) throws IOException {
        assertTrue(Files.getPosixFilePermissions(file).stream()
                .allMatch(permission -> permission.name().startsWith("OWNER_")));
    }

    /** An unreadable file entry leaves the old link in place and cleans up the incomplete replacement. */
    @Test
    void preservesFinalSymlinkOnReadFailure() throws Exception {
        Path target = writeString(temp.resolve("target"), "original");
        Path entry = temp.resolve("entry");
        symlink(entry, target);
        IOException failure = new IOException("Cannot read archive member");
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                if (Files.getFileStore(temp).supportsFileAttributeView("posix")) {
                    try (Stream<Path> children = Files.list(temp)) {
                        Path staged = children.filter(
                                        path -> path.getFileName().toString().startsWith(".plexus-"))
                                .findFirst()
                                .orElseThrow();
                        assertOwnerOnly(staged);
                    }
                }
                throw failure;
            }
        };
        AbstractUnArchiver extractor = new ZipUnArchiver();
        assertSame(
                failure,
                assertThrows(
                        IOException.class,
                        () -> extractor.extractFile(
                                null,
                                temp.toFile(),
                                broken,
                                "entry",
                                new Date(ENTRY_TIME_MILLIS),
                                false,
                                null,
                                null,
                                null)));
        assertEquals(target, Files.readSymbolicLink(entry));
        assertEquals("original", readString(target));
        try (Stream<Path> children = Files.list(temp)) {
            assertEquals(2, children.count());
        }
    }

    /**
     * A symlink member may name an outside target, but must not set metadata on that target.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void symlinkMetadataDoesNotFollowTarget(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path target = writeString(temp.resolve("target"), "original");
        symlink(temp.resolve("probe"), target);
        Files.setLastModifiedTime(target, FileTime.fromMillis(1500000000000L));
        Map<String, Object> attributes = Files.readAttributes(target, "basic:lastModifiedTime");
        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rw-------");
        boolean posix = Files.getFileStore(target).supportsFileAttributeView("posix");
        if (posix) {
            Files.setPosixFilePermissions(target, permissions);
        }
        extract(format, root, "entry", Kind.SYMLINK, target.toString());
        assertEquals(attributes, Files.readAttributes(target, "basic:lastModifiedTime"));
        // Replacing an existing symlink also preserves its target's metadata.
        extract(format, root, "entry", Kind.SYMLINK, target.toString());
        assertEquals(target, Files.readSymbolicLink(root.resolve("entry")));
        assertEquals(attributes, Files.readAttributes(target, "basic:lastModifiedTime"));
        if (posix) {
            assertEquals(permissions, Files.getPosixFilePermissions(target));
        }
        assertEquals("original", readString(target));
    }

    /**
     * Checks that a filesystem supporting link timestamps receives the entry time on the link itself.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(
            value = Format.class,
            names = {"TAR", "ZIP", "JAR"})
    void setsTimestampOnTheLinkItself(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path target = writeString(root.resolve("target"), "original");
        FileTime targetTime = FileTime.fromMillis(1500000000000L);
        Files.setLastModifiedTime(target, targetTime);

        Path probe = root.resolve("probe");
        symlink(probe, Paths.get("target"));
        FileTime entryTime = FileTime.fromMillis(ENTRY_TIME_MILLIS);
        BasicFileAttributeView probeAttributes =
                Files.getFileAttributeView(probe, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        assumeTrue(probeAttributes != null, "Symbolic-link timestamps unavailable");
        try {
            probeAttributes.setTimes(entryTime, null, null);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "Symbolic-link timestamps unavailable: " + e);
        }
        assumeTrue(
                entryTime.equals(Files.getLastModifiedTime(probe, LinkOption.NOFOLLOW_LINKS))
                        && targetTime.equals(Files.getLastModifiedTime(target)),
                "Filesystem cannot set a symbolic link's own timestamp");

        extract(format, root, "entry", Kind.SYMLINK, "target");
        Path link = root.resolve("entry");
        assertEquals(Paths.get("target"), Files.readSymbolicLink(link));
        assertEquals(entryTime, Files.getLastModifiedTime(link, LinkOption.NOFOLLOW_LINKS));
        assertEquals(targetTime, Files.getLastModifiedTime(target));
    }

    /**
     * Checks that a cycle is reported as a filesystem loop within the test timeout.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    @Timeout(5)
    void rejectsSymlinkCycles(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        symlink(root.resolve("loop"), Paths.get("loop"));
        Throwable error =
                assertThrows(ArchiverException.class, () -> extract(format, root, "loop/file", Kind.FILE, "content"));
        while (error.getCause() != null) {
            error = error.getCause();
        }
        assertInstanceOf(FileSystemLoopException.class, error);
    }

    /**
     * Resolve long chains ourselves instead of depending on an operating system's whole-path link limit.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be prepared or inspected
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void boundsSymlinkExpansions(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        Path real = Files.createDirectory(root.resolve("real"));
        for (int i = 64; i >= 0; i--) {
            symlink(root.resolve("link" + i), Paths.get(i == 64 ? "real" : "link" + (i + 1)));
        }
        extract(format, root, "link1/accepted", Kind.FILE, "content");
        assertEquals("content", readString(real.resolve("accepted")));
        Throwable error = assertThrows(
                ArchiverException.class, () -> extract(format, root, "link0/rejected", Kind.FILE, "content"));
        while (error.getCause() != null) {
            error = error.getCause();
        }
        assertInstanceOf(FileSystemLoopException.class, error);
        assertFalse(Files.exists(real.resolve("rejected")));
    }

    /**
     * Verifies that a file entry named like the extraction root does not replace an empty root with a file.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be created
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void rejectsFileEntryNamedLikeTheRoot(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));

        assertThrows(ArchiverException.class, () -> extract(format, root, ".", Kind.FILE, "content"));

        assertTrue(Files.isDirectory(root));
    }

    /**
     * Verifies that a directory entry named like the extraction root is still accepted.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture or extraction fails
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void acceptsDirectoryEntryNamedLikeTheRoot(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));

        extract(format, root, ".", Kind.DIRECTORY, "");

        assertTrue(Files.isDirectory(root));
    }

    /**
     * Verifies that a link entry named like the extraction root is rejected.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture or extraction fails
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void rejectsLinkEntryNamedLikeTheRoot(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));

        assertThrows(ArchiverException.class, () -> extract(format, root, ".", Kind.SYMLINK, "target"));

        assertTrue(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS));
    }

    /**
     * Verifies that a file entry named like a link to the extraction root does not replace an empty root.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture cannot be created
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void rejectsFileEntryNamedLikeLinkToTheRoot(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        symlink(temp.resolve("alias"), root);

        assertThrows(ArchiverException.class, () -> extract(format, root, "../alias", Kind.FILE, "content"));

        assertTrue(Files.isDirectory(root));
    }

    /**
     * Verifies that a link to the extraction root can be extracted again.
     *
     * @param format the extraction entry point to exercise
     * @throws Exception if the fixture or extraction fails
     */
    @ParameterizedTest
    @EnumSource(Format.class)
    void acceptsExistingLinkToTheRoot(Format format) throws Exception {
        Path root = Files.createDirectory(temp.resolve("root"));
        symlink(root.resolve("self"), Paths.get("."));

        extract(format, root, "self", Kind.SYMLINK, ".");

        assertTrue(Files.isSymbolicLink(root.resolve("self")));
    }
}
