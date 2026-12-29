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

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Random;
import java.util.stream.Stream;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Compares {@link CachingOutputStream} with the plexus-utils class it was taken from.
 */
class CachingOutputStreamTest {

    private static final FileTime PAST = FileTime.fromMillis(1_000_000_000_000L);

    private static final int BUFFER = 32 * 1024;

    @TempDir
    private Path tempDir;

    /** Sizes of the previous and the new content, and the position of a changed byte, or -1. */
    static Stream<Arguments> cases() {
        int[] sizes = {0, 1, 100, BUFFER - 1, BUFFER, BUFFER + 1, 3 * BUFFER + 7};
        return Arrays.stream(sizes)
                .boxed()
                .flatMap(before -> Arrays.stream(sizes)
                        .boxed()
                        .flatMap(after -> Stream.of(-1, 0, Math.min(before, after) - 1)
                                .distinct()
                                .filter(changed -> changed < after)
                                .map(changed -> arguments(before, after, changed))));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void sameAsPlexusUtils(int before, int after, int changed) throws IOException {
        byte[] content = new byte[Math.max(before, after)];
        new Random(before * 31L + after).nextBytes(content);
        byte[] previous = Arrays.copyOf(content, before);
        byte[] next = Arrays.copyOf(content, after);
        if (changed >= 0) {
            next[changed] ^= 1;
        }

        // one write, single bytes and uneven chunks take different paths through the buffer
        for (int chunk : new int[] {Integer.MAX_VALUE, 1, 5000, BUFFER, BUFFER + 3}) {
            for (boolean close : new boolean[] {true, false}) {
                Path expected = previousFile("expected", previous);
                Path actual = previousFile("actual", previous);

                OutputStream original = new org.codehaus.plexus.util.io.CachingOutputStream(expected);
                write(original, next, chunk);
                OutputStream copy = new CachingOutputStream(actual);
                write(copy, next, chunk);
                if (close) {
                    original.close();
                    copy.close();
                    original.close();
                    copy.close();
                }

                assertArrayEquals(Files.readAllBytes(expected), Files.readAllBytes(actual));
                assertEquals(
                        Files.getLastModifiedTime(expected).equals(PAST),
                        Files.getLastModifiedTime(actual).equals(PAST));
                if (close) {
                    assertArrayEquals(next, Files.readAllBytes(actual));
                    assertEquals(
                            Arrays.equals(previous, next),
                            Files.getLastModifiedTime(actual).equals(PAST));
                } else {
                    // releases the handles, which Windows needs to delete the directory
                    original.close();
                    copy.close();
                }
            }
        }
    }

    private Path previousFile(String name, byte[] content) throws IOException {
        Path file = Files.write(tempDir.resolve(name), content);
        Files.setLastModifiedTime(file, PAST);
        return file;
    }

    private static void write(OutputStream out, byte[] content, int chunk) throws IOException {
        if (chunk == 1) {
            for (byte b : content) {
                out.write(b);
            }
            return;
        }
        for (int off = 0; off < content.length; off += Math.min(chunk, content.length - off)) {
            out.write(content, off, Math.min(chunk, content.length - off));
        }
    }
}
