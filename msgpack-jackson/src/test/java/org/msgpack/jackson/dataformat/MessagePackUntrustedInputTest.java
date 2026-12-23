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

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.exc.InputCoercionException;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Valid MessagePack data that Jackson can't represent, or that exceeds its limits, must be rejected with documented
 * exceptions instead of being read as something else.
 */
public class MessagePackUntrustedInputTest
{
    private static final BigInteger UINT64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

    private final ObjectMapper objectMapper = new ObjectMapper(new MessagePackFactory());

    public static class IntPojo
    {
        public int v;
    }

    public static class LongPojo
    {
        public long v;
    }

    public static class ShortPojo
    {
        public short v;
    }

    public static class StringPojo
    {
        public String v;
    }

    private interface Packing
    {
        void pack(MessageBufferPacker packer) throws IOException;
    }

    private static byte[] pack(Packing packing) throws IOException
    {
        try (MessageBufferPacker packer = MessagePack.newDefaultBufferPacker()) {
            packing.pack(packer);
            return packer.toByteArray();
        }
    }

    private static byte[] packField(Packing value) throws IOException
    {
        return pack(p -> {
            p.packMapHeader(1).packString("v");
            value.pack(p);
        });
    }

    private static byte[] bytes(int... values)
    {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return bytes;
    }

    private static JsonParser parserAt(byte[] data) throws IOException
    {
        JsonParser parser = new MessagePackFactory().createParser(data);
        parser.nextToken();
        return parser;
    }

    private static ObjectMapper mapperWith(StreamReadConstraints constraints)
    {
        MessagePackFactory factory = new MessagePackFactory();
        factory.setStreamReadConstraints(constraints);
        return new ObjectMapper(factory);
    }

    private static String repeat(String s, int count)
    {
        return String.join("", Collections.nCopies(count, s));
    }

    private static void assertCoercionFails(Executable executable)
    {
        Throwable e = assertThrows(IOException.class, executable);
        if (e instanceof JsonMappingException) {
            e = e.getCause();
        }
        assertEquals(InputCoercionException.class, e.getClass());
    }

    // Nesting depth

    private static byte[] nested(int depth, boolean map)
    {
        // {1: {1: ... nil}} or [[... nil]]
        int unit = map ? 2 : 1;
        byte[] data = new byte[depth * unit + 1];
        Arrays.fill(data, (byte) 0x01);
        for (int i = 0; i < depth; i++) {
            data[i * unit] = (byte) (map ? 0x81 : 0x91);
        }
        data[data.length - 1] = (byte) 0xc0;
        return data;
    }

    private static void readAll(ObjectMapper mapper, byte[] data) throws IOException
    {
        try (JsonParser parser = mapper.getFactory().createParser(data)) {
            int depth = 0;
            do {
                JsonToken token = parser.nextToken();
                depth += token.isStructStart() ? 1 : token.isStructEnd() ? -1 : 0;
            }
            while (depth > 0);
        }
    }

    @Test
    public void nestingDepthIsLimited() throws IOException
    {
        int limit = StreamReadConstraints.defaults().getMaxNestingDepth();
        for (boolean map : new boolean[] {false, true}) {
            readAll(objectMapper, nested(limit, map));
            assertThrows(StreamConstraintsException.class, () -> readAll(objectMapper, nested(limit + 1, map)));
            assertThrows(StreamConstraintsException.class, () -> objectMapper.readTree(nested(limit + 1, map)));

            ObjectMapper deeper = mapperWith(StreamReadConstraints.builder().maxNestingDepth(limit + 1).build());
            readAll(deeper, nested(limit + 1, map));
        }
    }

    // Numbers

    @Test
    public void outOfRangeIntegersAreRejected() throws IOException
    {
        byte[] uint64Max = packField(p -> p.packBigInteger(UINT64_MAX));
        // 2^32 + 5, whose lower bits are a valid int and short
        byte[] uint64 = bytes(0x81, 0xa1, 'v', 0xcf, 0, 0, 0, 1, 0, 0, 0, 5);
        byte[] int64 = packField(p -> p.packLong(Integer.MIN_VALUE - 1L));
        for (byte[] data : new byte[][] {uint64Max, uint64, int64}) {
            assertCoercionFails(() -> objectMapper.readValue(data, IntPojo.class));
            assertCoercionFails(() -> objectMapper.readValue(data, ShortPojo.class));
        }
        assertCoercionFails(() -> objectMapper.readValue(uint64Max, LongPojo.class));
        assertEquals(4294967301L, objectMapper.readValue(uint64, LongPojo.class).v);
        assertEquals(UINT64_MAX, parserAt(pack(p -> p.packBigInteger(UINT64_MAX))).getBigIntegerValue());
    }

