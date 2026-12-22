package org.msgpack.core

import org.msgpack.core.MessagePack.UnpackerConfig
import org.msgpack.core.buffer.{ArrayBufferOutput, MessageBuffer, MessageBufferInput}
import org.msgpack.value.{Value, Variable}
import wvlet.airspec.AirSpec

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
  * Tests for malformed or malicious input whose headers don't match the actual data
  */
class UntrustedInputTest extends AirSpec:

  private def bytes(b: Int*): Array[Byte] = b.map(_.toByte).toArray

  private def header32(code: Int, size: Int, rest: Int*): Array[Byte] = ByteBuffer
    .allocate(5 + rest.size)
    .put(code.toByte)
    .putInt(size)
    .put(bytes(rest*))
    .array()

  private val unpackMethods: Seq[(String, MessageUnpacker => Value)] = Seq(
    "unpackValue()"         -> (_.unpackValue()),
    "unpackValue(Variable)" -> (_.unpackValue(new Variable()))
  )

  /** Provides the data split into the given chunks */
  private def chunkedInput(chunks: Seq[Array[Byte]]): MessageBufferInput =
    new MessageBufferInput:
      private val it                     = chunks.iterator
      override def next(): MessageBuffer =
        if it.hasNext then
          MessageBuffer.wrap(it.next())
        else
          null
      override def close(): Unit = ()

  /** Allocated bytes of the current thread while running the body */
  private def allocatedBytes(body: => Unit): Long =
    val bean = java
      .lang
      .management
      .ManagementFactory
      .getThreadMXBean
      .asInstanceOf[com.sun.management.ThreadMXBean]
    val id     = Thread.currentThread().getId
    val before = bean.getThreadAllocatedBytes(id)
    body
    bean.getThreadAllocatedBytes(id) - before

  private val smallAllocation = 4L * 1024 * 1024

  for (name, unpack) <- unpackMethods do
    test(s"${name} doesn't trust the declared container size") {
      // Each level declares 65535 elements
      val nestedHeaders = Array.fill(511)(bytes(0xdc, 0xff, 0xff)).flatten
      for data <- Seq(
          header32(0xdd, 100000000),
          header32(0xdf, 100000000),
          header32(0xdd, Int.MaxValue),
          nestedHeaders
        )
      do
        val allocated = allocatedBytes {
          intercept[MessageInsufficientBufferException] {
            unpack(MessagePack.newDefaultUnpacker(data))
          }
        }
        (allocated < 1024 * 1024) shouldBe true
    }

    test(s"${name} rejects a map whose key-value count overflows int") {
      for size <- Seq(0x40000000, Int.MaxValue) do
        val e = intercept[MessageSizeException] {
          unpack(MessagePack.newDefaultUnpacker(header32(0xdf, size)))
        }
        e.getSize shouldBe size.toLong
    }

    test(s"${name} reads containers larger than the initial capacity") {
      for size <- Seq(0, 1, 7, 8, 9, 15, 16, 17, 32, 33, 5000) do
        val packer = MessagePack.newDefaultBufferPacker()
        packer.packArrayHeader(size)
        (0 until size).foreach(i => packer.packInt(i))
        packer.packMapHeader(size)
        (0 until size).foreach(i => packer.packInt(i).packInt(-i))
        val unpacker = MessagePack.newDefaultUnpacker(packer.toByteArray)

        val array = unpack(unpacker).asArrayValue()
        array.size() shouldBe size
        (0 until size).forall(i => array.get(i).asIntegerValue().toInt == i) shouldBe true
        val kvs = unpack(unpacker).asMapValue().getKeyValueArray
        kvs.length shouldBe size * 2
        (0 until size).forall { i =>
          kvs(i * 2).asIntegerValue().toInt == i && kvs(i * 2 + 1).asIntegerValue().toInt == -i
        } shouldBe true
        unpacker.hasNext shouldBe false
    }

    test(s"${name} limits the nesting depth") {
      def nestedArray(depth: Int): Array[Byte] = Array.fill(depth - 1)(0x91.toByte) :+ 0x90.toByte
      def nestedMap(depth: Int): Array[Byte]   =
        Array.fill(depth - 1)(bytes(0x81, 0x01)).flatten :+ 0x80.toByte

      for nested <- Seq(nestedArray, nestedMap) do
        unpack(MessagePack.newDefaultUnpacker(nested(512)))
        for depth <- Seq(513, 100000) do
          intercept[MessageSizeException] {
            unpack(MessagePack.newDefaultUnpacker(nested(depth)))
          }
        val config = new UnpackerConfig().withMaxNestingDepth(3)
        unpack(config.newUnpacker(nested(3)))
        intercept[MessageSizeException] {
          unpack(config.newUnpacker(nested(4)))
        }
        unpack(new UnpackerConfig().withMaxNestingDepth(513).newUnpacker(nested(513)))
    }

    test(s"${name} rejects out-of-range timestamps") {
      // The last one overflows long inside Instant.ofEpochSecond
      for (nsec, sec) <- Seq((0, Long.MaxValue), (0, Long.MinValue), (-1, Long.MaxValue)) do
        val data = ByteBuffer
          .allocate(15)
          .put(bytes(0xc7, 12, 0xff))
          .putInt(nsec)
          .putLong(sec)
          .array()
        intercept[MessageFormatException] {
          unpack(MessagePack.newDefaultUnpacker(data))
        }
    }

  end for

  test("the nesting depth is restored after a failure") {
    val unpacker = new UnpackerConfig().withMaxNestingDepth(1).newUnpacker(bytes(0x91, 0xc1))
    intercept[MessageFormatException] {
      unpacker.unpackValue()
    }
    unpacker.reset(chunkedInput(Seq(bytes(0x91, 0x01))))
    unpacker.unpackValue().asArrayValue().size() shouldBe 1
  }

  test("skipValue doesn't stop early at a huge container") {
    for data <- Seq(
        header32(0xdf, Int.MaxValue, 0x2a),
        header32(0xdf, 0x40000000, 0x2a),
        // an array containing an array
        header32(0xdd, Int.MaxValue) ++ header32(0xdd, Int.MaxValue, 0x2a)
      )
    do
      intercept[MessageInsufficientBufferException] {
        MessagePack.newDefaultUnpacker(data).skipValue()
      }
  }

  test("payload allocation is bounded by the actual input size") {
    val size                                        = 64 * 1024 * 1024
    val readers: Seq[(MessageUnpacker, Int) => Any] = Seq(
      _.readPayload(_),
      _.readPayloadAsReference(_)
    )
    for read <- readers do
      val allocated = allocatedBytes {
        val unpacker = MessagePack.newDefaultUnpacker(
          new ByteArrayInputStream(header32(0xc6, size, 0x41))
        )
        val len = unpacker.unpackBinaryHeader()
        intercept[MessageInsufficientBufferException] {
          read(unpacker, len)
        }
      }
      (allocated < smallAllocation) shouldBe true

      intercept[MessageSizeException] {
        val unpacker = MessagePack.newDefaultUnpacker(
          new ByteArrayInputStream(header32(0xc6, 1 << 30))
        )
        read(unpacker, unpacker.unpackBinaryHeader())
      }
  }

  test("large payloads are read correctly from a stream") {
    for size <- Seq(65535, 65536, 65537, 131072, 131073, 1000000) do
      val data     = Array.tabulate[Byte](size)(i => (i * 31).toByte)
      def unpacker = MessagePack.newDefaultUnpacker(new ByteArrayInputStream(data :+ 0x2a.toByte))
      val u1       = unpacker
      java.util.Arrays.equals(u1.readPayload(size), data) shouldBe true
      u1.unpackInt() shouldBe 42
      u1.getTotalReadBytes shouldBe size + 1L
      val u2 = unpacker
      java.util.Arrays.equals(u2.readPayloadAsReference(size).toByteArray, data) shouldBe true
      u2.unpackInt() shouldBe 42
  }

  test("unpackString gives the same result regardless of buffer boundaries") {
    val strings = Seq(
      bytes(0xe3, 0x81),                         // truncated 3-byte character
      bytes(0x61, 0xf0, 0x9f, 0x98),             // truncated 4-byte character
      bytes(0xc3),                               // truncated 2-byte character
      bytes(0xe3, 0x61, 0xe3, 0x81, 0x82),       // invalid sequence followed by valid characters
      bytes(0xe3, 0xe3, 0x81),                   // consecutive incomplete sequences
      bytes(0xf0, 0x9f, 0x61, 0x62, 0x80, 0xff), // invalid sequences
      "aé\u3042\ud83d\ude00z".getBytes("UTF-8")
    )
    for action <- Seq(CodingErrorAction.REPLACE, CodingErrorAction.IGNORE, CodingErrorAction.REPORT)
    do
      val config = new UnpackerConfig().withActionOnMalformedString(action)
      def read(chunks: Seq[Array[Byte]]): Option[String] =
        val unpacker = config.newUnpacker(chunkedInput(chunks))
        try
          val s = unpacker.unpackString()
          // The following map must be intact
          unpacker.unpackValue().toString shouldBe "{\"a\":1}"
          unpacker.hasNext shouldBe false
          Some(s)
        catch
          case e: MessageStringCodingException =>
            None

      for str <- strings do
        val data     = bytes(0xa0 | str.length) ++ str ++ bytes(0x81, 0xa1, 0x61, 0x01)
        val expected = read(Seq(data))
        for
          i <- 0 to data.length
          j <- i to data.length
        do
          read(Seq(data.slice(0, i), data.slice(i, j), data.drop(j))) shouldBe expected
        read(data.toSeq.map(b => Array(b))) shouldBe expected
  }

  test("copying payloads checks array bounds") {
    val data = Array.fill[Byte](200)(0x7a)

    for (off, len) <- Seq((0, 200), (8, 9), (-1, 4), (0, -1), (Int.MaxValue, 2)) do
      val small = new Array[Byte](16)
      intercept[IndexOutOfBoundsException] {
        MessagePack.newDefaultUnpacker(data).readPayload(small, off, len)
      }
      intercept[IndexOutOfBoundsException] {
        MessagePack.newDefaultPacker(new ByteArrayOutputStream()).writePayload(small, off, len)
      }
      intercept[IndexOutOfBoundsException] {
        MessagePack.newDefaultPacker(new ByteArrayOutputStream()).addPayload(small, off, len)
      }
      intercept[IndexOutOfBoundsException] {
        MessageBuffer.wrap(small, off, len)
      }
      intercept[RuntimeException] {
        new ArrayBufferOutput().write(small, off, len)
      }
  }

  test("MessageBuffer checks bounds when copying") {
    val large = MessageBuffer.allocate(64)
    // A slice in the middle of a larger array must not leak the surrounding data
    val buffers = Seq(MessageBuffer.allocate(16), large.slice(8, 16))
    for b <- buffers do
      intercept[RuntimeException](b.getBytes(8, new Array[Byte](64), 0, 9))
      intercept[RuntimeException](b.putBytes(8, new Array[Byte](64), 0, 9))
      intercept[RuntimeException](b.putMessageBuffer(8, large, 0, 9))
      intercept[RuntimeException](large.putMessageBuffer(0, b, 8, 9))
      intercept[RuntimeException](b.putByteBuffer(8, ByteBuffer.allocate(64), 9))
      intercept[RuntimeException](b.putByteBuffer(0, ByteBuffer.allocate(4), 5))
      intercept[RuntimeException](b.copyTo(8, large, 0, 9))
      intercept[RuntimeException](large.copyTo(0, b, 8, 9))
      intercept[RuntimeException](b.sliceAsByteBuffer(8, 9))
      intercept[IllegalArgumentException](b.slice(8, 9))
      intercept[IllegalArgumentException](b.slice(-1, 4))
      intercept[IllegalArgumentException](b.slice(0, -1))
  }

end UntrustedInputTest
