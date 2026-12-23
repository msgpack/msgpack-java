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
package org.msgpack.jackson.dataformat;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class MessagePackGeneratorOutputTest
{
    private final MessagePackFactory factory = new MessagePackFactory();
    private final ObjectMapper objectMapper = new ObjectMapper(factory);

    private static void writeArray(JsonGenerator generator, int value) throws IOException
    {
        generator.writeStartArray();
        generator.writeNumber(value);
        generator.writeEndArray();
    }

    private static byte[] array(int value)
    {
        return new byte[] {(byte) 0x91, (byte) value};
    }

    @Test
    public void overlappingGeneratorsKeepTheirOwnOutput() throws IOException
    {
        ByteArrayOutputStream outA = new ByteArrayOutputStream();
        ByteArrayOutputStream outB = new ByteArrayOutputStream();
        JsonGenerator a = factory.createGenerator(outA);
        writeArray(a, 1);
        JsonGenerator b = factory.createGenerator(outB);
        writeArray(b, 2);
        b.close();
        a.close();

        assertArrayEquals(array(1), outA.toByteArray());
        assertArrayEquals(array(2), outB.toByteArray());
    }

    @Test
    public void generatorClosedByAnotherThreadKeepsItsOwnOutput() throws Exception
    {
        ByteArrayOutputStream outA = new ByteArrayOutputStream();
        ByteArrayOutputStream outB = new ByteArrayOutputStream();
        JsonGenerator a = factory.createGenerator(outA);
        writeArray(a, 1);
        JsonGenerator b = factory.createGenerator(outB);
        writeArray(b, 2);
        Thread thread = new Thread(() -> {
            try {
                a.close();
            }
            catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        thread.start();
        thread.join();
        b.close();

        assertArrayEquals(array(1), outA.toByteArray());
        assertArrayEquals(array(2), outB.toByteArray());
    }

    /**
     * Serializes another value to a different stream each time it receives data.
     */
    private class SerializingOutputStream
            extends OutputStream
    {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        @Override
        public void write(int b) throws IOException
        {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException
        {
            assertArrayEquals(array(9), objectMapper.writeValueAsBytes(new int[] {9}));
            out.write(b, off, len);
        }
    }

    @Test
    public void serializationInsideAnotherWriteKeepsBothOutputs() throws IOException
    {
        // Larger than the buffer so that it's written in several parts
        int[] values = new int[10000];
        Arrays.setAll(values, i -> i);
        SerializingOutputStream out = new SerializingOutputStream();
        objectMapper.writeValue(out, values);
        assertArrayEquals(values, objectMapper.readValue(out.out.toByteArray(), int[].class));
    }

    @Test
    public void failedWriteDoesNotAffectOtherOutput() throws IOException
    {
        OutputStream broken = new OutputStream()
        {
            @Override
            public void write(int b) throws IOException
            {
                throw new IOException("broken");
            }
        };
        JsonGenerator failing = factory.createGenerator(broken);
        writeArray(failing, 1);
        assertThrows(IOException.class, failing::flush);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        JsonGenerator generator = factory.createGenerator(out);
        writeArray(generator, 2);
        assertThrows(IOException.class, failing::close);
        generator.close();
        assertArrayEquals(array(2), out.toByteArray());

        // A value that fails after a part of the array was packed
        assertThrows(IllegalArgumentException.class,
                () -> objectMapper.writeValueAsBytes(Arrays.asList(1, new BigDecimal("0.12345678901234567890"))));
        assertArrayEquals(array(3), objectMapper.writeValueAsBytes(new int[] {3}));
    }

    @Test
    public void bufferIsReusedOnlyAfterItIsWritten() throws IOException
    {
        ThreadLocalBufferOutput first = new ThreadLocalBufferOutput(new ByteArrayOutputStream());
        ThreadLocalBufferOutput second = new ThreadLocalBufferOutput(new ByteArrayOutputStream());

        Object buffer = first.next(1);
        assertFalse(buffer == second.next(1));
        second.writeBuffer(0);
        first.writeBuffer(0);
        assertTrue(buffer == second.next(1));
        second.writeBuffer(0);
        assertTrue(buffer == first.next(1));
    }

    @Test
    public void tooLargeOrTooPreciseBigDecimalIsRejected()
    {
        BigDecimal[] values = {
                new BigDecimal(BigInteger.TEN.pow(400)).add(new BigDecimal("0.5")),
                new BigDecimal(BigInteger.TEN.pow(400)).negate().subtract(new BigDecimal("0.5")),
                new BigDecimal("1E+401"),
                // These must be rejected without calculating all the digits
                new BigDecimal("1E+2000000000"),
                new BigDecimal("1E-2000000000"),
                // An integer that has too many digits for double
                new BigDecimal("18446744073709551617"),
        };
        for (BigDecimal value : values) {
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                JsonGenerator generator = factory.createGenerator(new ByteArrayOutputStream());
                IllegalArgumentException e =
                        assertThrows(IllegalArgumentException.class, () -> generator.writeNumber(value));
                assertEquals(IllegalArgumentException.class, e.getClass());
            });
        }
    }

    @Test
    public void bigDecimalIsPackedAsIntegerIfPossible() throws IOException
    {
        for (String s : new String[] {
                "0", "0E+2000000000", "1.00", "1E+3", "-9223372036854775808", "9223372036854775807", "18446744073709551615"}) {
            BigDecimal value = new BigDecimal(s);
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(objectMapper.writeValueAsBytes(value))) {
                assertEquals(0, value.compareTo(new BigDecimal(unpacker.unpackBigInteger())), s);
            }
        }
        for (double d : new double[] {1e300, -1e300, 1e19 * 4, 0.5, Double.MAX_VALUE, Double.MIN_VALUE}) {
            byte[] bytes = objectMapper.writeValueAsBytes(BigDecimal.valueOf(d));
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes)) {
                assertEquals(d, unpacker.unpackDouble());
            }
        }
    }

    private interface Writing
    {
        void write(JsonGenerator generator) throws IOException;
    }

    private byte[] write(Writing writing) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (JsonGenerator generator = factory.createGenerator(out)) {
            generator.writeStartArray();
            writing.write(generator);
            generator.writeEndArray();
        }
        return out.toByteArray();
    }

    @Test
    public void onlyTheGivenRangeIsWritten() throws IOException
    {
        // Both ASCII and multibyte text
        for (String text : new String[] {"cde", "c\u3042e"}) {
            byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
            byte[] data = ("ab" + text + "fg").getBytes(StandardCharsets.UTF_8);
            String chars = "ab" + text + "fg";

            byte[] expected = write(g -> g.writeString(text));
            assertArrayEquals(expected, write(g -> g.writeUTF8String(data, 2, utf8.length)));
            assertArrayEquals(expected, write(g -> g.writeRawUTF8String(data, 2, utf8.length)));
            assertArrayEquals(expected, write(g -> g.writeString(chars.toCharArray(), 2, 3)));
            assertArrayEquals(expected, write(g -> g.writeRaw(chars.toCharArray(), 2, 3)));
            assertArrayEquals(expected, write(g -> g.writeRaw(chars, 2, 3)));

            assertArrayEquals(write(g -> g.writeBinary(utf8)), write(g -> g.writeBinary(data, 2, utf8.length)));
        }
    }

    @Test
    public void byteBufferIsWrittenFromItsPosition() throws IOException
    {
        ByteBuffer buffer = ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5});
        buffer.position(2).limit(4);
        byte[] expected = objectMapper.writeValueAsBytes(new byte[] {3, 4});
        assertArrayEquals(expected, objectMapper.writeValueAsBytes(buffer));
        assertArrayEquals(expected, objectMapper.writeValueAsBytes(buffer.slice()));
    }
}
