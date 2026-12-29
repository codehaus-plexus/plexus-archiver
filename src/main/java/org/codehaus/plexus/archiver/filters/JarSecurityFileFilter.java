package org.codehaus.plexus.archiver.filters;

import java.io.InputStream;

import org.codehaus.plexus.archiver.ArchiveFileFilter;

/**
 * @deprecated Use {@link JarSecurityFileSelector}
 */
@Deprecated
public class JarSecurityFileFilter implements ArchiveFileFilter {

    public static final String[] SECURITY_FILE_PATTERNS = JarSecurityFileSelector.SECURITY_FILE_PATTERNS;

    @Override
    public boolean include(InputStream dataStream, String entryName) {
        return !JarSecurityFileSelector.isSecurityFile(entryName);
    }
}
