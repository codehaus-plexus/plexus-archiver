/*
 * Copyright The Codehaus Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.codehaus.plexus.archiver.util;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Caching OutputStream to avoid overwriting a file with
 * the same content, taken from plexus-utils.
 */
final class CachingOutputStream extends OutputStream {
    private static final int BUFFER_SIZE = 32 * 1024;

    private final FileChannel channel;
    private final ByteBuffer readBuffer;
    private final ByteBuffer writeBuffer;
    private boolean modified;

    CachingOutputStream(File path) throws IOException {
        this(Objects.requireNonNull(path).toPath());
    }

    CachingOutputStream(Path path) throws IOException {
        Objects.requireNonNull(path);
        this.channel =
                FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE);
        this.readBuffer = ByteBuffer.allocate(BUFFER_SIZE);
        this.writeBuffer = ByteBuffer.allocate(BUFFER_SIZE);
    }

    @Override
    public void write(int b) throws IOException {
        if (writeBuffer.remaining() < 1) {
            writeBuffer.flip();
            flushBuffer(writeBuffer);
            writeBuffer.clear();
        }
        writeBuffer.put((byte) b);
    }

    @Override
    public void write(byte[] b) throws IOException {
        write(b, 0, b.length);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        if (writeBuffer.remaining() < len) {
            writeBuffer.flip();
            flushBuffer(writeBuffer);
            writeBuffer.clear();
        }
        int capacity = writeBuffer.capacity();
        while (len >= capacity) {
            flushBuffer(ByteBuffer.wrap(b, off, capacity));
            off += capacity;
            len -= capacity;
        }
        if (len > 0) {
            writeBuffer.put(b, off, len);
        }
    }

    @Override
    public void flush() throws IOException {
        writeBuffer.flip();
        flushBuffer(writeBuffer);
        writeBuffer.clear();
        super.flush();
    }

    private void flushBuffer(ByteBuffer writeBuffer) throws IOException {
        if (modified) {
            channel.write(writeBuffer);
        } else {
            int len = writeBuffer.remaining();
            ByteBuffer readBuffer;
            if (this.readBuffer.capacity() >= len) {
                readBuffer = this.readBuffer;
                readBuffer.clear();
                readBuffer.limit(len);
            } else {
                readBuffer = ByteBuffer.allocate(len);
            }
            while (len > 0) {
                int read = channel.read(readBuffer);
                if (read <= 0) {
                    modified = true;
                    channel.position(channel.position() - readBuffer.position());
                    channel.write(writeBuffer);
                    return;
                }
                len -= read;
            }
            readBuffer.flip();
            if (readBuffer.compareTo(writeBuffer) != 0) {
                modified = true;
                channel.position(channel.position() - readBuffer.remaining());
                channel.write(writeBuffer);
            }
        }
    }

    @Override
    public void close() throws IOException {
        if (channel.isOpen()) {
            flush();
            long position = channel.position();
            if (position != channel.size()) {
                modified = true;
                channel.truncate(position);
            }
            channel.close();
        }
    }
}
