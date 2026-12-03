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
package org.msgpack.core.buffer;

import java.nio.Buffer;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.msgpack.core.Preconditions.checkArgument;
import static org.msgpack.core.Preconditions.checkNotNull;

/**
 * MessageBuffer class is an abstraction of memory with fast methods to serialize and deserialize primitive values
 * to/from the memory. All short/int/float/long/double values are written in big-endian order.
 * <p>
 * Applications can allocate a new buffer using {@link #allocate(int)} method, or wrap an byte array or ByteBuffer
 * using {@link #wrap(byte[], int, int)} methods. {@link #wrap(ByteBuffer)} method supports both direct buffers and
 * array-backed buffers.
 * <p>
 * The memory is accessed through {@link ByteBuffer} (and plain arrays for array-backed buffers), so this class
 * doesn't depend on any JDK-internal API such as sun.misc.Unsafe.
 */
public class MessageBuffer
{
    /**
     * The underlying memory. Its position is always 0, its limit equals to its capacity, and its byte order is
     * big-endian.
     */
    private final ByteBuffer data;

    /**
     * Allocates a new MessageBuffer backed by a byte array.
     *
     * @throws IllegalArgumentException If the capacity is a negative integer
     *
     */
    public static MessageBuffer allocate(int size)
    {
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
        return wrap(new byte[size]);
    }

    /**
     * Wraps a byte array into a MessageBuffer.
     *
     * The new MessageBuffer will be backed by the given byte array. Modifications to the new MessageBuffer will cause the byte array to be modified and vice versa.
     *
     * The new buffer's size will be array.length. hasArray() will return true.
     *
     * @param array the byte array that will gack this MessageBuffer
     * @return a new MessageBuffer that wraps the given byte array
     *
     */
    public static MessageBuffer wrap(byte[] array)
    {
        return newMessageBuffer(array, 0, array.length);
    }

    /**
     * Wraps a byte array into a MessageBuffer.
     *
     * The new MessageBuffer will be backed by the given byte array. Modifications to the new MessageBuffer will cause the byte array to be modified and vice versa.
     *
     * The new buffer's size will be length. hasArray() will return true.
     *
     * @param array the byte array that will gack this MessageBuffer
     * @param offset The offset of the subarray to be used; must be non-negative and no larger than array.length
     * @param length The length of the subarray to be used; must be non-negative and no larger than array.length - offset
     * @return a new MessageBuffer that wraps the given byte array
     *
     */
    public static MessageBuffer wrap(byte[] array, int offset, int length)
    {
        return newMessageBuffer(array, offset, length);
    }

    /**
     * Wraps a ByteBuffer into a MessageBuffer.
     *
     * The new MessageBuffer will be backed by the given byte buffer. Modifications to the new MessageBuffer will cause the byte buffer to be modified and vice versa. However, change of position, limit, or mark of given byte buffer doesn't affect MessageBuffer.
     *
     * The new buffer's size will be bb.remaining(). hasArray() will return the same result with bb.hasArray().
     *
     * @param bb the byte buffer that will gack this MessageBuffer
     * @throws IllegalArgumentException given byte buffer returns false both from hasArray() and isDirect()
     * @return a new MessageBuffer that wraps the given byte array
     *
     */
    public static MessageBuffer wrap(ByteBuffer bb)
    {
        return newMessageBuffer(bb);
    }

    /**
     * Creates a new MessageBuffer instance backed by a java heap array
     *
     * @param arr
     * @return
     */
    private static MessageBuffer newMessageBuffer(byte[] arr, int off, int len)
    {
        checkNotNull(arr);
        return new MessageBuffer(arr, off, len);
    }

    /**
     * Creates a new MessageBuffer instance backed by ByteBuffer
     *
     * @param bb
     * @return
     */
    private static MessageBuffer newMessageBuffer(ByteBuffer bb)
    {
        checkNotNull(bb);
        return new MessageBuffer(bb);
    }

    /**
     * Does nothing. Memory of a direct buffer is released by the garbage collector when the buffer is not
     * referenced anymore.
     *
     * @deprecated There is no way to release the memory explicitly without JDK-internal APIs.
     */
    @Deprecated
    public static void releaseBuffer(MessageBuffer buffer)
    {
    }

    /**
     * Create a MessageBuffer instance from an java heap array
     *
     * @param arr
     * @param offset
     * @param length
     */
    MessageBuffer(byte[] arr, int offset, int length)
    {
        // non-null is already checked at newMessageBuffer
        this.data = ByteBuffer.wrap(arr, offset, length).slice().order(ByteOrder.BIG_ENDIAN);
    }

    /**
     * Create a MessageBuffer instance from a given ByteBuffer instance
     *
     * @param bb
     */
    MessageBuffer(ByteBuffer bb)
    {
        if (!bb.isDirect() && !bb.hasArray()) {
            throw new IllegalArgumentException("Only the array-backed ByteBuffer or DirectBuffer is supported");
        }
        this.data = bb.slice().order(ByteOrder.BIG_ENDIAN);
    }

    /**
     * Gets the size of the buffer.
     *
     * MessageBuffer doesn't have limit unlike ByteBuffer. Instead, you can use {@link #slice(int, int)} to get a
     * part of the buffer.
     *
     * @return number of bytes
     */
    public int size()
    {
        return data.capacity();
    }

    public MessageBuffer slice(int offset, int length)
    {
        // TODO ensure deleting this slice does not collapse this MessageBuffer
        if (offset == 0 && length == size()) {
            return this;
        }
        else {
            checkArgument(offset >= 0 && length >= 0 && offset + length <= size());
            return new MessageBuffer(view(offset, length));
        }
    }