    @Test
    public void integersAtTheBoundariesAreRead() throws IOException
    {
        for (int v : new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertEquals(v, objectMapper.readValue(packField(p -> p.packInt(v)), IntPojo.class).v);
            assertEquals(v, parserAt(pack(p -> p.packDouble(v))).getIntValue());
        }
        for (long v : new long[] {Long.MIN_VALUE, Long.MAX_VALUE}) {
            assertEquals(v, objectMapper.readValue(packField(p -> p.packLong(v)), LongPojo.class).v);
        }
        assertEquals(Long.MIN_VALUE, parserAt(pack(p -> p.packDouble(Long.MIN_VALUE))).getLongValue());
        assertEquals(1, parserAt(pack(p -> p.packDouble(1.9))).getIntValue());
    }

    @Test
    public void outOfRangeDoublesAreRejected() throws IOException
    {
        JsonParser parser = parserAt(pack(p -> p.packDouble(1e300)));
        assertCoercionFails(parser::getIntValue);
        assertCoercionFails(parser::getLongValue);
        assertEquals(new BigDecimal(1e300).toBigInteger(), parser.getBigIntegerValue());
        assertEquals(BigInteger.ONE.shiftLeft(62), parserAt(pack(p -> p.packDouble(0x1p62))).getBigIntegerValue());

        // 2^63
        assertCoercionFails(parserAt(pack(p -> p.packDouble(0x1p63)))::getLongValue);
    }

    @Test
    public void nonFiniteNumbersAreRejected() throws IOException
    {
        for (double v : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            for (byte[] data : new byte[][] {pack(p -> p.packDouble(v)), pack(p -> p.packFloat((float) v))}) {
                JsonParser parser = parserAt(data);
                assertCoercionFails(parser::getDecimalValue);
                assertCoercionFails(parser::getBigIntegerValue);
                assertCoercionFails(parser::getIntValue);
                assertCoercionFails(parser::getLongValue);
                assertEquals(v, parser.getDoubleValue());
                assertEquals((float) v, parser.getFloatValue());

                assertCoercionFails(() -> objectMapper.readValue(data, BigDecimal.class));
                assertCoercionFails(() -> objectMapper.readValue(data, BigInteger.class));
            }
        }
    }

    // Token state

    @Test
    public void textIsTakenFromTheCurrentToken() throws IOException
    {
        // {"a": true, "b": nil, "c": []}
        JsonParser parser = new MessagePackFactory().createParser(pack(p -> p.packMapHeader(3)
                .packString("a").packBoolean(true).packString("b").packNil().packString("c").packArrayHeader(0)));
        assertNull(parser.getText());
        assertNull(parser.getTextCharacters());
        assertEquals(0, parser.getTextLength());
        for (String text : new String[] {"{", "a", "true", "b", "null", "c", "[", "]", "}"}) {
            parser.nextToken();
            assertEquals(text, parser.getText());
            assertArrayEquals(text.toCharArray(), parser.getTextCharacters());
        }
    }

    @Test
    public void booleanIsNotReadAsThePreviousText() throws IOException
    {
        assertEquals("true", objectMapper.readValue(packField(p -> p.packBoolean(true)), StringPojo.class).v);
        assertEquals("false", objectMapper.readValue(bytes(0xc2), String.class));
    }

    @Test
    public void accessorsRejectOtherTokens() throws IOException
    {
        for (byte[] data : new byte[][] {bytes(0xa1, '1'), bytes(0xc0), bytes(0xc3), bytes(0x90), bytes(0x80)}) {
            JsonParser parser = parserAt(data);
            assertThrows(JsonParseException.class, parser::getNumberValue);
            assertThrows(JsonParseException.class, parser::getNumberType);
            assertThrows(JsonParseException.class, parser::getIntValue);
            assertThrows(JsonParseException.class, parser::getLongValue);
            assertThrows(JsonParseException.class, parser::getBigIntegerValue);
            assertThrows(JsonParseException.class, parser::getFloatValue);
            assertThrows(JsonParseException.class, parser::getDoubleValue);
            assertThrows(JsonParseException.class, parser::getDecimalValue);
            assertNull(parser.getEmbeddedObject());
        }
        for (byte[] data : new byte[][] {bytes(0x01), bytes(0xc0), bytes(0xc3), bytes(0x90)}) {
            assertThrows(JsonParseException.class, parserAt(data)::getBinaryValue);
        }
    }

    // Map keys

