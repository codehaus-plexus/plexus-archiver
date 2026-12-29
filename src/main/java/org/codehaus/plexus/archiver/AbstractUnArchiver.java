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
package org.codehaus.plexus.archiver;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.codehaus.plexus.archiver.tar.TarUnArchiver;
import org.codehaus.plexus.archiver.util.ArchiveEntryUtils;
import org.codehaus.plexus.archiver.util.DeferredSymlinks;
import org.codehaus.plexus.archiver.zip.AbstractZipUnArchiver;
import org.codehaus.plexus.components.io.attributes.SymlinkUtils;
import org.codehaus.plexus.components.io.filemappers.FileMapper;
import org.codehaus.plexus.components.io.fileselectors.FileSelector;
import org.codehaus.plexus.components.io.resources.PlexusIoResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

// TODO there should really be constructors which take the source file.

/**
 * @author <a href="mailto:evenisse@codehaus.org">Emmanuel Venisse</a>
 */
public abstract class AbstractUnArchiver implements UnArchiver, FinalizerEnabled {
    /** Whether to apply Windows-specific path and reparse point handling. */
    private static final boolean IS_WINDOWS = File.separatorChar == '\\';

    private final Logger logger = LoggerFactory.getLogger(getClass());

    protected Logger getLogger() {
        return logger;
    }

    private File destDirectory;

    private File destFile;

    private File sourceFile;

    private boolean overwrite = true;

    private FileMapper[] fileMappers;

    private List<ArchiveFinalizer> finalizers;

    /** Directory spellings are reused only after a fresh NOFOLLOW identity check, within one extraction. */
    private Map<Path, ResolvedDirectory> resolvedDirectories;

    // On macOS, converting an entry name to a Path can lose its original Unicode spelling.
    private Map<Path, String> entrySpellings;

    /**
     * A directory whose real path can be reused during the current extraction.
     */
    private static final class ResolvedDirectory {
        /** The filesystem identity checked on each cache lookup. */
        private final Object fileKey;

        /** The real path observed for that identity. */
        private final Path path;

        ResolvedDirectory(Object fileKey, Path path) {
            this.fileKey = fileKey;
            this.path = path;
        }
    }

    private FileSelector[] fileSelectors;

    /**
     * @since 1.1
     */
    private boolean ignorePermissions = false;

    /**
     * @since 4.15.0
     */
    private SymlinkFailureMode symlinkFailureMode = SymlinkFailureMode.COPY_TARGET;

    /**
     * Symbolic links the file system refused during the current extraction, resolved once every entry is on disk.
     */
    private DeferredSymlinks deferredSymlinks;

    public AbstractUnArchiver() {
        // no op
    }

    public AbstractUnArchiver(final File sourceFile) {
        this.sourceFile = sourceFile;
    }

    @Override
    public File getDestDirectory() {
        return destDirectory;
    }

    @Override
    public void setDestDirectory(final File destDirectory) {
        this.destDirectory = destDirectory;
    }

    @Override
    public File getDestFile() {
        return destFile;
    }

    @Override
    public void setDestFile(final File destFile) {
        this.destFile = destFile;
    }

    @Override
    public File getSourceFile() {
        return sourceFile;
    }

    @Override
    public void setSourceFile(final File sourceFile) {
        this.sourceFile = sourceFile;
    }

    @Override
    public boolean isOverwrite() {
        return overwrite;
    }

    @Override
    public void setOverwrite(final boolean b) {
        overwrite = b;
    }

    @Override
    public FileMapper[] getFileMappers() {
        return fileMappers;
    }

    @Override
    public void setFileMappers(final FileMapper[] fileMappers) {
        this.fileMappers = fileMappers;
    }

    @Override
    public final void extract() throws ArchiverException {
        resolvedDirectories = new LinkedHashMap<>(16, 0.75f, true);
        entrySpellings = new HashMap<>();
        try {
            validate();
            warnIfReplaced(destDirectory);
            deferredSymlinks = new DeferredSymlinks(getLogger());
            try {
                execute();
                deferredSymlinks.resolve();
            } catch (IOException e) {
                throw new ArchiverException("Error while copying symbolic link targets", e);
            } finally {
                deferredSymlinks = null;
            }
            runArchiveFinalizers();
        } finally {
            resolvedDirectories = null;
            entrySpellings = null;
        }
    }

