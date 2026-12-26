package ru.knigotor.core;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class SparseArchiveTest {
    private static final String NAME = "книга.fb2";
    private static final byte[] DATA = {42, 17, 91, 62};

    private static SparseZip.Range range(byte[] archive) {
        return (position, dest, offset, length) -> {
            assertTrue(position >= 0 && position <= archive.length - length);
            System.arraycopy(archive, (int) position, dest, offset, length);
        };
    }

    private static int crc(byte[] bytes, int start, int count) {
        CRC32 crc = new CRC32();
        crc.update(bytes, start, count);
        return (int) crc.getValue();
    }

    private static void header(ByteBuffer buffer, int start) {
        int length = buffer.position() - start;
        buffer.putShort(start + 5, (short) length);
        buffer.putShort(start, (short) crc(buffer.array(), start + 2, length - 2));
    }

    // Minimal RAR4 container with a stored (uncompressed) file and a legacy DOS name.
    private static byte[] rar(int mainFlags, int fileFlags) {
        ByteBuffer b = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R','a','r','!',26,7,0});
        int main = b.position();
        b.putShort((short) 0).put((byte) 0x73).putShort((short) mainFlags).putLong(0);
        header(b, main);
        int file = b.position();
        byte[] name = NAME.getBytes(Charset.forName("IBM866"));
        b.putShort((short) 0).put((byte) 0x74).putShort((short) (0x8000 | fileFlags)).putShort((short) 0);
        b.putInt(DATA.length).putInt(DATA.length).put((byte) 2).putInt(crc(DATA, 0, DATA.length));
        b.putInt(0).put((byte) 20).put((byte) 0x30).putShort((short) name.length).putInt(32).put(name);
        header(b, file);
        b.put(DATA);
        int end = b.position();
        b.putShort((short) 0).put((byte) 0x7b).putInt(0x4000);
        header(b, end);
        return Arrays.copyOf(b.array(), b.position());
    }

    private static byte[] extract(byte[] archive, String name) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        SparseRar.extract(range(archive), archive.length, name, out);
        return out.toByteArray();
    }

    @Test public void readsCyrillicRar4AndDistinguishesMissingEntry() throws IOException {
        byte[] archive = rar(0, 0);
        assertArrayEquals(DATA, extract(archive, NAME));
        assertThrows(SparseRar.EntryNotFoundException.class, () -> extract(archive, "absent.fb2"));
    }

    @Test public void rejectsUnsupportedOrDamagedRar() {
        byte[] rar5 = {'R','a','r','!',26,7,1,0};
        byte[] corrupt = rar(0, 0);
        corrupt[corrupt.length - 8] ^= 1;
        for (byte[] bytes : new byte[][]{rar5, rar(1, 0), rar(0, 4), corrupt, new byte[8]}) {
            IOException error = assertThrows(IOException.class, () -> extract(bytes, NAME));
            assertFalse(error instanceof SparseRar.EntryNotFoundException);
        }
    }

    @Test public void zipVerifiesCrcAndMissingEntry() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(NAME));
            zip.write(DATA);
        }
        byte[] archive = bytes.toByteArray();
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        SparseZip.extract(range(archive), archive.length, NAME, result);
        assertArrayEquals(DATA, result.toByteArray());
        assertThrows(SparseZip.EntryNotFoundException.class,
                () -> SparseZip.extract(range(archive), archive.length, "absent.fb2", result));
        archive[30 + NAME.getBytes(java.nio.charset.StandardCharsets.UTF_8).length] ^= 8;
        assertThrows(IOException.class, () -> SparseZip.extract(range(archive), archive.length, NAME, result));
    }

    @Test public void cancelledRequestsDoNotReadTorrentPieces() {
        SparseZip.Range never = (p, b, o, n) -> fail("Unexpected read");
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class,
                    () -> SparseRar.extract(never, 100, NAME, new ByteArrayOutputStream()));
            assertThrows(InterruptedIOException.class,
                    () -> SparseZip.extract(never, 100, NAME, new ByteArrayOutputStream()));
        } finally {
            Thread.interrupted();
        }
    }
}
