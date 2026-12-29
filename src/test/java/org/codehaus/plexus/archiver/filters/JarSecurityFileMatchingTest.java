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

package org.codehaus.plexus.archiver.filters;

import java.util.Random;

import org.codehaus.plexus.util.SelectorUtils;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Compares the pattern matching of the signature file filter with the plexus-utils method it replaces.
 */
class JarSecurityFileMatchingTest {

    private static final String ALPHABET = "METAINF-/\\.SFRDECsfrdec*?x\n\u00e9\ud83d\ude00";

    private final Random random = new Random(1);

    @Test
    void sameNamesAsPlexusUtilsForTheSecurityPatterns() {
        String[] parts = {
            "", "META-INF", "meta-inf", "/", "\\", ".", "a", "SF", "Sf", "sf", "RSA", "DSA", "EC", "rsa", "ec", "*"
        };
        for (int i = 0; i < 200_000; i++) {
            StringBuilder name = new StringBuilder();
            for (int j = random.nextInt(7); j > 0; j--) {
                name.append(parts[random.nextInt(parts.length)]);
            }
            for (String pattern : JarSecurityFileSelector.SECURITY_FILE_PATTERNS) {
                assertSame(pattern, name.toString());
            }
        }
    }

    @Test
    void sameResultAsPlexusUtilsForAnyPattern() {
        // the pattern array is public and mutable
        for (int i = 0; i < 500_000; i++) {
            assertSame(randomString(7), randomString(9));
        }
    }

    private String randomString(int maxLength) {
        String alphabet = random.nextBoolean() ? ALPHABET : "a.*?/";
        StringBuilder result = new StringBuilder();
        for (int i = random.nextInt(maxLength); i > 0; i--) {
            result.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return result.toString();
    }

    private static void assertSame(String pattern, String name) {
        assertEquals(
                SelectorUtils.match(pattern, name),
                JarSecurityFileSelector.matches(pattern, name),
                () -> pattern + " against " + name);
    }
}