    @Override
    public final void extract(final String path, final File outputDirectory) throws ArchiverException {
        resolvedDirectories = new LinkedHashMap<>(16, 0.75f, true);
        entrySpellings = new HashMap<>();
        try {
            validate(path, outputDirectory);
            warnIfReplaced(outputDirectory);
            deferredSymlinks = new DeferredSymlinks(getLogger());
            try {
                execute(path, outputDirectory);
                deferredSymlinks.resolve();
            } catch (IOException e) {
                throw new ArchiverException("Error while copying symbolic link targets", e);
            } finally {
                deferredSymlinks = null;
            }
            runArchiveFinalizers();
        } finally {
            resolvedDirectories = null;
            entrySpellings = null;
        }
    }

    @Override
    public void addArchiveFinalizer(final ArchiveFinalizer finalizer) {
        if (finalizers == null) {
            finalizers = new ArrayList<>();
        }

        finalizers.add(finalizer);
    }

    @Override
    public void setArchiveFinalizers(final List<ArchiveFinalizer> archiveFinalizers) {
        finalizers = archiveFinalizers;
    }

    private void runArchiveFinalizers() throws ArchiverException {
        if (finalizers != null) {
            for (ArchiveFinalizer finalizer : finalizers) {
                finalizer.finalizeArchiveExtraction(this);
            }
        }
    }

    protected void validate(final String path, final File outputDirectory) {}

    protected void validate() throws ArchiverException {
        if (sourceFile == null) {
            throw new ArchiverException("The source file isn't defined.");
        }

        if (sourceFile.isDirectory()) {
            throw new ArchiverException("The source must not be a directory.");
        }

        if (!sourceFile.exists()) {
            throw new ArchiverException("The source file " + sourceFile + " doesn't exist.");
        }

        if (destDirectory == null && destFile == null) {
            throw new ArchiverException("The destination isn't defined.");
        }

        if (destDirectory != null && destFile != null) {
            throw new ArchiverException("You must choose between a destination directory and a destination file.");
        }

        try {
            // Use the same link/.. semantics for classification and extraction, retaining the configured spelling.
            if (destDirectory != null) {
                Path root = resolveExtractionRoot(destDirectory);
                // Single-file decompressors use a missing destination as their output file.
                if (!Files.isDirectory(root)) {
                    if (this instanceof TarUnArchiver || this instanceof AbstractZipUnArchiver) {
                        Files.createDirectories(root);
                    } else {
                        destFile = destDirectory;
                        destDirectory = null;
                    }
                }
            }

            if (destFile != null && Files.isDirectory(resolveExtractionRoot(destFile))) {
                destDirectory = destFile;
                destFile = null;
            }
        } catch (IOException e) {
            throw new ArchiverException("Cannot resolve extraction destination", e);
        }
    }

    @Override
    public void setFileSelectors(final FileSelector[] fileSelectors) {
        this.fileSelectors = fileSelectors;
    }

    @Override
    public FileSelector[] getFileSelectors() {
        return fileSelectors;
    }

    protected boolean isSelected(final String fileName, final PlexusIoResource fileInfo) throws ArchiverException {
        if (fileSelectors != null) {
            for (FileSelector fileSelector : fileSelectors) {
                try {

                    if (!fileSelector.isSelected(fileInfo)) {
                        return false;
                    }
                } catch (final IOException e) {
                    throw new ArchiverException(
                            "Failed to check, whether " + fileInfo.getName() + " is selected: " + e.getMessage(), e);
                }
            }
        }
        return true;
    }

    protected abstract void execute() throws ArchiverException;

    protected abstract void execute(String path, File outputDirectory) throws ArchiverException;

    /**
     * @since 1.1
     */
    @Override
    public boolean isIgnorePermissions() {
        return ignorePermissions;
    }

    /**
     * @since 1.1
     */
    @Override
    public void setIgnorePermissions(final boolean ignorePermissions) {
        this.ignorePermissions = ignorePermissions;
    }

    /**
     * @since 4.15.0
     */
    @Override
    public SymlinkFailureMode getSymlinkFailureMode() {
        return symlinkFailureMode;
    }

    /**
     * @since 4.15.0
     */
    @Override
    public void setSymlinkFailureMode(final SymlinkFailureMode symlinkFailureMode) {
        if (symlinkFailureMode == null) {
            throw new IllegalArgumentException("symlinkFailureMode must not be null");
        }
        this.symlinkFailureMode = symlinkFailureMode;
    }

    /**
     * Applies the entry's file mappers in order. A streaming reader can reuse the result for a mapped occurrence.
     *
     * @param name the original archive member name
     * @param fileMappers the configured mapper chain, or null
     * @return the mapped destination name
     */
    protected String mapEntryName(String name, FileMapper[] fileMappers) {
        if (fileMappers != null) {
            for (FileMapper mapper : fileMappers) {
                name = mapper.getMappedFileName(name);
            }
        }
        return name;
    }

