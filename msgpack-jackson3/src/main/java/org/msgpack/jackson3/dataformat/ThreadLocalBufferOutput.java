//
// MessagePack for Java
//
//    Licensed under the Apache License, Version 2.0 (the "License");
//    you may not use this file except in compliance with the License.
//    You may obtain a copy of the License at
//
//        http://www.apache.org/licenses/LICENSE-2.0
//
//    Unless required by applicable law or agreed to in writing, software
//    distributed under the License is distributed on an "AS IS" BASIS,
//    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
//    See the License for the specific language governing permissions and
//    limitations under the License.
//
package org.msgpack.jackson3.dataformat;

import org.msgpack.core.buffer.MessageBuffer;
import org.msgpack.core.buffer.MessageBufferOutput;

import java.io.IOException;
import java.io.OutputStream;

/**
 * MessageBufferOutput that reuses a buffer per thread.
 *
 * The buffer is taken out of the thread local while it holds unwritten data, so that other instances working on the
 * same thread at the same time never share it. They allocate their own buffer instead.
 */
class ThreadLocalBufferOutput
        implements MessageBufferOutput
{
    private static final int BUFFER_SIZE = 8192;
    private static final ThreadLocal<MessageBuffer> bufferHolder = new ThreadLocal<>();

    private final OutputStream out;
    private MessageBuffer buffer;

    ThreadLocalBufferOutput(OutputStream out)
    {
        this.out = out;
    }

    @Override
    public MessageBuffer next(int minimumSize)
    {
        if (buffer == null) {
            buffer = bufferHolder.get();
            bufferHolder.set(null);
        }
        if (buffer == null || buffer.size() < minimumSize) {
            buffer = MessageBuffer.allocate(Math.max(minimumSize, BUFFER_SIZE));
        }
        return buffer;
    }

    @Override
    public void writeBuffer(int length)
            throws IOException
    {
        write(buffer.array(), buffer.arrayOffset(), length);
        // The caller no longer uses the buffer. If the write above fails, the caller still has it, so don't share it.
        bufferHolder.set(buffer);
        buffer = null;
    }

    @Override
    public void write(byte[] buffer, int offset, int length)
            throws IOException
    {
        out.write(buffer, offset, length);
    }

    @Override
    public void add(byte[] buffer, int offset, int length)
            throws IOException
    {
        write(buffer, offset, length);
    }

    @Override
    public void close()
            throws IOException
    {
        out.close();
    }

    @Override
    public void flush()
            throws IOException
    {
        out.flush();
    }
}
