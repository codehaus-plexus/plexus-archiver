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

package org.codehaus.plexus.archiver.util;

import java.io.File;

import org.codehaus.plexus.util.Os;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UnixDetectionTest {

    @Test
    void sameAsPlexusUtilsHere() {
        assertEquals(
                Os.isFamily(Os.FAMILY_UNIX),
                ArchiveEntryUtils.isUnix(File.pathSeparator, System.getProperty("os.name")));
    }

    @ParameterizedTest
    @CsvSource({
        "':', Linux, true",
        "':', Mac OS X, true",
        "':', Mac OS, false",
        "':', OpenVMS, false",
        "';', Windows 11, false",
        "';', OS/2, false"
    })
    void byPlatform(String pathSeparator, String osName, boolean unix) {
        assertEquals(unix, ArchiveEntryUtils.isUnix(pathSeparator, osName));
    }
}