    protected void extractFile(
            final File srcF,
            final File dir,
            final InputStream compressedInputStream,
            String entryName,
            final Date entryDate,
            final boolean isDirectory,
            final Integer mode,
            String symlinkDestination,
            final FileMapper[] fileMappers)
            throws IOException, ArchiverException {
        String archiveName = entryName;
        entryName = mapEntryName(entryName, fileMappers);

        final boolean symlink = symlinkDestination != null && !symlinkDestination.isEmpty();
        PathUse use = isDirectory && !symlink ? PathUse.DIRECTORY_ENTRY : PathUse.OTHER_ENTRY;
        final Path destination = resolveExtractionPath(dir, entryName, use, archiveName);
        boolean finalSymlink = Files.isSymbolicLink(destination);
        if (finalSymlink && use == PathUse.DIRECTORY_ENTRY) {
            throw new ArchiverException("Cannot extract entry '" + archiveName + "': destination '" + entryName
                    + "' is symbolic link '" + destination + "'");
        }
        if (finalSymlink && !isOverwrite()) {
            if (symlink) {
                return;
            }
            Path target = resolveExtractionPath(dir, entryName);
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    && !shouldExtractEntry(dir, target.toFile(), entryName, entryDate)) {
                return;
            }
            throw new ArchiverException("Cannot overwrite symbolic link (" + entryName + ")");
        }
        if (use == PathUse.OTHER_ENTRY && destination.equals(resolveExtractionRoot(dir))) {
            throw new ArchiverException("Entry would replace the target directory (" + entryName + ")");
        }
        warnIfReplaced("Archive entry", entryName);
        final File targetFileName = destination.toFile();

        try {
            if (!shouldExtractEntry(dir, targetFileName, entryName, entryDate)) {
                return;
            }

            // create intermediary directories - sometimes zip don't add them
            if (destination.getParent() != null) {
                Files.createDirectories(destination.getParent());
            }

            boolean replaceExistingFinalSymlink = finalSymlink && isOverwrite();
            // A symlink entry can also leave an occupied destination in place.
            boolean materialized =
                    !symlink || replaceExistingFinalSymlink || !Files.exists(destination, LinkOption.NOFOLLOW_LINKS);
            if (isDirectory && !symlink) {
                Files.createDirectories(destination);
            } else if (!writeFileOrSymlink(
                    dir,
                    destination,
                    compressedInputStream,
                    symlinkDestination,
                    entryName,
                    replaceExistingFinalSymlink)) {
                return;
            }
            if (materialized) {
                onEntryExtracted(destination);
            }

            if (symlink) {
                // A link can point outside the extraction root. Never change its target's metadata.
                if (Files.isSymbolicLink(destination)) {
                    try {
                        BasicFileAttributeView attributes = Files.getFileAttributeView(
                                destination, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                        attributes.setTimes(FileTime.fromMillis(entryDate.getTime()), null, null);
                    } catch (IOException | UnsupportedOperationException ignored) {
                        // Link timestamps are best effort, like File.setLastModified for ordinary entries.
                    }
                }
            } else {
                targetFileName.setLastModified(entryDate.getTime());
            }

            if (!symlink && !isIgnorePermissions() && mode != null && !isDirectory) {
                ArchiveEntryUtils.chmod(targetFileName, mode);
            }
        } catch (final FileNotFoundException ex) {
            getLogger().warn("Unable to expand to file " + targetFileName.getPath());
        }
    }

    /**
     * Notifies subclasses after an entry has been materialized, before applying its metadata.
     * Skipped entries and deferred symbolic-link copies do not issue this notification.
     *
     * @param destination the resolved destination of the extracted entry
     * @since 5.0.0
     */
    protected void onEntryExtracted(Path destination) {
        // Default implementations have no deferred work to invalidate.
    }

    /**
     * Resolves the trusted root, following each link before processing subsequent parent components.
     * @param directory the configured root, whose original spelling remains available to extraction hooks
     * @return the physical root, including any not-yet-existing suffix
     * @throws IOException if an existing component cannot be resolved
     */
    protected final Path resolveExtractionRoot(File directory) throws IOException {
        return resolvePath(Paths.get(encodableName(directory.getPath())), PathUse.ROOT);
    }

    /**
     * Resolves the mapped entry name and checks containment of its canonical destination.
     * @param directory the trusted extraction root
     * @param name the mapped destination name
     * @return a contained destination using canonical-file semantics for a final symbolic link
     * @throws IOException if an existing component cannot be resolved
     * @throws ArchiverException if the name is invalid, the destination is outside the root, the reader rejects
     *         an intermediate symbolic link, or the destination ends at a redirected Windows reparse point
     */
    protected final Path resolveExtractionPath(File directory, String name) throws IOException {
        return resolveExtractionPath(directory, name, PathUse.CANONICAL, name);
    }

