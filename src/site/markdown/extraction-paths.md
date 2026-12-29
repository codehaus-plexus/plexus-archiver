# Extraction paths and symbolic links

Extractors resolve existing path components before checking that output stays
inside the destination directory. Symbolic links are followed before processing
subsequent `..` components, including when the output file does not exist yet.
The same rules resolve the configured destination directory and classify it as
a file or directory.

For an existing root or entry parent, the resolver checks whether its spelling
matches its current physical directory. A match lets it skip the component
walk for that directory. Otherwise it walks the components and reuses cached
directories only after a fresh check of their filesystem identity without
following symbolic links. The cache lasts for one extraction. Resolution
stops after 64 symbolic-link expansions, rejecting cyclic or excessively long
paths.

The directory archiver (`dir`) also keeps the entries it copies inside its
destination directory. It fails with an `ArchiverException` if an entry's name
or an existing link in its path leads outside, or if a directory entry is itself
such a link. A file or link entry that names the destination directory itself,
such as `.`, also fails. A link entry can still point anywhere, and a leading
slash in an entry name is ignored.

## Archive formats and compatibility

TAR, including its compressed variants, and ZIP-based formats such as JAR,
WAR, and EAR use the shared entry extractor. The following behavior applies
with either setting of the TAR traversal option:

- When traversal is allowed, intermediate symbolic links are followed before
  subsequent parent components are processed. Containment is checked even
  when the destination leaf does not exist. The overwrite check and the write
  both use the resolved destination.
- On Linux, a locale without UTF-8, such as `LC_ALL=C`, cannot represent
  names such as `café.txt`. The missing characters are written as `?`, with a
  warning for each entry, so different names can end up as the same file. Use
  a UTF-8 locale to keep the names.
- On Windows, a drive-relative mapper result such as `C:out\file` is relative
  to the working directory of that drive. Its resolved destination must still
  be inside the extraction directory.
- On Windows, an existing NTFS junction can serve as an extraction directory
  when its resolved target is inside the extraction root. For example, if
  `assets` is such a junction, both the directory entry `assets/` and the file
  entry `assets/logo.png` are accepted. The file can also be extracted when
  the archive omits the directory entry. A regular-file or symbolic-link entry
  named `assets` cannot replace the junction. The same containment check
  applies to the directory entry and to entries beneath it.
- With overwrite enabled (the default), a regular-file or symbolic-link entry
  replaces an existing final symbolic link, including a dangling link. For
  example, if `assets/logo.png` is a symlink, the archive entry becomes the
  new `assets/logo.png` and the former target is untouched. With overwrite
  disabled, a symbolic-link entry keeps the existing link. A regular-file
  entry skips a link to an up-to-date regular file inside the extraction
  directory. Otherwise it fails instead of writing through the link.
- A regular file replacing a link is written to a temporary file beside the
  link. On POSIX filesystems, the replacement retains owner-only permissions
  when the archive has no mode or the extractor ignores permissions.
  The extractor tries an atomic move first and falls back to a regular
  replacement if the filesystem cannot replace the link atomically.
- A directory entry accepts a final symlink to an existing directory inside
  the extraction directory unless the TAR traversal option is enabled.
  It rejects any other final link. The
  overwrite setting makes no difference. A directory entry selected for
  writing over an existing regular file also fails.
- Symbolic links are created using the target stored in the archive. The
  extractor skips permission changes for link entries and attempts to set the
  modification time on the link itself. Link timestamps are best effort and
  depend on filesystem support. The target's permissions and timestamps are
  preserved.

Standalone GZIP, BZIP2, Snappy, XZ, and Zstandard extractors use the shared
destination validation and may report invalid destination paths during
validation. Each uses a format-specific stream copy to its configured output
file. The per-entry rules above apply to the archive readers.

## Optional TAR traversal policy

By default, TAR extractors allow intermediate directory symbolic links that
resolve inside the destination directory. To reject these paths, enable
`failOnSymlinkTraversal` before extraction:

```java
TarUnArchiver extractor = new TarUnArchiver(inputArchive);
extractor.setDestDirectory(outputDirectory);
extractor.setFailOnSymlinkTraversal(true);
extractor.extract();
```

The setting defaults to `false` and is inherited by compressed TAR extractors.
It is a TAR-specific API; the `UnArchiver` interface and provider configuration
interfaces do not expose it. Assembly's `archiverConfig` configures archivers,
rather than extractors.

With either setting, subclass extraction hooks receive the original entry name
and mapper array. The shared extractor applies each mapper once, in order,
then resolves the mapped name. If that name is not a valid path, for example
because it contains a NUL character, extraction throws an `ArchiverException`
with the name and the underlying `InvalidPathException`.

When enabled, the extractor checks selected, mapped output paths before
overwrite decisions or filesystem changes. It rejects intermediate symbolic
links, including existing links and links created by earlier archive entries.
An intermediate symbolic link appears before the path's last component. A
directory entry whose last component is a symbolic link is rejected as well.
Ordinary symbolic-link entries are still allowed. Excluded entries are skipped.

The configured destination directory is trusted even when its path contains
symbolic links or a symbolic link followed by `..`. Absolute mapped paths can
reach the root through an ancestor alias, such as `/var` referring to
`/private/var` on macOS. A separate alias pointing directly at the destination
root is accepted only in the configured root spelling. Once a path reaches the
root, further intermediate symbolic links are checked even if followed by `..`.
Harmless dot components in either root spelling do not bypass these checks.

An offending entry immediately throws `ArchiverException`, identifying the
archive entry, mapped destination, and symbolic link. Earlier output files can
remain in the destination directory. Physical containment is checked with
either setting; the policy does not require a preliminary archive scan or
temporary storage of archive payloads.
