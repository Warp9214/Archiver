package ua.kpi.archivator.codec.rar;

import ua.kpi.archivator.codec.ArchiveCodec;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.zip.CRC32;

final class Rar5Writer {
    private Rar5Writer() { }

    static void pack(Path source, Path archive, ArchiveCodec.CompressionStrategy compression) throws IOException {
        try (OutputStream output = Files.newOutputStream(archive);
             var walk = Files.walk(source)) {
            output.write(new byte[]{0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00});
            header(output, fields(1, 0, 0));
            for (Path file : walk.filter(p -> !p.equals(source))
                    .sorted(Comparator.comparing(Path::toString)).toList()) {
                if (Files.isSymbolicLink(file)) throw new IOException("Символічне посилання у RAR: " + file);
                boolean dir = Files.isDirectory(file);
                long size = dir ? 0 : Files.size(file);
                byte[] name = source.relativize(file).toString().replace('\\', '/')
                        .getBytes(StandardCharsets.UTF_8);
                if (name.length > 1024 * 1024) throw new IOException("Надто довге ім'я RAR");
                CRC32 checksum = new CRC32();
                if (!dir) try (var input = Files.newInputStream(file)) {
                    byte[] buffer = new byte[1024 * 1024];
                    for (int length; (length = input.read(buffer)) != -1; )
                        checksum.update(buffer, 0, length);
                }
                Path packed = dir ? null : Files.createTempFile(archive.getParent(), ".rar-data-", ".tmp");
                try {
                if (!dir) compress(file, packed, compression);
                boolean compressed = !dir && Files.size(packed) < size;
                long packedSize = compressed ? Files.size(packed) : size;
                var body = new java.io.ByteArrayOutputStream();
                vint(body, 2);
                vint(body, dir ? 0 : 2);
                if (!dir) vint(body, packedSize);
                vint(body, dir ? 3 : 6);
                vint(body, size);
                vint(body, dir ? 0x10 : 0x20);
                le32(body, Files.getLastModifiedTime(file).toMillis() / 1000);
                if (!dir) le32(body, checksum.getValue());
                vint(body, compressed ? 0x80 : 0);
                vint(body, 0);
                vint(body, name.length);
                body.write(name);
                header(output, body.toByteArray());
                if (!dir) try (var input = Files.newInputStream(compressed ? packed : file)) {
                    input.transferTo(output);
                }
                } finally { if (packed != null) Files.deleteIfExists(packed); }
            }
            header(output, fields(5, 0, 0));
        }
    }

