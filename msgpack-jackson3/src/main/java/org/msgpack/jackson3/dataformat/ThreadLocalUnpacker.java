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

import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.core.buffer.MessageBufferInput;

import java.io.IOException;

/**
 * MessageUnpacker that is reused by parsers on the same thread.
 *
 * It is reused for another source only after all the parsers using it are closed, so that parsers working on the same
 * thread at the same time never read each other's data. They create their own MessageUnpacker instead.
 */
class ThreadLocalUnpacker
{
    private static class Holder
    {
        // The most recently opened one. The next parser reuses it if it's not in use
        private ThreadLocalUnpacker last;
        // The one that was in use when another one was opened. It is kept only to continue to read its source
        private ThreadLocalUnpacker outer;
    }

    private static final ThreadLocal<Holder> threadHolder = ThreadLocal.withInitial(Holder::new);

    private final Holder holder;
    private final MessageUnpacker unpacker;
    private Object source;
    // The number of open parsers. Only the thread of the holder accesses this
    private int users;

    private ThreadLocalUnpacker(Holder holder, MessageBufferInput input)
    {
        this.holder = holder;
        this.unpacker = MessagePack.newDefaultUnpacker(input);
    }

    /**
     * @param continueSource if true and this thread has an unpacker of the same source, continue to read with it, since
     * its buffer can have data loaded ahead from the source
     */
    static ThreadLocalUnpacker acquire(MessageBufferInput input, Object source, boolean continueSource)
            throws IOException
    {
        Holder holder = threadHolder.get();
        ThreadLocalUnpacker last = holder.last;
        if (continueSource && holder.outer != null && holder.outer.source == source) {
            holder.last = holder.outer;
            holder.outer = last;
        }
        else if (!(continueSource && last != null && last.source == source)) {
            if (last == null || last.users > 0) {
                holder.outer = last;
                holder.last = new ThreadLocalUnpacker(holder, input);
            }
            else {
                last.unpacker.reset(input);
            }
            holder.last.source = source;
        }
        holder.last.users++;
        return holder.last;
    }

    MessageUnpacker get()
    {
        return unpacker;
    }

    /**
     * Each parser must call this only once, and must not use the unpacker after that.
     */
    void release(boolean isSourceClosed)
    {
        // If a parser is closed by another thread, this unpacker is never reused for another source
        if (holder != threadHolder.get()) {
            return;
        }
        users--;
        if (isSourceClosed) {
            source = null;
            if (holder.outer == this) {
                holder.outer = null;
            }
        }
        else if (users == 0 && holder.last != this) {
            holder.outer = this;
        }
    }
}