    /**
     * Allows an archive reader to reject intermediate symbolic links in selected entry destinations.
     *
     * @return whether mapped entry paths are subject to strict traversal checks
     */
    protected boolean rejectIntermediateSymlinks() {
        return false;
    }

    /** Tracks which components of a single mapped entry are subject to strict traversal. */
    private static final class TraversalCheck {
        private final Path root;
        private final String archiveName;
        private final String mappedName;
        private final PathUse use;
        private int suffixLength;
        private boolean reachedRoot;
        private Path ancestorAlias;

        /** The suffix starts after any trusted spelling of the configured extraction directory. */
        private TraversalCheck(Path root, String archiveName, String mappedName, PathUse use, int suffixLength) {
            this.root = root;
            this.archiveName = archiveName;
            this.mappedName = mappedName;
            this.use = use;
            this.suffixLength = suffixLength;
        }

        /**
         * When the walk resumes the entry suffix, verify where its ancestor alias landed.
         * The remaining component count includes the next name to visit.
         */
        private void visitDirectory(Path directory, int remaining) {
            if (remaining > suffixLength) {
                return;
            }
            if (ancestorAlias != null) {
                if (directory.equals(root) || !root.startsWith(directory)) {
                    throw rejected(ancestorAlias);
                }
                ancestorAlias = null;
            }
            // A later ".." cannot make ancestor aliases trusted again.
            reachedRoot |= directory.equals(root);
        }

        /**
         * Reject an entry's intermediate link, allowing aliases of strict ancestors on the way to the root.
         * The remaining component count excludes the link and its as-yet unexpanded target.
         */
        private void followLink(Path link, int remaining) {
            if (remaining < suffixLength) {
                if (reachedRoot) {
                    throw rejected(link);
                }
                // Resolve the target in the same walk. Resume checking when only the original suffix remains.
                ancestorAlias = link;
                suffixLength = remaining;
            }
        }

        /** Reports the intermediate link along with both spellings of the entry. */
        private ArchiverException rejected(Path link) {
            String role = use == PathUse.HARD_LINK_TARGET ? "hard-link target" : "destination";
            return new ArchiverException("Cannot extract entry '" + archiveName + "': " + role + " '" + mappedName
                    + "' traverses symbolic link '" + link + "'");
        }
    }

    /** Determines how to handle a symbolic link or Windows reparse point at the final component. */
    protected enum PathUse {
        /** Follow the configured extraction root to its physical location. */
        ROOT,
        /** Preserve canonical-file semantics for subclass callers. */
        CANONICAL,
        /** Follow a final symbolic link to an existing directory and allow a junction to one. */
        DIRECTORY_ENTRY,
        /** Preserve a final symbolic link for validation and reject a redirected Windows reparse point. */
        OTHER_ENTRY,
        /** Preserve the final component for hard-link target type checks and identify it in traversal errors. */
        HARD_LINK_TARGET
    }

    /**
     * Replaces characters that the platform's file name encoding lacks with {@code ?}, as {@link File} does when it
     * accesses the file. {@link Path} rejects them instead, which fails extraction in a non-UTF-8 locale.
     *
     * @param name the path or entry name
     * @return the name itself if it can be a path or is invalid for another reason
     */
    private static String encodableName(String name) {
        try {
            Paths.get(name);
            return name;
        } catch (InvalidPathException e) {
            String encoding = System.getProperty("sun.jnu.encoding");
            if (IS_WINDOWS || encoding == null) {
                return name;
            }
            Charset charset = Charset.forName(encoding);
            return new String(name.getBytes(charset), charset);
        }
    }

    /** The destination is missing if the output is a single file, or if a subclass overrides the validation. */
    private void warnIfReplaced(File destination) {
        if (destination != null) {
            warnIfReplaced("Destination", destination.getPath());
        }
    }

    private void warnIfReplaced(String kind, String name) {
        String encodable = encodableName(name);
        if (!encodable.equals(name)) {
            getLogger()
                    .warn(
                            "{} '{}' is written as '{}': the file name encoding {} lacks some of its characters."
                                    + " Different names can end up as the same file. Use a UTF-8 locale to keep them.",
                            kind,
                            escapeNonAscii(name),
                            encodable,
                            System.getProperty("sun.jnu.encoding"));
        }
    }

