/*
 * Copyright The Plexus developers.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.codehaus.plexus.archiver.zip;

import java.io.File;
import java.nio.file.Files;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OffloadingOutputStreamTest {

    @Test
    void temporaryFileShouldBeCreated() throws Exception {
        File streamFile = null;
        try (OffloadingOutputStream stream = new OffloadingOutputStream(100, "test", "test")) {
            stream.write(new byte[256]);
            stream.close();
            streamFile = stream.getFile();
            assertThat(streamFile).isFile().hasSize(256);
        } finally {
            if (streamFile != null) {
                Files.delete(streamFile.toPath());
            }
        }
    }

    @Test
    void contentLargerThanTheInitialBufferStaysInMemoryBelowTheThreshold() throws Exception {
        byte[] content = new byte[50_000];
        new Random(1).nextBytes(content);

        try (OffloadingOutputStream stream = new OffloadingOutputStream(100_000, "test", "test")) {
            stream.write(content);
            stream.close();

            assertThat(stream.getFile()).isNull();
            assertThat(stream.getInputStream()).hasBinaryContent(content);
        }
    }
}
