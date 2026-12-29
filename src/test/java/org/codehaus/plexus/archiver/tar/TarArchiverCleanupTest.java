/*
 * Copyright 2026 The plexus developers.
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
package org.codehaus.plexus.archiver.tar;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

import org.codehaus.plexus.archiver.ArchivedFileSet;
import org.codehaus.plexus.archiver.util.DefaultArchivedFileSet;
import org.codehaus.plexus.components.io.resources.PlexusIoResource;
import org.codehaus.plexus.components.io.resources.PlexusIoResourceCollection;
import org.codehaus.plexus.components.io.resources.proxy.PlexusIoProxyResourceCollection;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TarArchiverCleanupTest {
    @TempDir
    Path temp;

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void closesIteratorBeforeOwnedCollection(int proxies) throws Exception {
        List<String> closed = new ArrayList<>();
        class Resources extends PlexusIoTarFileResourceCollection {
            @Override
            public void close() {
                closed.add("collection");
            }
        }
        class ResourceIterator implements Iterator<PlexusIoResource>, Closeable {
            @Override
            public boolean hasNext() {
                return false;
            }

            @Override
            public PlexusIoResource next() {
                throw new NoSuchElementException();
            }

            @Override
            public void close() {
                closed.add("iterator");
            }
        }
        TarArchiver archiver = new TarArchiver() {
            @Override
            protected PlexusIoResourceCollection asResourceCollection(ArchivedFileSet fileSet, Charset charset) {
                PlexusIoResourceCollection resources = new Resources() {
                    @Override
                    public Iterator<PlexusIoResource> getResources() {
                        return new ResourceIterator();
                    }
                };
                for (int i = 0; i < proxies; i++) {
                    resources = new PlexusIoProxyResourceCollection(resources) {
                        @Override
                        public Iterator<PlexusIoResource> getResources() throws IOException {
                            return getSrc().getResources();
                        }
                    };
                }
                return resources;
            }
        };
        archiver.setDestFile(temp.resolve("output.tar").toFile());
        archiver.addFile(Files.createFile(temp.resolve("input")).toFile(), "data");
        archiver.addArchivedFileSet(new DefaultArchivedFileSet(temp.toFile()));
        archiver.createArchive();

        assertEquals(Arrays.asList("iterator", "collection"), closed);
    }
}
