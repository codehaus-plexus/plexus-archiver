/**
 *
 * Copyright 2004 The Apache Software Foundation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.codehaus.plexus.archiver.tar;

import javax.inject.Named;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.apache.commons.compress.compressors.snappy.FramedSnappyCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;
import org.codehaus.plexus.archiver.AbstractUnArchiver;
import org.codehaus.plexus.archiver.ArchiverException;
import org.codehaus.plexus.archiver.util.Streams;
import org.codehaus.plexus.components.io.filemappers.FileMapper;

import static org.codehaus.plexus.archiver.util.Streams.bufferedInputStream;
import static org.codehaus.plexus.archiver.util.Streams.fileInputStream;

/**
 * @author <a href="mailto:evenisse@codehaus.org">Emmanuel Venisse</a>
 */
@Named("tar")
public class TarUnArchiver extends AbstractUnArchiver {

    public TarUnArchiver() {}

    public TarUnArchiver(File sourceFile) {
        super(sourceFile);
    }

    /**
     * compression method
     */
    private UntarCompressionMethod compression = UntarCompressionMethod.NONE;

    private boolean failOnSymlinkTraversal;

    /** The destination already checked for the current call to a subclass extraction hook. */
    private MappedEntry mappedEntry;

    /** Retains original hook arguments alongside the destination computed for this occurrence. */
    private record MappedEntry(String name, FileMapper[] mappers, String destination) {}

    /**
     * Controls rejection of intermediate symbolic links in selected, mapped extraction paths.
     * The default is {@code false}, allowing contained directory symlinks as GNU tar does.
     * When enabled, both destinations and hard-link targets are checked before overwrite decisions;
     * an offending entry throws {@link ArchiverException}, leaving earlier extracted entries in place.
     * The configured destination directory is trusted, and ordinary symbolic-link entries remain allowed.
     * Existing destination-containment checks apply with either setting.
     *
     * @param failOnSymlinkTraversal whether intermediate symbolic links cause extraction to fail
     * @since 5.0.0
     */
    public void setFailOnSymlinkTraversal(boolean failOnSymlinkTraversal) {
        this.failOnSymlinkTraversal = failOnSymlinkTraversal;
    }

    /**
     * Returns whether intermediate symbolic links cause TAR extraction to fail.
     *
     * @return {@code true} when symlink traversal is rejected; {@code false} by default
     * @since 5.0.0
     */
    public boolean isFailOnSymlinkTraversal() {
        return failOnSymlinkTraversal;
    }

    /** Applies the TAR traversal setting while the shared resolver examines the entry's parents. */
    @Override
    protected boolean rejectIntermediateSymlinks() {
        return failOnSymlinkTraversal;
    }

    /**
     * Set decompression algorithm to use; default=none.
     * <p>
     * Allowable values are </p>
     * <ul>
     * <li>none - no compression</li>
     * <li>gzip - Gzip compression</li>
     * <li>bzip2 - Bzip2 compression</li>
     * <li>snappy - Snappy compression</li>
     * <li>xz - Xz compression</li>
     * </ul>
     *
     * @param method compression method
     */
    public void setCompression(UntarCompressionMethod method) {
        compression = method;
    }

    /**
     * No encoding support in Untar.
     */
    public void setEncoding(String encoding) {
        getLogger().warn("The TarUnArchiver doesn't support the encoding attribute");
    }

    @Override
    protected void execute() throws ArchiverException {
        execute(getSourceFile(), getDestDirectory(), getFileMappers());
    }

    @Override
    protected void execute(String path, File outputDirectory) {
        execute(new File(path), getDestDirectory(), getFileMappers());
    }

    /** Extracts each selected member as it arrives, resolving links only against earlier members. */
    protected void execute(File sourceFile, File destDirectory, FileMapper[] fileMappers) throws ArchiverException {
        getLogger().info("Expanding: " + sourceFile + " into " + destDirectory);
        try (TarFile archive = newTarFile(sourceFile)) {
            Map<TarArchiveEntry, String> mappedNames = new IdentityHashMap<>();
            Enumeration<org.apache.commons.compress.archivers.ArchiveEntry> entries = archive.getEntries();
            while (entries.hasMoreElements()) {
                TarArchiveEntry entry = (TarArchiveEntry) entries.nextElement();
                if (!isSelected(entry.getName(), new TarResource(archive, entry))) {
                    continue;
                }
                String name = mappedName(entry, fileMappers, mappedNames);
                if (entry.isLink()) {
                    // Validate the source relationship before consulting the current destination file.
                    archive.resolve(entry);
                    TarArchiveEntry target = archive.index().linkTarget(entry);
                    extractHardLink(destDirectory, entry, name, mappedName(target, fileMappers, mappedNames));
                } else {
                    // Check the mapped path before opening contents or dispatching to subclass extraction hooks.
                    if (rejectIntermediateSymlinks()) {
                        resolveExtractionPath(
                                destDirectory,
                                name,
                                entry.isDirectory() && !entry.isSymbolicLink()
                                        ? PathUse.DIRECTORY_ENTRY
                                        : PathUse.OTHER_ENTRY,
                                entry.getName());
                    }
                    MappedEntry previous = mappedEntry;
                    mappedEntry = new MappedEntry(entry.getName(), fileMappers, name);
                    try (InputStream contents = archive.getInputStream(entry)) {
                        extractFile(
                                sourceFile,
                                destDirectory,
                                contents,
                                entry.getName(),
                                entry.getModTime(),
                                entry.isDirectory(),
                                entry.getMode() != 0 ? entry.getMode() : null,
                                entry.isSymbolicLink() ? entry.getLinkName() : null,
                                fileMappers);
                    } finally {
                        // A failed, skipped or nested hook must not leak its mapped destination into another call.
                        mappedEntry = previous;
                    }
                }
            }
        } catch (IOException | UncheckedIOException e) {
            throw new ArchiverException(
                    "Error while expanding " + sourceFile.getAbsolutePath() + ": " + e.getMessage(), e);
        }
    }

