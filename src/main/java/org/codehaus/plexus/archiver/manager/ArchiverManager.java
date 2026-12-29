/*
 * Copyright  2001,2004 The Apache Software Foundation
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */
package org.codehaus.plexus.archiver.manager;

import java.io.File;
import java.util.Collection;

import org.codehaus.plexus.archiver.Archiver;
import org.codehaus.plexus.archiver.UnArchiver;
import org.codehaus.plexus.components.io.resources.PlexusIoResourceCollection;

/**
 * @author dantran
 */
public interface ArchiverManager {
    Archiver getArchiver(String archiverName) throws NoSuchArchiverException;

    Archiver getArchiver(File file) throws NoSuchArchiverException;

    Collection<String> getAvailableArchivers();

    UnArchiver getUnArchiver(String unArchiverName) throws NoSuchArchiverException;

    UnArchiver getUnArchiver(File file) throws NoSuchArchiverException;

    Collection<String> getAvailableUnArchivers();

    PlexusIoResourceCollection getResourceCollection(File file) throws NoSuchArchiverException;

    PlexusIoResourceCollection getResourceCollection(String unArchiverName) throws NoSuchArchiverException;

    Collection<String> getAvailableResourceCollections();
}