    /** The log often has the same encoding as the file names, and would show the original name with {@code ?} too. */
    private static String escapeNonAscii(String name) {
        StringBuilder escaped = new StringBuilder();
        for (char c : name.toCharArray()) {
            if (c < 0x20 || c > 0x7e) {
                escaped.append(String.format("\\u%04x", (int) c));
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }

    /**
     * Parses a mapped name using either slash for absolute paths and native separators for relative paths.
     * Windows drive-relative names use the working directory of the named drive.
     *
     * @param name the entry name after applying file mappers
     * @return the parsed path, which may still be relative to the extraction root
     * @throws ArchiverException if the host cannot represent the name
     */
    private static Path mappedEntryPath(String name) {
        Path entry;
        String encodable = encodableName(name);
        try {
            // Preserve the previous resolver's portable absolute names and platform-native relative names.
            Path portable = Paths.get(encodable.replace('/', File.separatorChar).replace('\\', File.separatorChar));
            if (portable.isAbsolute()) {
                return portable;
            }
            entry = Paths.get(encodable);
        } catch (InvalidPathException e) {
            throw new ArchiverException("Invalid archive entry name (" + name + ")", e);
        }
        Path entryRoot = entry.getRoot();
        // A Windows drive-relative name (C:file) starts at that drive's working directory.
        if (entryRoot != null && entryRoot.toString().endsWith(":")) {
            return entry.toAbsolutePath();
        }
        return entry;
    }

    /**
     * Resolves a mapped entry against the physical extraction root and verifies containment.
     *
     * @param directory the configured extraction root
     * @param name the mapped entry name
     * @param use how to handle the entry's final component
     * @param archiveName the original archive member name for traversal diagnostics
     * @return the resolved destination inside or equal to the extraction root
     * @throws IOException if the root or an existing component cannot be resolved
     * @throws ArchiverException if the name is invalid, the destination is outside the root, the reader rejects
     *         an intermediate symbolic link, or the entry would replace a redirected Windows reparse point
     */
    protected final Path resolveExtractionPath(File directory, String name, PathUse use, String archiveName)
            throws IOException {
        Path root = resolveExtractionRoot(directory);
        Path entry = mappedEntryPath(name);
        // Only rootless entries can start at the resolved root. Windows rooted paths can be non-absolute.
        boolean rooted = entry.getRoot() != null;
        Path path = rooted ? root.resolve(entry) : entry;
        TraversalCheck check = null;
        boolean followFinalLink = use == PathUse.DIRECTORY_ENTRY;
        if (rejectIntermediateSymlinks()) {
            int prefix =
                    rooted ? trustedRootPrefixLength(path, directory.toPath().toAbsolutePath()) : 0;
            check = new TraversalCheck(root, archiveName, name, use, path.getNameCount() - prefix);
            // Only the configured root itself is trusted.
            followFinalLink &= path.getNameCount() == prefix;
        }
        Path destination = resolvePath(rooted ? path.getRoot() : root, path, use, check);
        if (followFinalLink && Files.isSymbolicLink(destination) && Files.isDirectory(destination)) {
            // The entries below the directory follow the link too.
            destination = resolvePath(destination, PathUse.ROOT);
        }
        if (!destination.startsWith(root)) {
            throw new ArchiverException("Entry is outside of the target directory (" + name + ")");
        }
        return destination;
    }

    /**
     * Matches an absolute configured root while ignoring harmless dot components in either spelling.
     * Parent components are compared literally so symlinks preceding {@code ..} retain their meaning.
     *
     * @param path the absolute mapped path whose suffix must remain unchanged
     * @param root the absolute configured destination before filesystem resolution
     * @return the number of components covered by the configured root, or zero when the prefix does not match
     */
    private static int trustedRootPrefixLength(Path path, Path root) {
        if (!root.getRoot().equals(path.getRoot())) {
            return 0;
        }
        int next = 0;
        for (Path component : root) {
            if (component.toString().equals(".")) {
                continue;
            }
            // Skip dots only while matching the trusted prefix; preserve every component of the remaining suffix.
            while (next < path.getNameCount() && path.getName(next).toString().equals(".")) {
                next++;
            }
            if (next == path.getNameCount() || !component.equals(path.getName(next))) {
                return 0;
            }
            next++;
        }
        return next;
    }

    /**
     * Resolves a path starting at its filesystem root. Intermediate links are followed before processing
     * a subsequent {@code ..}, even when the leaf is missing.
     *
     * @param path the path to resolve, relative to the working directory if necessary
     * @param use how to handle the final component
     * @return the resolved absolute path, including any missing suffix
     * @throws IOException if an existing component cannot be resolved
     * @throws ArchiverException if the entry would replace a redirected Windows reparse point
     */
    private Path resolvePath(Path path, PathUse use) throws IOException {
        Path absolute = path.toAbsolutePath();
        return resolvePath(absolute.getRoot(), absolute, use, null);
    }

    /**
     * Resolves the name components from a known physical prefix. An ordinary existing directory can be
     * verified in one real-path lookup. The component walk handles aliases, missing parents and the
     * entry's final component.
     *
     * @param current the physical starting directory or filesystem root
     * @param path the path whose name components remain to be resolved
     * @param use how to handle the final component
     * @param check the strict traversal check for this entry, or {@code null} to follow intermediate links
     * @return the resolved absolute path, including any missing suffix
     * @throws IOException if a parent is not a directory, the link expansion limit is exceeded,
     *         or an existing component cannot be resolved
     * @throws ArchiverException if the reader rejects an intermediate symbolic link or the entry would
     *         replace a redirected Windows reparse point
     */
    private Path resolvePath(Path current, Path path, PathUse use, TraversalCheck check) throws IOException {
        Path prefix = use == PathUse.ROOT ? path : path.getParent();
        if (prefix != null) {
            Path directory = current.resolve(prefix);
            if (isOrdinaryDirectory(directory)) {
                if (use == PathUse.ROOT) {
                    return directory;
                }
                current = directory;
                path = path.getFileName();
            }
        }
        Deque<Path> remaining = new ArrayDeque<>();
        path.forEach(remaining::addLast);
        int links = 0;
        while (!remaining.isEmpty()) {
            if (check != null) {
                check.visitDirectory(current, remaining.size());
            }
            Path name = remaining.removeFirst();
            if (name.toString().isEmpty() || name.toString().equals(".")) {
                continue;
            }
            if (name.toString().equals("..")) {
                if (current.getParent() != null) {
                    current = current.getParent();
                }
                continue;
            }
            Path candidate = current.resolve(name);
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(candidate, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException ignored) {
                current = candidate;
                continue;
            }
            if (attributes.isSymbolicLink()) {
                if (remaining.isEmpty() && use != PathUse.ROOT) {
                    if (use == PathUse.CANONICAL) {
                        // Windows canonical files can retain the link name even for an existing target.
                        if (IS_WINDOWS && Files.exists(candidate)) {
                            return candidate.toRealPath();
                        }
                        Path canonical = candidate.toFile().getCanonicalFile().toPath();
                        // Spell its parent like the root even when macOS uses a different Unicode form.
                        Path parent = canonical.getParent();
                        return parent == null
                                ? canonical
                                : resolvePath(parent, PathUse.ROOT).resolve(canonical.getFileName());
                    }
                    return candidate;
                }
                if (check != null) {
                    check.followLink(candidate, remaining.size());
                }
                if (++links > 64) {
                    throw new FileSystemLoopException(path.toString());
                }
                // Resolve the target against the physical parent. Do not normalize away link/.. components.
                Path target = current.resolve(Files.readSymbolicLink(candidate)).toAbsolutePath();
                for (int i = target.getNameCount() - 1; i >= 0; i--) {
                    remaining.addFirst(target.getName(i));
                }
                current = target.getRoot();
            } else if (IS_WINDOWS && attributes.isOther()) {
                // Windows reports junctions as "other", and from JDK 26 they no longer report as directories.
                current = candidate.toRealPath();
                boolean directoryRequired = !remaining.isEmpty();
                if (use != PathUse.ROOT
                        && remaining.stream()
                                .allMatch(component -> component.toString().equals("."))
                        && !current.equals(candidate.toRealPath(LinkOption.NOFOLLOW_LINKS))) {
                    if (use != PathUse.DIRECTORY_ENTRY) {
                        throw new ArchiverException(
                                "Cannot extract to a redirected Windows reparse point (" + candidate + ")");
                    }
                    directoryRequired = true;
                }
                if (directoryRequired
                        && !Files.readAttributes(current, BasicFileAttributes.class)
                                .isDirectory()) {
                    throw new NotDirectoryException(candidate.toString());
                }
            } else {
                if (!remaining.isEmpty() && !attributes.isDirectory()) {
                    throw new NotDirectoryException(candidate.toString());
                }
                // With no unresolved parent links or dots, this also handles Windows casing and short names.
                current = resolveDirectory(candidate, attributes);
            }
        }
        return current;
    }

    /**
     * Checks whether the directory spelling exactly matches its current real path, including case on Windows.
     *
     * @param directory the absolute path of the root or entry parent
     * @return {@code true} if the path names a directory with that spelling and the component walk can be skipped
     */
    private static boolean isOrdinaryDirectory(Path directory) {
        try {
            Path real = directory.toRealPath();
            // Windows Path.equals folds case; on Unix it compares the underlying filename bytes.
            boolean sameSpelling = IS_WINDOWS ? directory.toString().equals(real.toString()) : directory.equals(real);
            return sameSpelling && Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ignored) {
            // The walk handles missing components, link expansion limits, and filesystem-specific errors.
            return false;
        }
    }

    /**
     * Resolves one existing component. An ordinary directory's real path can be reused when the
     * freshly read file key matches the cached identity.
     *
     * @param candidate the component under its resolved parent
     * @param attributes the attributes read without following the final link
     * @return the component's real path
     * @throws IOException if the real path cannot be obtained
     */
    private Path resolveDirectory(Path candidate, BasicFileAttributes attributes) throws IOException {
        Object key = attributes.fileKey();
        // Reparse points and providers without file identities need fresh resolution. Do not cache file leaves.
        if (resolvedDirectories == null || !attributes.isDirectory() || attributes.isOther() || key == null) {
            return candidate.toRealPath();
        }
        ResolvedDirectory cached = resolvedDirectories.get(candidate);
        if (cached != null && key.equals(cached.fileKey)) {
            return cached.path;
        }
        Path resolved = candidate.toRealPath();
        // Only retain spellings that already match the resolved path; aliases still need fresh resolution.
        if (candidate.equals(resolved)) {
            resolvedDirectories.put(candidate, new ResolvedDirectory(key, resolved));
            if (resolvedDirectories.size() > 1024) {
                Iterator<Path> oldest = resolvedDirectories.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
        } else {
            resolvedDirectories.remove(candidate);
        }
        return resolved;
    }

    /**
     * Creates a symbolic link. Visible for testing, so a test can simulate a file system that refuses links.
     *
     * @param link the link to create
     * @param target the link target as stored in the archive
     * @throws IOException if the link cannot be created
     * @since 4.15.0
     */
    protected void createSymbolicLink(File link, File target) throws IOException {
        SymlinkUtils.createSymbolicLink(link, target);
    }

    /**
     * Writes a file or symbolic link. When replacing a final symlink, finish the new entry beside it before
     * moving it into place. A sibling also gives a relative link target the same parent during creation.
     *
     * @param directory the configured extraction root
     * @param destination the resolved output path
     * @param contents the regular file contents
     * @param target the archived target, or null or empty for a regular file
     * @param entryName the mapped name for diagnostics
     * @param replaceLink whether the existing final symlink is to be replaced
     * @return whether the entry was written
     * @throws IOException if writing or installing the entry fails
     */
    private boolean writeFileOrSymlink(
            File directory,
            Path destination,
            InputStream contents,
            String target,
            String entryName,
            boolean replaceLink)
            throws IOException {
        boolean file = target == null || target.isEmpty();
        // Keep partial files private while letting the file itself inherit ordinary creation permissions.
        // Relative symlinks need the final parent so that Windows can determine their target type.
        Path staging = replaceLink && file ? Files.createTempDirectory(destination.getParent(), ".plexus-") : null;
        Path output = destination;
        if (staging != null) {
            output = staging.resolve("entry");
        } else if (replaceLink) {
            output = Files.createTempFile(destination.getParent(), ".plexus-", ".tmp");
        }
        try {
            if (file) {
                Files.copy(contents, output, REPLACE_EXISTING);
            } else {
                if (replaceLink) {
                    Files.delete(output);
                }
                if (!createSymlinkEntry(resolveExtractionRoot(directory), output, destination, target, entryName)) {
                    return false;
                }
            }
            if (replaceLink) {
                try {
                    Files.move(output, destination, ATOMIC_MOVE, REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException | AccessDeniedException e) {
                    // Windows reports access denied when an atomic move would replace a directory link.
                    if (e instanceof AccessDeniedException && !(IS_WINDOWS && Files.isSymbolicLink(destination))) {
                        throw e;
                    }
                    Files.move(output, destination, REPLACE_EXISTING);
                }
            }
            return true;
        } finally {
            if (replaceLink) {
                Files.deleteIfExists(output);
                if (staging != null) {
                    Files.delete(staging);
                }
            }
        }
    }

    /**
     * @param root the physical extraction root
     * @param output the path at which to create the link
     * @param destination the final path for a deferred copy
     * @param target the archived link target
     * @param entryName the mapped name for diagnostics
     * @return {@code true} if the link exists on disk, {@code false} if it was skipped or deferred
     * @throws IOException if the failure mode requires extraction to fail
     */
    private boolean createSymlinkEntry(Path root, Path output, Path destination, String target, String entryName)
            throws IOException {
        try {
            createSymbolicLink(output.toFile(), new File(target));
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            if (symlinkFailureMode == SymlinkFailureMode.FAIL) {
                if (e instanceof IOException) {
                    throw (IOException) e;
                }
                throw new IOException("Cannot create symbolic link " + destination, e);
            }
            boolean copy = symlinkFailureMode == SymlinkFailureMode.COPY_TARGET && deferredSymlinks != null;
            getLogger()
                    .warn(
                            "Cannot create symbolic link {} -> {} ({}). On Windows this needs the 'Create symbolic"
                                    + " links' right or Developer Mode; {}.",
                            entryName,
                            target,
                            e.getMessage(),
                            copy ? "the link target will be copied instead" : "the entry is skipped");
            if (copy) {
                deferredSymlinks.add(root, destination.toFile(), target, entryName);
            }
            return false;
        }
    }

    /**
     * Counter for casing message emitted, visible for testing.
     */
    final AtomicInteger casingMessageEmitted = new AtomicInteger(0);

    // Visible for testing
    protected boolean shouldExtractEntry(File targetDirectory, File targetFileName, String entryName, Date entryDate)
            throws IOException {
        // Kelvin sign, Greek question mark and Greek varia have ASCII canonical equivalents.
        String previous =
                entrySpellings == null || entryName.chars().allMatch(c -> c < 128 && c != 'K' && c != ';' && c != '`')
                        ? null
                        : entrySpellings.put(targetFileName.toPath(), entryName);

        //     entryname  | entrydate | filename   | filedate | behavior
        // (1) readme.txt | 1970      | -          | -        | always extract if the file does not exist
        // (2) readme.txt | 1970      | readme.txt | 2020     | do not overwrite unless isOverwrite() is true
        // (3) readme.txt | 2020      | readme.txt | 1970     | always override when the file is older than the archive
        // entry
        // (4) README.txt | 1970      | readme.txt | 2020     | case-insensitive filesystem: warn + do not overwrite
        // unless isOverwrite()
        //                                                      case-sensitive filesystem: extract without warning
        // (5) README.txt | 2020      | readme.txt | 1970     | case-insensitive filesystem: warn + overwrite because
        // entry is newer
        //                                                      case-sensitive filesystem: extract without warning

        // The canonical file name follows the name of the archive entry, but takes into account the case-
        // sensitivity of the filesystem. So on a case-sensitive file system, file.exists() returns false for
        // scenario (4) and (5).
        // No matter the case sensitivity of the file system, file.exists() returns false when there is no file with the
        // same name (1).
        if (!targetFileName.exists()) {
            return true;
        }

        Path requestedPath = resolveExtractionRoot(targetDirectory).resolve(mappedEntryPath(entryName));
        String requestedName = requestedPath.toString();
        String existingName =
                existingEntrySpelling(requestedPath, targetFileName.toPath()).toString();
        boolean fileOnDiskIsOlderThanEntry = targetFileName.lastModified() < entryDate.getTime();

        if (previous != null
                && !previous.equals(entryName)
                && Normalizer.normalize(previous, Normalizer.Form.NFC)
                        .equals(Normalizer.normalize(entryName, Normalizer.Form.NFC))) {
            getLogger()
                    .warn(
                            "Archive entries '{}' and '{}' differ only by Unicode normalization and refer to the same file.",
                            escapeNonAscii(previous),
                            escapeNonAscii(entryName));
        } else if (!requestedName.equals(existingName) && requestedName.equalsIgnoreCase(existingName)) {
            String casingMessage = String.format(
                    Locale.ENGLISH,
                    "Archive entry '%s' and existing file '%s' names differ only by case."
                            + " This may lead to an unexpected outcome on case-insensitive filesystems.",
                    entryName,
                    existingName);
            getLogger().warn(casingMessage);
            casingMessageEmitted.incrementAndGet();
        }

        // Override the existing file if isOverwrite() is true or if the file on disk is older than the one in the
        // archive
        return isOverwrite() || fileOnDiskIsOlderThanEntry;
    }

    /**
     * Looks up the spelling used on disk for the case-mismatch warning. On Windows the lookup keeps
     * junction names in the requested path. If that spelling cannot be looked up, it uses the resolved destination.
     *
     * @param requestedPath the path with the spelling supplied by the entry or mapper
     * @param destination the existing destination selected by the resolver
     * @return the path spelling to compare with the requested name
     * @throws IOException if the destination spelling cannot be determined
     */
    private Path existingEntrySpelling(Path requestedPath, Path destination) throws IOException {
        if (IS_WINDOWS) {
            try {
                // Look up each name as stored on disk, keeping the junction name in the path.
                return requestedPath.toRealPath(LinkOption.NOFOLLOW_LINKS);
            } catch (IOException ignored) {
                // A mapped name such as missing/../file may exist only at its resolved destination.
            }
        }
        return resolvePath(destination, PathUse.OTHER_ENTRY);
    }
}