    /** Reuses the occurrence's mapped name when a subclass delegates with the original hook arguments. */
    @Override
    protected String mapEntryName(String name, FileMapper[] fileMappers) {
        if (mappedEntry != null && mappedEntry.name().equals(name) && mappedEntry.mappers() == fileMappers) {
            return mappedEntry.destination();
        }
        return super.mapEntryName(name, fileMappers);
    }

    /**
     * Creates the streaming reader using the configured compression method.
     * @param sourceFile the archive to extract
     * @return a reader whose enumeration and explicit content lookups use the same decoder configuration
     */
    protected TarFile newTarFile(File sourceFile) {
        return new TarFile(sourceFile) {
            /** Applies decompression when a cursor opens, without any preliminary scan. */
            @Override
            protected InputStream getInputStream(File file) throws IOException {
                return decompress(compression, file, bufferedInputStream(fileInputStream(file)));
            }
        };
    }

    /** Maps each occurrence once, including an excluded target when a selected link needs its path. */
    private String mappedName(
            TarArchiveEntry entry, FileMapper[] fileMappers, Map<TarArchiveEntry, String> mappedNames) {
        return mappedNames.computeIfAbsent(entry, ignored -> super.mapEntryName(entry.getName(), fileMappers));
    }

    /** Resolves the hard-link destination or target with the same traversal and containment checks as other entries. */
    private Path checkedOutput(File directory, String name, String entryName, boolean linkTarget) throws IOException {
        return resolveExtractionPath(
                directory, name, linkTarget ? PathUse.HARD_LINK_TARGET : PathUse.OTHER_ENTRY, entryName);
    }

    /** Links the current mapped target, following the filesystem semantics of command-line tar. */
    private void extractHardLink(File directory, TarArchiveEntry entry, String name, String targetName)
            throws IOException {
        Path output = checkedOutput(directory, name, entry.getName(), false);
        Path target = checkedOutput(directory, targetName, entry.getName(), true);
        if (output.equals(target)
                || output.toFile().getCanonicalFile().equals(target.toFile().getCanonicalFile())) {
            throw new IOException("Self-referencing TAR hard-link output: " + name);
        }
        if (Files.isSymbolicLink(output) || Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Cannot replace non-regular TAR hard-link output: " + name);
        }
        if (!shouldExtractEntry(directory, output.toFile(), name, entry.getModTime())) {
            return;
        }
        // Excluded or retained targets are not recovered from the archive; their current path must exist.
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("TAR hard-link target is not an existing regular file: " + targetName);
        }
        Files.createDirectories(output.getParent());
        checkedOutput(directory, name, entry.getName(), false);
        checkedOutput(directory, targetName, entry.getName(), true);
        Path temporary = output.getParent().resolve(".plexus-link-" + UUID.randomUUID());
        try {
            // Build the replacement first so link-creation failure leaves an existing output untouched.
            createHardLink(temporary, target);
            Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | UnsupportedOperationException e) {
            throw new IOException("Cannot create TAR hard link " + name, e);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Creates a filesystem hard link with no copy fallback.
     * @param link new directory entry
     * @param existing the earlier member's current mapped regular file
     * @throws IOException if the filesystem cannot create the link
     */
    protected void createHardLink(Path link, Path existing) throws IOException {
        Files.createLink(link, existing);
    }

    /**
     * This method wraps the input stream with the
     * corresponding decompression method
     *
     * @param file provides location information for BuildException
     * @param istream input stream
     *
     * @return input stream with on-the-fly decompression
     *
     * @throws IOException thrown by GZIPInputStream constructor
     */
    private InputStream decompress(UntarCompressionMethod compression, final File file, final InputStream istream)
            throws IOException, ArchiverException {
        if (compression == UntarCompressionMethod.GZIP) {
            return Streams.bufferedInputStream(new GZIPInputStream(istream));
        } else if (compression == UntarCompressionMethod.BZIP2) {
            return new BZip2CompressorInputStream(istream);
        } else if (compression == UntarCompressionMethod.SNAPPY) {
            return new FramedSnappyCompressorInputStream(istream);
        } else if (compression == UntarCompressionMethod.XZ) {
            return new XZCompressorInputStream(istream);
        } else if (compression == UntarCompressionMethod.ZSTD) {
            return new ZstdCompressorInputStream(istream);
        }
        return istream;
    }

    /**
     * Valid Modes for Compression attribute to Untar Task
     */
    public enum UntarCompressionMethod {
        NONE("none"),
        GZIP("gzip"),
        BZIP2("bzip2"),
        SNAPPY("snappy"),
        XZ("xz"),
        ZSTD("zstd");

        final String value;

        /**
         * Constructor
         */
        UntarCompressionMethod(String value) {
            this.value = value;
        }
    }
}