    /**
     * Creates an independent ByteBuffer whose position and limit point to the range [index, index+length) of this
     * memory. This buffer's state is never modified so that it is safe to be shared among threads.
     */
    private ByteBuffer view(int index, int length)
    {
        ByteBuffer view = data.duplicate();
        // Cast to Buffer to keep the binary compatibility with Java 8
        ((Buffer) view).limit(index + length);
        ((Buffer) view).position(index);
        return view;
    }

    /**
     * Creates an independent ByteBuffer whose position points to the index. Its limit is the end of this memory.
     */
    private ByteBuffer viewFrom(int index)
    {
        ByteBuffer view = data.duplicate();
        ((Buffer) view).position(index);
        return view;
    }

    private void checkRange(int index, int length)
    {
        if (index < 0 || length < 0 || index > size() - length) {
            throw new IndexOutOfBoundsException("index: " + index + ", length: " + length + ", size: " + size());
        }
    }

    public byte getByte(int index)
    {
        return data.get(index);
    }

    public boolean getBoolean(int index)
    {
        return data.get(index) != 0;
    }

    public short getShort(int index)
    {
        return data.getShort(index);
    }

    /**
     * Read a big-endian int value at the specified index
     *
     * @param index
     * @return
     */
    public int getInt(int index)
    {
        return data.getInt(index);
    }

    public float getFloat(int index)
    {
        return data.getFloat(index);
    }

    public long getLong(int index)
    {
        return data.getLong(index);
    }

    public double getDouble(int index)
    {
        return data.getDouble(index);
    }

    public void getBytes(int index, byte[] dst, int dstOffset, int length)
    {
        if (data.hasArray()) {
            checkRange(index, length);
            System.arraycopy(data.array(), data.arrayOffset() + index, dst, dstOffset, length);
        }
        else {
            // The bulk get checks the remaining size, so the limit doesn't need to be set
            viewFrom(index).get(dst, dstOffset, length);
        }
    }

    public void getBytes(int index, int len, ByteBuffer dst)
    {
        if (dst.remaining() < len) {
            throw new BufferOverflowException();
        }
        ByteBuffer src = sliceAsByteBuffer(index, len);
        dst.put(src);
    }

    public void putByte(int index, byte v)
    {
        data.put(index, v);
    }

    public void putBoolean(int index, boolean v)
    {
        data.put(index, v ? (byte) 1 : (byte) 0);
    }

    public void putShort(int index, short v)
    {
        data.putShort(index, v);
    }

    /**
     * Write a big-endian integer value to the memory
     *
     * @param index
     * @param v
     */
    public void putInt(int index, int v)
    {
        data.putInt(index, v);
    }

    public void putFloat(int index, float v)
    {
        data.putFloat(index, v);
    }

    public void putLong(int index, long l)
    {
        data.putLong(index, l);
    }

    public void putDouble(int index, double v)
    {
        data.putDouble(index, v);
    }

    public void putBytes(int index, byte[] src, int srcOffset, int length)
    {
        if (data.hasArray()) {
            checkRange(index, length);
            System.arraycopy(src, srcOffset, data.array(), data.arrayOffset() + index, length);
        }
        else {
            // The bulk put checks the remaining size, so the limit doesn't need to be set
            viewFrom(index).put(src, srcOffset, length);
        }
    }

    public void putByteBuffer(int index, ByteBuffer src, int len)
    {
        assert (len <= src.remaining());

        if (src.hasArray()) {
            putBytes(index, src.array(), src.arrayOffset() + src.position(), len);
            ((Buffer) src).position(src.position() + len);
        }
        else {
            int prevSrcLimit = src.limit();
            try {
                ((Buffer) src).limit(src.position() + len);
                view(index, len).put(src);
            }
            finally {
                ((Buffer) src).limit(prevSrcLimit);
            }
        }
    }

    public void putMessageBuffer(int index, MessageBuffer src, int srcOffset, int len)
    {
        putByteBuffer(index, src.sliceAsByteBuffer(srcOffset, len), len);
    }

    /**
     * Create a ByteBuffer view of the range [index, index+length) of this memory
     *
     * @param index
     * @param length
     * @return
     */
    public ByteBuffer sliceAsByteBuffer(int index, int length)
    {
        return view(index, length).slice();
    }

    /**
     * Get a ByteBuffer view of this buffer
     *
     * @return
     */
    public ByteBuffer sliceAsByteBuffer()
    {
        return sliceAsByteBuffer(0, size());
    }

    public boolean hasArray()
    {
        return data.hasArray();
    }

    /**
     * Get a copy of this buffer
     *
     * @return
     */
    public byte[] toByteArray()
    {
        byte[] b = new byte[size()];
        getBytes(0, b, 0, b.length);
        return b;
    }

    public byte[] array()
    {
        return data.hasArray() ? data.array() : null;
    }

    public int arrayOffset()
    {
        return data.arrayOffset();
    }

    /**
     * Copy this buffer contents to another MessageBuffer
     *
     * @param index
     * @param dst
     * @param offset
     * @param length
     */
    public void copyTo(int index, MessageBuffer dst, int offset, int length)
    {
        dst.putMessageBuffer(offset, this, index, length);
    }

    public String toHexString(int offset, int length)
    {
        StringBuilder s = new StringBuilder();
        for (int i = offset; i < length; ++i) {
            if (i != offset) {
                s.append(" ");
            }
            s.append(String.format("%02x", getByte(i)));
        }
        return s.toString();
    }
}