    private static void compress(Path file, Path destination, ArchiveCodec.CompressionStrategy strategy)
            throws IOException {
        int blockSize = (strategy == ArchiveCodec.CompressionStrategy.MAXIMUM ? 512 : 256) * 1024;
        try (var in = Files.newInputStream(file); var out = Files.newOutputStream(destination)) {
            byte[] block = in.readNBytes(blockSize);
            while (block.length > 0) {
                byte[] next = in.readNBytes(blockSize);
                Bits bits = new Bits();
                for (int n = 0; n < 20; n++) bits.put(n < 16 ? 4 : 0, 4);
                for (int n = 0; n < 306; n++)
                    bits.put(n < 256 ? 9 : n >= 262 && n < 294 ? 6 : 0, 4);
                for (int n = 0; n < 64; n++) bits.put(n < 32 ? 5 : 0, 4);
                for (int n = 0; n < 16; n++) bits.put(4, 4);
                for (int n = 0; n < 44; n++) bits.put(n < 32 ? 5 : 0, 4);

                int[] head = new int[65536], previous = new int[block.length];
                java.util.Arrays.fill(head, -1);
                java.util.Arrays.fill(previous, -1);
                int depth = strategy.searchDepth();
                for (int pos = 0; pos < block.length; ) {
                    int length = 0, distance = 0;
                    int hash = hash(block, pos);
                    if (hash >= 0) {
                        int candidate = head[hash];
                        int limit = Math.min(257, block.length - pos);
                        for (int tried = 0; candidate >= 0 && pos - candidate <= 65536 && tried < depth;
                             candidate = previous[candidate], tried++) {
                            int count = 0;
                            while (count < limit && block[candidate + count] == block[pos + count]) count++;
                            if (count > length) { length = count; distance = pos - candidate; }
                            if (length == limit) break;
                        }
                    }
                    int consumed = length >= 4 ? length : 1;
                    if (length >= 4) {
                        int adjusted = length - (distance > 256 ? 1 : 0) - (distance > 8192 ? 1 : 0);
                        int slot = 0, extraBits = 0, base = 2;
                        for (; slot < 32; slot++) {
                            extraBits = slot < 8 ? 0 : slot / 4 - 1;
                            base = slot < 8 ? 2 + slot : 2 + ((4 | (slot & 3)) << extraBits);
                            if (adjusted < base + (1 << extraBits)) break;
                        }
                        bits.put(slot, 6);
                        bits.put(adjusted - base, extraBits);
                        int value = distance - 1;
                        int distBits = value < 4 ? 0 : 30 - Integer.numberOfLeadingZeros(value);
                        int distSlot = value < 4 ? value : (distBits + 1) * 2 + ((value >>> distBits) & 1);
                        bits.put(distSlot, 5);
                        int remainder = value < 4 ? 0 : value - ((2 | (distSlot & 1)) << distBits);
                        if (distBits >= 4) {
                            bits.put(remainder >>> 4, distBits - 4);
                            bits.put(remainder & 15, 4);
                        } else bits.put(remainder, distBits);
                    } else bits.put(256 + (block[pos] & 255), 9);
                    for (int end = pos + consumed; pos < end; pos++) {
                        hash = hash(block, pos);
                        if (hash >= 0) { previous[pos] = head[hash]; head[hash] = pos; }
                    }
                }
                int lastBits = bits.used == 0 ? 8 : bits.used;
                byte[] payload = bits.finish();
                int size = payload.length;
                int sizeBytes = size <= 255 ? 1 : size <= 65535 ? 2 : 3;
                int flags = 0x80 | (next.length == 0 ? 0x40 : 0) | ((sizeBytes - 1) << 3) | (lastBits - 1);
                out.write(flags);
                out.write((0x5a ^ flags ^ size ^ (size >>> 8) ^ (size >>> 16)) & 255);
                for (int n = 0; n < sizeBytes; n++) out.write((size >>> (8 * n)) & 255);
                out.write(payload);
                block = next;
            }
        }
    }

    private static int hash(byte[] data, int pos) {
        return pos + 2 >= data.length ? -1
                : (((data[pos] & 255) * 251 + (data[pos + 1] & 255)) * 251 + (data[pos + 2] & 255)) & 65535;
    }

    private static final class Bits {
        private final java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        private int value, used;
        void put(int number, int width) {
            for (int n = width - 1; n >= 0; n--) {
                value = (value << 1) | ((number >>> n) & 1);
                if (++used == 8) { output.write(value); value = 0; used = 0; }
            }
        }
        byte[] finish() { if (used > 0) output.write(value << (8 - used)); return output.toByteArray(); }
    }

    private static byte[] fields(long... values) {
        var out = new java.io.ByteArrayOutputStream();
        for (long value : values) vint(out, value);
        return out.toByteArray();
    }

    private static void header(OutputStream output, byte[] body) throws IOException {
        var size = new java.io.ByteArrayOutputStream();
        vint(size, body.length);
        CRC32 crc = new CRC32();
        crc.update(size.toByteArray());
        crc.update(body);
        le32(output, crc.getValue());
        output.write(size.toByteArray());
        output.write(body);
    }

    private static void vint(OutputStream output, long value) {
        try {
            do {
                int next = (int) (value & 0x7f);
                value >>>= 7;
                output.write(next | (value == 0 ? 0 : 0x80));
            } while (value != 0);
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    private static void le32(OutputStream output, long value) throws IOException {
        for (int i = 0; i < 4; i++) output.write((int) (value >>> (8 * i)) & 0xff);
    }
}
