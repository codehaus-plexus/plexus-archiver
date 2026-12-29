# Migration Guide

This page documents breaking API changes by major version and their replacements.

---

## Migrating to 5.0.0

### Java 17 is required

Plexus Archiver 5.0.0 needs Java 17 or later, both to compile against and at run time. On an older version, its classes
fail to load with an `UnsupportedClassVersionError`. Projects that still run on Java 8 or 11 stay on the `4.x` line.

---

### Extraction: links and existing files

These changes apply to code that extracts into a directory that already has content, and to TAR archives with hard links.
No API changes, so the compiler does not report them.

| An archive entry | In 4.x | In 5.0.0 |
|------------------|--------|----------|
| File over an existing link, overwrite on (default) | Wrote through the link and changed its target | Replaces the link. The target is untouched |
| File over an existing link, overwrite off, entry newer than the target | Wrote through the link and changed its target | Fails: `Cannot overwrite symbolic link` |
| File over a link whose target does not exist | Failed | Replaces the link with overwrite on, fails with overwrite off |
| Link over an existing link, overwrite on | Kept the existing link | Replaces the existing link |
| Directory over an existing file | Ignored the entry | Fails |
| TAR hard link | Created an empty file | Creates the file with the contents of the link's target |
| TAR hard link whose target is not an earlier entry | Created an empty file | Fails |

To keep updating the target of a link, extract to the target's own directory. The complete rules are in
[Extraction paths and symbolic links](extraction-paths.html) and [TAR hard links](hard-links.html).

---

### Service providers: creation methods take a configurer

The creation methods without parameters are removed from the provider interfaces and all their implementations.
Pass a configurer. An empty one gives the instance that the old method returned.

| Removed | Replacement |
|---------|-------------|
| `ArchiverProvider.newArchiver()` | `newArchiver(configurer -> {})` |
| `UnArchiverProvider.newUnarchiver()` | `newUnarchiver(configurer -> {})` |
| `PlexusIoResourceCollectionProvider.newPlexusIoResourceCollection()` | `newPlexusIoResourceCollection(configurer -> {})` |

See [Service Providers](providers.html) for what a configurer can set.

---

### `ArchiverManager`: changes for implementations and subclasses

Code that only calls an `ArchiverManager` needs no change. `getAvailableArchivers()`, `getAvailableUnArchivers()` and
`getAvailableResourceCollections()` work as before.

- **Own implementations of `ArchiverManager`** must add the new methods `getArchiverFactory`, `getUnArchiverFactory`, and
  `getResourceCollectionFactory`, each with a `String` and a `File` parameter.
- **Subclasses of `DefaultArchiverManager` and `ServiceLoaderArchiverManager`** can no longer override
  `getAvailableUnArchivers()`, `getAvailableResourceCollections()`, or the lookup methods `getArchiver`, `getUnArchiver`,
  and `getResourceCollection`. They are now `final`. Implement `ArchiverManager` and delegate to the default manager
  instead.

---

### Removed APIs

The following APIs that were previously marked `@Deprecated` have been removed in 5.0.0.

### `Archiver`: removed `addDirectory` overloads

The four `addDirectory` overloads on `Archiver` are removed. When creating an archiver through an
`ArchiverProvider`, configure its directories with `newArchiver(Consumer<ArchiverConfigurer>)` and a fluent
`FileSet` specification. This keeps concrete file set implementations and the legacy `File` API out of application
code.

| Removed | Replacement |
|---------|-------------|
| `archiver.addDirectory(File dir)` | `c.addFileSet(FileSet.of(path))` |
| `archiver.addDirectory(File dir, String prefix)` | `c.addFileSet(FileSet.of(path).prefixed(prefix))` |
| `archiver.addDirectory(File dir, String[] includes, String[] excludes)` | `c.addFileSet(FileSet.of(path).including(includes).excluding(excludes))` |
| `archiver.addDirectory(File dir, String prefix, String[] includes, String[] excludes)` | `c.addFileSet(FileSet.of(path).prefixed(prefix).including(includes).excluding(excludes))` |

```java
// Before
archiver.addDirectory(new File("src/main/resources"));
archiver.addDirectory(new File("src/main/resources"), "resources/");
archiver.addDirectory(new File("src"), null, new String[]{"**/*.class"});

// After
Archiver archiver = provider.newArchiver(configurer -> {
    configurer.addFileSet(FileSet.of(Path.of("src/main/resources")));
    configurer.addFileSet(FileSet.of(Path.of("src/main/resources")).prefixed("resources/"));
    configurer.addFileSet(FileSet.of(Path.of("src")).excluding(List.of("**/*.class")));
});
```

The returned `Archiver` retains its existing mutable API. The provider overload centralizes initial content
configuration but does not make the legacy `Archiver` implementation immutable.

---

### `Archiver`: removed `addArchivedFileSet(File)` overloads

The four `addArchivedFileSet(File, ...)` overloads are removed. Use a fluent `ArchivedFileSet` specification with
the provider configurer.

| Removed | Replacement |
|---------|-------------|
| `archiver.addArchivedFileSet(File archive)` | `c.addArchivedFileSet(ArchivedFileSet.of(path))` |
| `archiver.addArchivedFileSet(File archive, String prefix)` | `c.addArchivedFileSet(ArchivedFileSet.of(path).prefixed(prefix))` |
| `archiver.addArchivedFileSet(File archive, String[] includes, String[] excludes)` | `c.addArchivedFileSet(ArchivedFileSet.of(path).including(includes).excluding(excludes))` |
| `archiver.addArchivedFileSet(File archive, String prefix, String[] includes, String[] excludes)` | `c.addArchivedFileSet(ArchivedFileSet.of(path).prefixed(prefix).including(includes).excluding(excludes))` |