    @Test
    public void booleanAndNilKeysAreFieldNames() throws IOException
    {
        Object[][] cases = {{0xc3, "true"}, {0xc2, "false"}, {0xc0, "null"}};
        for (Object[] c : cases) {
            String name = (String) c[1];
            // {key: 1, key: 2}
            MessagePackParser parser = (MessagePackParser) new MessagePackFactory()
                    .createParser(bytes(0x82, (int) c[0], 1, (int) c[0], 2));
            assertEquals(JsonToken.START_OBJECT, parser.nextToken());
            for (int value = 1; value <= 2; value++) {
                assertEquals(JsonToken.FIELD_NAME, parser.nextToken());
                assertEquals(name, parser.getText());
                assertEquals(name, parser.currentName());
                assertEquals(name.length(), parser.getTextLength());
                assertFalse(parser.isCurrentFieldId());
                assertEquals(JsonToken.VALUE_NUMBER_INT, parser.nextToken());
                assertEquals(value, parser.getIntValue());
            }
            assertEquals(JsonToken.END_OBJECT, parser.nextToken());

            assertEquals(Collections.singletonMap(name, 1),
                    objectMapper.readValue(bytes(0x81, (int) c[0], 1), Map.class));
        }
    }

    @Test
    public void integerKeysKeepNumericAccess() throws IOException
    {
        MessagePackParser parser = (MessagePackParser) parserAt(bytes(0x81, 5, 0xc0));
        parser.nextToken();
        assertTrue(parser.isCurrentFieldId());
        assertEquals("5", parser.getText());
        assertEquals(5, parser.getIntValue());
    }

    @Test
    public void containerKeysAreRejected()
    {
        byte[][] inputs = {
                // {[nil]: nil}, {[]: 1}, {{nil: nil}: 1}, {"a": 1, []: 2}
                bytes(0x81, 0x91, 0xc0, 0xc0),
                bytes(0x81, 0x90, 1),
                bytes(0x81, 0x81, 0xc0, 0xc0, 1),
                bytes(0x82, 0xa1, 'a', 1, 0x90, 2),
        };
        for (byte[] data : inputs) {
            assertThrows(JsonParseException.class, () -> readAll(objectMapper, data));
            assertThrows(JsonParseException.class, () -> objectMapper.readTree(data));
        }
    }

    // Text length

    @Test
    public void stringLengthIsLimited() throws IOException
    {
        // Both below and above the size of the internal buffer for short strings
        for (int limit : new int[] {10, 100}) {
            ObjectMapper mapper = mapperWith(StreamReadConstraints.builder().maxStringLength(limit).build());
            // The limit is the number of chars, not bytes
            for (String unit : new String[] {"a", "\u00e9", "\u3042"}) {
                String longest = repeat(unit, limit);
                assertEquals(longest, mapper.readValue(pack(p -> p.packString(longest)), String.class));
                for (int excess : new int[] {1, limit * 4}) {
                    byte[] tooLong = pack(p -> p.packString(longest + repeat(unit, excess)));
                    assertThrows(StreamConstraintsException.class, () -> mapper.readValue(tooLong, String.class));
                }
            }
        }
    }

    @Test
    public void tooLongStringIsRejectedBeforeReadingIt()
    {
        // str32 that declares 2^31 - 1 bytes without having them
        assertThrows(StreamConstraintsException.class,
                () -> parserAt(bytes(0xdb, 0x7f, 0xff, 0xff, 0xff)));
        assertThrows(StreamConstraintsException.class,
                () -> readAll(objectMapper, bytes(0x81, 0xc6, 0x7f, 0xff, 0xff, 0xff)));
    }

    @Test
    public void fieldNameLengthIsLimited() throws IOException
    {
        ObjectMapper mapper = mapperWith(StreamReadConstraints.builder().maxNameLength(100).build());
        for (int length : new int[] {100, 101}) {
            byte[] name = new byte[length];
            Arrays.fill(name, (byte) 'a');
            byte[] stringKey = pack(p -> p.packMapHeader(1).packRawStringHeader(length).writePayload(name).packInt(1));
            byte[] binaryKey = pack(p -> p.packMapHeader(1).packBinaryHeader(length).writePayload(name).packInt(1));
            for (byte[] data : new byte[][] {stringKey, binaryKey}) {
                if (length <= 100) {
                    assertEquals(1, mapper.readTree(data).size());
                }
                else {
                    assertThrows(StreamConstraintsException.class, () -> mapper.readTree(data));
                }
            }
        }
        // Values aren't affected by the limit of names
        assertEquals(200, mapper.readValue(pack(p -> p.packString(repeat("a", 200))), String.class).length());
    }
}
