/*
 * Copyright MojoHaus and Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package org.codehaus.plexus.archivers.internal;

import org.apache.commons.compress.compressors.CompressorInputStream;
import org.codehaus.plexus.archiver.ArchiverException;

/**
 * Checks for the compression libraries that applications declare only if they use the format.
 */
public final class OptionalCompressors {

    private OptionalCompressors() {}

    /**
     * Fails if {@code org.tukaani:xz} is missing.
     *
     * @throws ArchiverException if the library is not on the class path
     */
    public static void requireXz() throws ArchiverException {
        require("org.tukaani.xz.XZInputStream", "xz", "org.tukaani:xz");
    }

    /**
     * Fails if {@code com.github.luben:zstd-jni} is missing.
     *
     * @throws ArchiverException if the library is not on the class path
     */
    public static void requireZstd() throws ArchiverException {
        require("com.github.luben.zstd.ZstdInputStream", "zstd", "com.github.luben:zstd-jni");
    }

    private static void require(String className, String format, String artifact) throws ArchiverException {
        try {
            // Commons Compress is what links against the library, so ask its class loader.
            Class.forName(className, false, CompressorInputStream.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new ArchiverException(
                    "The " + format + " format requires " + artifact
                            + " on the class path; declare it as a dependency, for a Maven plugin in the"
                            + " <dependencies> of that plugin",
                    e);
        }
    }
}
