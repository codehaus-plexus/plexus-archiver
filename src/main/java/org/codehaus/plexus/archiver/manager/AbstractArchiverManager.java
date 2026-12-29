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

package org.codehaus.plexus.archiver.manager;

import java.io.File;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;

import org.codehaus.plexus.archiver.Archiver;
import org.codehaus.plexus.archiver.UnArchiver;
import org.codehaus.plexus.components.io.resources.PlexusIoResourceCollection;

import static java.util.Objects.requireNonNull;

abstract class AbstractArchiverManager implements ArchiverManager {

    private final Map<String, ArchiverFactory> archivers;

    private final Map<String, UnArchiverFactory> unArchivers;

    private final Map<String, PlexusIoResourceCollectionFactory> plexusIoResourceCollections;

    protected AbstractArchiverManager(
            Map<String, ArchiverFactory> archivers,
            Map<String, UnArchiverFactory> unArchivers,
            Map<String, PlexusIoResourceCollectionFactory> plexusIoResourceCollections) {
        this.archivers = Map.copyOf(archivers);
        this.unArchivers = Map.copyOf(unArchivers);
        this.plexusIoResourceCollections = Map.copyOf(plexusIoResourceCollections);
    }

    @Override
    public final Archiver getArchiver(String archiverName) throws NoSuchArchiverException {
        return getArchiverFactory(archiverName).create(configurer -> {});
    }

    @Override
    public final ArchiverFactory getArchiverFactory(String archiverName) throws NoSuchArchiverException {
        requireNonNull(archiverName);
        ArchiverFactory archiver = archivers.get(archiverName);
        if (archiver == null) {
            throw new NoSuchArchiverException(archiverName);
        }
        return archiver;
    }

    @Override
    public final UnArchiver getUnArchiver(String unArchiverName) throws NoSuchArchiverException {
        return getUnArchiverFactory(unArchiverName).create(configurer -> {});
    }

    @Override
    public final UnArchiverFactory getUnArchiverFactory(String unArchiverName) throws NoSuchArchiverException {
        requireNonNull(unArchiverName);
        UnArchiverFactory unArchiver = unArchivers.get(unArchiverName);
        if (unArchiver == null) {
            throw new NoSuchArchiverException(unArchiverName);
        }
        return unArchiver;
    }

    @Override
    public final PlexusIoResourceCollection getResourceCollection(String resourceCollectionName)
            throws NoSuchArchiverException {
        return getResourceCollectionFactory(resourceCollectionName).create(configurer -> {});
    }

    @Override
    public final PlexusIoResourceCollectionFactory getResourceCollectionFactory(String resourceCollectionName)
            throws NoSuchArchiverException {
        requireNonNull(resourceCollectionName);
        PlexusIoResourceCollectionFactory resourceCollection = plexusIoResourceCollections.get(resourceCollectionName);
        if (resourceCollection == null) {
            throw new NoSuchArchiverException(resourceCollectionName);
        }
        return resourceCollection;
    }

    @Override
    public final Archiver getArchiver(File file) throws NoSuchArchiverException {
        return getArchiver(getFileExtension(file));
    }

    @Override
    public final ArchiverFactory getArchiverFactory(File file) throws NoSuchArchiverException {
        return getArchiverFactory(getFileExtension(file));
    }

    @Override
    public Collection<String> getAvailableArchivers() {
        return archivers.keySet();
    }

    @Override
    public final UnArchiver getUnArchiver(File file) throws NoSuchArchiverException {
        return getUnArchiver(getFileExtension(file));
    }

    @Override
    public final UnArchiverFactory getUnArchiverFactory(File file) throws NoSuchArchiverException {
        return getUnArchiverFactory(getFileExtension(file));
    }

    @Override
    public final Collection<String> getAvailableUnArchivers() {
        return unArchivers.keySet();
    }

    @Override
    public final PlexusIoResourceCollection getResourceCollection(File file) throws NoSuchArchiverException {
        return getResourceCollection(getFileExtension(file));
    }

    @Override
    public final PlexusIoResourceCollectionFactory getResourceCollectionFactory(File file)
            throws NoSuchArchiverException {
        return getResourceCollectionFactory(getFileExtension(file));
    }

    @Override
    public final Collection<String> getAvailableResourceCollections() {
        return plexusIoResourceCollections.keySet();
    }

    private static String getFileExtension(File file) {

        String fileName = file.getName().toLowerCase(Locale.ROOT);
        String[] tokens = Arrays.stream(fileName.split("\\."))
                .filter(token -> !token.isEmpty())
                .toArray(String[]::new);

        String archiveExt = "";

        if (tokens.length == 2) {
            archiveExt = tokens[1];
        } else if (tokens.length > 2 && "tar".equals(tokens[tokens.length - 2])) {
            archiveExt = "tar." + tokens[tokens.length - 1];
        } else if (tokens.length > 2) {
            archiveExt = tokens[tokens.length - 1];
        }

        return archiveExt;
    }
}