```java
// Before
archiver.addArchivedFileSet(new File("libs/dependency.jar"));
archiver.addArchivedFileSet(new File("libs/dependency.jar"), "lib/");

// After
Archiver archiver = provider.newArchiver(configurer -> {
    configurer.addArchivedFileSet(ArchivedFileSet.of(Path.of("libs/dependency.jar")));
    configurer.addArchivedFileSet(ArchivedFileSet.of(Path.of("libs/dependency.jar")).prefixed("lib/"));
});
```

---

### `Archiver`: `getFiles()` → `getResources()`

`getFiles()` returned a `Map<String, ArchiveEntry>` snapshot; `getResources()` returns a lazy `ResourceIterator`.

```java
// Before
Map<String, ArchiveEntry> files = archiver.getFiles();
for (Map.Entry<String, ArchiveEntry> e : files.entrySet()) {
    process(e.getKey(), e.getValue());
}

// After
ResourceIterator it = archiver.getResources();
while (it.hasNext()) {
    ArchiveEntry entry = it.next();
    process(entry.getName(), entry);
}
```

---

### `Archiver` / `UnArchiver`: `setUseJvmChmod` / `isUseJvmChmod` — removed with no replacement

These methods were no-ops since version 2.2: the JVM chmod path has always been used. Simply remove any calls to them.

```java
// Before
archiver.setUseJvmChmod(true);   // remove this line
unArchiver.setUseJvmChmod(true); // remove this line
```

---

### `Archiver`: `setLastModifiedDate(Date)` / `getLastModifiedDate()` → `FileTime` API

`java.util.Date`-based methods are replaced by `java.nio.file.attribute.FileTime`.

| Removed | Replacement |
|---------|-------------|
| `setLastModifiedDate(Date date)` | `setLastModifiedTime(FileTime.fromMillis(date.getTime()))` |
| `getLastModifiedDate()` | `getLastModifiedTime()` (returns `FileTime`) |

```java
// Before
archiver.setLastModifiedDate(new Date(1234567890000L));
Date d = archiver.getLastModifiedDate();

// After
import java.nio.file.attribute.FileTime;

archiver.setLastModifiedTime(FileTime.fromMillis(1234567890000L));
FileTime ft = archiver.getLastModifiedTime();
```

---

### `Archiver`: `configureReproducible(Date)` → `configureReproducibleBuild(FileTime)`

```java
// Before
archiver.configureReproducible(new Date(1234567890000L));

// After
import java.nio.file.attribute.FileTime;

archiver.configureReproducibleBuild(FileTime.fromMillis(1234567890000L));
```

---

### `JarArchiver`: JAR Index support removed

`setIndex(boolean)`, `addConfiguredIndexJars(File)`, and `setManifestEncoding(String)` are removed.
So are the protected methods `findJarName(String, String[])` and `writeIndexLikeList(List, List, PrintWriter)`.
JAR Index was deprecated by the JDK itself ([JDK-8302819](https://bugs.openjdk.org/browse/JDK-8302819)) and is no longer supported by modern class loaders.

Simply remove any calls to these methods. No functional replacement is needed — modern JVMs do not use the index for class loading.

```java
// Before
archiver.setIndex(true);
archiver.addConfiguredIndexJars(dependencyJar);
archiver.setManifestEncoding("UTF-8"); // was already a no-op

// After — remove all three lines
```

---

### `ArchiveFileFilter` / `JarSecurityFileFilter` / `FilterSupport` — removed

These classes are removed. Use the `FileSelector` API via `addFileSet` instead.

| Removed | Replacement |
|---------|-------------|
| `ArchiveFileFilter` | `org.codehaus.plexus.components.io.fileselectors.FileSelector` |
| `JarSecurityFileFilter` | `org.codehaus.plexus.archiver.filters.JarSecurityFileSelector` |
| `FilterSupport` | `FileSelector` passed directly to a `FileSet` |

```java
// Before
archiver.addArchivedFileSet(archive, new ArchiveFileFilter[]{new JarSecurityFileFilter()});

// After
import org.codehaus.plexus.archiver.filters.JarSecurityFileSelector;

Archiver archiver = provider.newArchiver(configurer -> configurer.addArchivedFileSet(
    ArchivedFileSet.of(archive.toPath()).selectedBy(List.of(new JarSecurityFileSelector()))));
```

---

### `par.PlexusIoJarFileResourceCollection` → `par.PlexusIoParFileResourceCollection`

The old name is removed. Only the class name changes:

```java
// Before
import org.codehaus.plexus.archiver.par.PlexusIoJarFileResourceCollection;

// After
import org.codehaus.plexus.archiver.par.PlexusIoParFileResourceCollection;
```

`org.codehaus.plexus.archiver.jar.PlexusIoJarFileResourceCollection`, for JAR files, is not affected.

---

### `AbstractArchiver`: `getRawDefaultFileMode()` → `getDefaultFileMode()`

```java
// Before
int mode = archiver.getRawDefaultFileMode();

// After
int mode = archiver.getDefaultFileMode();
```

---

### `ArchiveEntry`: `getFile()` → `getInputStream()`

`ArchiveEntry` entries are no longer backed by `File` objects. Use the resource stream instead.

```java
// Before
File f = entry.getFile();

// After
InputStream in = entry.getInputStream();
```

---

### `zip/AddedDirs`: `asStringStack()` → `asStringDeque()`

```java
// Before
Stack<String> dirs = addedDirs.asStringStack(entry);

// After
Deque<String> dirs = addedDirs.asStringDeque(entry);
```
