/*
 * Copyright 2007 The Codehaus Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */
package org.codehaus.plexus.archiver.filters;

import javax.annotation.Nonnull;
import javax.inject.Named;
import javax.inject.Singleton;

import java.io.IOException;

import org.codehaus.plexus.components.io.fileselectors.FileInfo;
import org.codehaus.plexus.components.io.fileselectors.FileSelector;

/**
 * @since 1.0-alpha-9
 */
@Singleton
@Named("jar-security")
public class JarSecurityFileSelector implements FileSelector {
    public static final String[] SECURITY_FILE_PATTERNS = {
        "META-INF/*.RSA",
        "META-INF/*.DSA",
        "META-INF/*.SF",
        "META-INF/*.EC",
        "META-INF/*.rsa",
        "META-INF/*.dsa",
        "META-INF/*.sf",
        "META-INF/*.ec"
    };

    @Override
    public boolean isSelected(@Nonnull FileInfo fileInfo) throws IOException {
        return !isSecurityFile(fileInfo.getName());
    }

    static boolean isSecurityFile(String name) {
        for (String pattern : SECURITY_FILE_PATTERNS) {
            if (matches(pattern, name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Matches a whole name, case-sensitively: {@code *} stands for any characters, path separators included,
     * and {@code ?} for exactly one.
     */
    static boolean matches(String pattern, String name) {
        int p = 0;
        int n = 0;
        int star = -1;
        int resume = 0;
        while (n < name.length()) {
            if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                resume = n;
            } else if (p < pattern.length() && (pattern.charAt(p) == '?' || pattern.charAt(p) == name.charAt(n))) {
                p++;
                n++;
            } else if (star >= 0) {
                // let the last star take one more character and try again
                p = star + 1;
                n = ++resume;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') {
            p++;
        }
        return p == pattern.length();
    }
}
