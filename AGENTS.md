# AGENTS.md for plexus-archiver 4.x

Follow the [Plexus guide](https://github.com/codehaus-plexus/.github/blob/master/CONTRIBUTING.md). Keep one concern per PR. Show the failing and passing regression test. Discuss public API changes on the issue first. Report vulnerabilities privately.

- This is the 4.x line for Java 8, on the default branch; `master` is the 5.x line for Java 17. A fix for code that exists on both needs a pull request on each; say which one is its twin.
- Every format is registered twice: as a JSR-330 component with a `@Named` hint, and through `ServiceLoader` in `src/main/resources/META-INF/services`, for callers without an injection container. A new format needs both.
- `ServiceLoaderArchiverManagerTest` lists every format by name and fails until a new one is added there.
- The table in `src/site/markdown/index.md` lists the supported formats; keep it in step.

