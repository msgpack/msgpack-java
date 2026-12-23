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

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.module.SimpleModule;
import org.junit.Test;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessagePacker;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Tests for parsers that are used at the same time on a thread
 */
public class MessagePackParserReuseTest
{
    private static byte[] arrays(int[]... arrays)
            throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MessagePacker packer = MessagePack.newDefaultPacker(out)) {
            for (int[] array : arrays) {
                packer.packArrayHeader(array.length);
                for (int value : array) {
                    packer.packInt(value);
                }
            }
        }
        return out.toByteArray();
    }

    private static InputStream stream(int[]... arrays)
            throws IOException
    {
        return new ByteArrayInputStream(arrays(arrays));
    }

    private static void readStart(JsonParser parser, int first)
            throws IOException
    {
        assertEquals(JsonToken.START_ARRAY, parser.nextToken());
        readInt(parser, first);
    }

    private static void readInt(JsonParser parser, int expected)
            throws IOException
    {
        assertEquals(JsonToken.VALUE_NUMBER_INT, parser.nextToken());
        assertEquals(expected, parser.getIntValue());
    }

    private static MessagePackFactory factory(boolean autoClose)
    {
        return new MessagePackFactoryBuilder().configure(StreamReadFeature.AUTO_CLOSE_SOURCE, autoClose).build();
    }

    // Several values are read from the same stream
    private static MessagePackMapper.Builder mapperBuilder(boolean autoClose)
    {
        return MessagePackMapper.builder(factory(autoClose)).disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Test
    public void overlappingParsersReadOnlyTheirOwnInput()
            throws IOException
    {
        for (boolean autoClose : new boolean[] {true, false}) {
            for (boolean useStream : new boolean[] {true, false}) {
                MessagePackFactory factory = factory(autoClose);
                int[] a = {1, 2, 3};
                int[] b = {71, 72, 73};
                int[] c = {81, 82, 83};
                JsonParser parserA = useStream ? factory.createParser(ObjectReadContext.empty(), stream(a)) : factory.createParser(ObjectReadContext.empty(), arrays(a));
                readStart(parserA, 1);
                JsonParser parserB = useStream ? factory.createParser(ObjectReadContext.empty(), stream(b)) : factory.createParser(ObjectReadContext.empty(), arrays(b));
                readStart(parserB, 71);
                readInt(parserA, 2);
                readInt(parserB, 72);
                parserB.close();
                JsonParser parserC = useStream ? factory.createParser(ObjectReadContext.empty(), stream(c)) : factory.createParser(ObjectReadContext.empty(), arrays(c));
                readStart(parserC, 81);
                readInt(parserA, 3);
                assertEquals(JsonToken.END_ARRAY, parserA.nextToken());
                parserA.close();
                readInt(parserC, 82);
                parserC.close();
            }
        }
    }

    @Test
    public void closedParserDoesNotAffectOtherParsers()
            throws IOException
    {
        for (boolean autoClose : new boolean[] {true, false}) {
            MessagePackFactory factory = factory(autoClose);
            JsonParser closed = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {1, 2, 3}));
            readStart(closed, 1);
            closed.close();

            JsonParser parser = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {71, 72, 73}));
            readStart(parser, 71);
            assertNull(closed.nextToken());
            assertNull(closed.currentToken());
            closed.close();
            readInt(parser, 72);

            // Closing a parser twice must not make the resource available while it's in use
            JsonParser another = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {81, 82, 83}));
            readStart(another, 81);
            readInt(parser, 73);
            another.close();
            parser.close();
        }
    }

    public static class Outer
    {
        public int[] before;
        public Inner inner;
        public int[] after;
    }

    public static class Inner
    {
        public int[] values;
    }

    private static ObjectMapper nestedMapper(boolean autoClose)
    {
        ObjectMapper innerMapper = mapperBuilder(autoClose).build();
        SimpleModule module = new SimpleModule();
        // Reads a binary value that has another MessagePack data
        module.addDeserializer(Inner.class, new StdDeserializer<Inner>(Inner.class)
        {
            @Override
            public Inner deserialize(JsonParser p, DeserializationContext ctxt)
            {
                Inner inner = new Inner();
                inner.values = innerMapper.readValue(p.getBinaryValue(), int[].class);
                return inner;
            }
        });
        return mapperBuilder(autoClose).addModule(module).build();
    }

    private static void packOuter(MessagePacker packer, int base)
            throws IOException
    {
        packer.packMapHeader(3);
        packer.packString("before").packArrayHeader(1).packInt(base);
        byte[] inner = arrays(new int[] {base + 1, base + 2});
        packer.packString("inner").packBinaryHeader(inner.length).writePayload(inner);
        packer.packString("after").packArrayHeader(1).packInt(base + 3);
    }

    private static void assertOuter(Outer outer, int base)
    {
        assertArrayEquals(new int[] {base}, outer.before);
        assertArrayEquals(new int[] {base + 1, base + 2}, outer.inner.values);
        assertArrayEquals(new int[] {base + 3}, outer.after);
    }

    @Test
    public void nestedDeserialization()
            throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MessagePacker packer = MessagePack.newDefaultPacker(out)) {
            packOuter(packer, 10);
            packOuter(packer, 20);
        }
        assertOuter(nestedMapper(true).readValue(out.toByteArray(), Outer.class), 10);

        // The next value is read from the data that the parser of the first value has loaded from the stream
        ObjectMapper mapper = nestedMapper(false);
        InputStream in = new ByteArrayInputStream(out.toByteArray());
        assertOuter(mapper.readValue(in, Outer.class), 10);
        assertOuter(mapper.readValue(in, Outer.class), 20);
    }

    @Test
    public void parsersOfTheSameStreamContinueReading()
            throws IOException
    {
        MessagePackFactory factory = factory(false);
        InputStream in = stream(new int[] {1}, new int[] {2}, new int[] {3, 4});
        JsonParser first = factory.createParser(ObjectReadContext.empty(), in);
        readStart(first, 1);
        assertEquals(JsonToken.END_ARRAY, first.nextToken());

        // The first parser is still open
        JsonParser second = factory.createParser(ObjectReadContext.empty(), in);
        readStart(second, 2);
        assertEquals(JsonToken.END_ARRAY, second.nextToken());
        second.close();

        JsonParser other = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {71, 72}));
        readStart(other, 71);
        JsonParser third = factory.createParser(ObjectReadContext.empty(), in);
        readStart(third, 3);
        readInt(other, 72);
        readInt(third, 4);
        third.close();
        other.close();
        first.close();
    }

    @Test
    public void bothStreamsContinueAfterOverlappingParsersAreClosed()
            throws IOException
    {
        for (boolean closeOuterFirst : new boolean[] {true, false}) {
            for (boolean readOuterFirst : new boolean[] {true, false}) {
                ObjectMapper mapper = mapperBuilder(false).build();
                InputStream outerStream = stream(new int[] {1}, new int[] {2}, new int[] {3});
                InputStream innerStream = stream(new int[] {71}, new int[] {72}, new int[] {73});
                JsonParser outer = mapper.tokenStreamFactory().createParser(ObjectReadContext.empty(), outerStream);
                assertArrayEquals(new int[] {1}, mapper.readValue(outer, int[].class));
                JsonParser inner = mapper.tokenStreamFactory().createParser(ObjectReadContext.empty(), innerStream);
                assertArrayEquals(new int[] {71}, mapper.readValue(inner, int[].class));
                (closeOuterFirst ? outer : inner).close();
                (closeOuterFirst ? inner : outer).close();

                for (int i = 2; i <= 3; i++) {
                    if (readOuterFirst) {
                        assertArrayEquals(new int[] {i}, mapper.readValue(outerStream, int[].class));
                    }
                    assertArrayEquals(new int[] {70 + i}, mapper.readValue(innerStream, int[].class));
                    if (!readOuterFirst) {
                        assertArrayEquals(new int[] {i}, mapper.readValue(outerStream, int[].class));
                    }
                }
            }
        }
    }

    @Test
    public void innerStreamContinuesAfterOuterParserIsClosed()
            throws IOException
    {
        // The outer parser closes its source or not
        for (boolean autoClose : new boolean[] {true, false}) {
            ObjectMapper mapper = mapperBuilder(false).build();
            InputStream in = stream(new int[] {71}, new int[] {72});
            JsonParser outer = factory(autoClose).createParser(ObjectReadContext.empty(), stream(new int[] {1}));
            readStart(outer, 1);
            assertEquals(JsonToken.END_ARRAY, outer.nextToken());
            assertArrayEquals(new int[] {71}, mapper.readValue(in, int[].class));
            outer.close();
            assertArrayEquals(new int[] {72}, mapper.readValue(in, int[].class));
        }
    }

    @Test
    public void parserClosedByAnotherThread()
            throws Exception
    {
        MessagePackFactory factory = factory(true);
        JsonParser moved = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {1, 2}));
        readStart(moved, 1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            JsonParser other = executor.submit(() -> {
                readInt(moved, 2);
                moved.close();
                JsonParser parser = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {71, 72}));
                readStart(parser, 71);
                return parser;
            }).get();
            JsonParser parser = factory.createParser(ObjectReadContext.empty(), arrays(new int[] {81, 82}));
            readStart(parser, 81);
            readInt(other, 72);
            readInt(parser, 82);
            parser.close();
            other.close();
        }
        finally {
            executor.shutdown();
        }
    }
}
