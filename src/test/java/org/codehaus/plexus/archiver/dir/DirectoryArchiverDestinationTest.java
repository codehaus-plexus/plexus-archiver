/*
 * Copyright The Plexus developers.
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
package org.codehaus.plexus.archiver.dir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;

import org.codehaus.plexus.archiver.ArchiverException;
import org.codehaus.plexus.archiver.util.DefaultFileSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Where {@link DirectoryArchiver} puts entries whose names contain {@code ..} or lead through symbolic links.
 */
class DirectoryArchiverDestinationTest {

    private static final FileTime TIMESTAMP = FileTime.fromMillis(1500000000000L);

    @TempDir
    Path temp;

    private Path dest;

    private Path other;

    private File file;

    private DirectoryArchiver archiver;

    @BeforeEach
    void setUp() throws IOException {
        file = Files.write(temp.resolve("source.txt"), "content".getBytes(StandardCharsets.UTF_8))
                .toFile();
        dest = temp.resolve("out");
        other = Files.createDirectory(temp.resolve("other"));
        archiver = new DirectoryArchiver();
        archiver.setDestFile(dest.toFile());
    }

    @Test
    void rejectsNameOutsideTheDestination() throws Exception {
        archiver.addFile(file, "../other/file.txt");

        assertRejected("../other/file.txt");
    }

    @Test
    void rejectsNameOutsideTheDestinationAfterLeadingSlashes() throws Exception {
        archiver.addFile(file, "//../other/file.txt");

        assertRejected("//../other/file.txt");
    }

    @Test
    void ignoresLeadingSlashes() throws Exception {
        archiver.addFile(file, "/first.txt");
        archiver.addFile(file, "//second.txt");
        archiver.createArchive();

        assertThat(dest.resolve("first.txt")).hasContent("content");
        assertThat(dest.resolve("second.txt")).hasContent("content");
    }

    @Test
    void keepsNameWithParentSegmentInsideTheDestination() throws Exception {
        archiver.addFile(file, "dir/first.txt");
        archiver.addFile(file, "dir/../second.txt");
        archiver.createArchive();

        assertThat(dest.resolve("second.txt")).hasContent("content");
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "./.", "dir/.."})
    void rejectsFileNamedLikeTheDestination(String name) throws Exception {
        Files.createDirectory(dest);
        archiver.setForced(true);
        archiver.addFile(file, name);

        assertThatThrownBy(archiver::createArchive)
                .isInstanceOf(ArchiverException.class)
                .hasMessageContaining("Entry would replace the target directory (" + name + ")");
        assertThat(dest).isEmptyDirectory();
    }

    @Test
    void acceptsDirectoryNamedLikeTheDestination() throws Exception {
        Path source = Files.createDirectories(temp.resolve("tree/dir")).getParent();
        DefaultFileSet fileSet = new DefaultFileSet(source.toFile());
        fileSet.setPrefix("dir/../");
        archiver.addFileSet(fileSet);
        archiver.addFile(file, "dir/file.txt");
        archiver.createArchive();

        assertThat(dest.resolve("dir/file.txt")).hasContent("content");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rejectsFileBelowLinkToAnotherDirectory() throws Exception {
        archiver.addSymlink("link", "../other");
        archiver.addFile(file, "link/file.txt");

        assertRejected("link/file.txt");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rejectsFileBelowLinkLeftByAnEarlierRun() throws Exception {
        Files.createDirectory(dest);
        Files.createSymbolicLink(dest.resolve("link"), other);
        archiver.addFile(file, "link/dir/file.txt");

        assertRejected("link/dir/file.txt");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void followsLinkBeforeParentSegment() throws Exception {
        Files.createDirectory(dest);
        Files.createSymbolicLink(dest.resolve("link"), other);
        archiver.addFile(file, "link/../file.txt");

        assertRejected("link/../file.txt");
        assertThat(temp.resolve("file.txt")).doesNotExist();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void createsNoDirectoryOutsideForNameWithMissingSegment() throws Exception {
        archiver.addFile(file, "a/b/c/file.txt");
        archiver.addSymlink("link", "a/b/c");
        archiver.addFile(file, "missing/../link/../../x/y/file.txt");
        archiver.createArchive();

        assertThat(temp.resolve("x")).doesNotExist();
        assertThat(dest.resolve("a/x/y/file.txt")).hasContent("content");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a/.", "a/../b.txt"})
    void rejectsDotSegmentsAfterRegularFile(String name) throws Exception {
        Files.createDirectory(dest);
        Path parent = Files.write(dest.resolve("a"), "original".getBytes(StandardCharsets.UTF_8));
        archiver.addFile(file, name);

        assertThatThrownBy(archiver::createArchive)
                .isInstanceOf(ArchiverException.class)
                .hasCauseInstanceOf(NotDirectoryException.class);
        assertThat(parent).hasContent("original");
        assertThat(dest.resolve("b.txt")).doesNotExist();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void acceptsParentSegmentAfterLinkToDirectoryInsideDestination() throws Exception {
        Path target = Files.createDirectories(dest.resolve("nested/dir"));
        Files.createSymbolicLink(dest.resolve("a"), target);
        archiver.addFile(file, "a/../b.txt");
        archiver.createArchive();

        assertThat(dest.resolve("nested/b.txt")).hasContent("content");
        assertThat(dest.resolve("b.txt")).doesNotExist();
    }

    @Test
    void acceptsParentSegmentAfterMissingSegment() throws Exception {
        archiver.addFile(file, "missing/../file.txt");
        archiver.createArchive();

        assertThat(dest.resolve("file.txt")).hasContent("content");
        assertThat(dest.resolve("missing")).doesNotExist();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rejectsDirectoryEntryThatIsLinkToAnotherDirectory() throws Exception {
        Path source = Files.createDirectories(temp.resolve("tree/link")).getParent();
        Files.createDirectory(dest);
        Files.createSymbolicLink(dest.resolve("link"), other);
        archiver.addFileSet(new DefaultFileSet(source.toFile()));
        Files.setLastModifiedTime(other, TIMESTAMP);

        assertRejected("link");
        assertThat(Files.getLastModifiedTime(other)).isEqualTo(TIMESTAMP);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void keepsDirectoryEntryInsideWhenLaterLinkRedirectsItsName() throws Exception {
        Files.createDirectory(other.resolve("sub"));
        Path directory = Files.createDirectory(other.resolve("dir"));
        Files.setLastModifiedTime(directory, TIMESTAMP);
        Path source = Files.createDirectories(temp.resolve("tree/dir")).getParent();
        DefaultFileSet fileSet = new DefaultFileSet(source.toFile());
        fileSet.setPrefix("link/../");
        archiver.addFileSet(fileSet);
        archiver.addSymlink("link", "../other/sub");
        archiver.createArchive();

        assertThat(dest.resolve("dir")).isDirectory();
        assertThat(Files.getLastModifiedTime(directory)).isEqualTo(TIMESTAMP);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void rejectsFileBelowJunctionToAnotherDirectory() throws Exception {
        Files.createDirectory(dest);
        Process mklink = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/j", "link", "..\\other")
                .directory(dest.toFile())
                .inheritIO()
                .start();
        assertThat(mklink.waitFor()).isZero();
        archiver.addFile(file, "link/file.txt");

        assertRejected("link/file.txt");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void writesBelowLinkInsideTheDestination() throws Exception {
        archiver.addFile(file, "dir/first.txt");
        archiver.addSymlink("link", "dir");
        archiver.addFile(file, "link/second.txt");
        archiver.createArchive();

        assertThat(dest.resolve("dir/second.txt")).hasContent("content");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void createsLinkToAnotherDirectory() throws Exception {
        archiver.addSymlink("link", "../other");
        archiver.createArchive();

        assertThat(Files.readSymbolicLink(dest.resolve("link"))).isEqualTo(Paths.get("../other"));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void replacesLinkWithFile() throws Exception {
        Path target = Files.write(other.resolve("file.txt"), "old".getBytes(StandardCharsets.UTF_8));
        Files.createDirectory(dest);
        Files.createSymbolicLink(dest.resolve("file.txt"), target);
        archiver.setForced(true);
        archiver.addFile(file, "file.txt");
        archiver.createArchive();

        assertThat(dest.resolve("file.txt")).hasContent("content");
        assertThat(target).hasContent("old");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void acceptsDestinationBelowLink() throws Exception {
        Files.createSymbolicLink(temp.resolve("alias"), other);
        archiver.setDestFile(temp.resolve("alias/out").toFile());
        archiver.addFile(file, "dir/first.txt");
        archiver.addSymlink("link", "dir");
        archiver.addFile(file, "link/second.txt");
        archiver.createArchive();

        assertThat(other.resolve("out/dir/second.txt")).hasContent("content");
    }

    private void assertRejected(String name) {
        assertThatThrownBy(archiver::createArchive)
                .isInstanceOf(ArchiverException.class)
                .hasMessageContaining("Entry is outside of the target directory (" + name + ")");
        assertThat(other).isEmptyDirectory();
    }
}
