package ua.kpi.archivator.codec.ace;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveIO;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

public final class AceCodec implements ArchiveCodec {
    private static final byte[] MAGIC = "**ACE**".getBytes(StandardCharsets.US_ASCII);
    private static final int SEARCH_LIMIT = 512 * 1024;
    private static final int HAS_DATA = 1, COMMENT = 2, SIZE64 = 4;
    private static final int MULTIVOLUME = 1 << 11, CONTINUED = 3 << 12, ENCRYPTED = 1 << 14, SOLID = 1 << 15;
    private static final long MAX_SIZE32 = 0xffff_ffffL;
    private static final int FILE_BUFFER = 64 * 1024;

    public void unpack(Path archive, Path destination) throws IOException { read(archive, destination); }
    public void test(Path archive) throws IOException { read(archive, null); }

    public void pack(Path source, Path archive, CompressionStrategy compression) throws IOException {
        Charset charset = encoding();
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Потрібна тека з файлами для ACE.");
        try (var paths = Files.walk(source);
             var output = new BufferedOutputStream(Files.newOutputStream(archive, StandardOpenOption.CREATE_NEW))) {
            writeHeader(output, mainHeader());
            for (Path entry : paths.filter(path -> !path.equals(source)).sorted().toList())
                writeEntry(source, entry, output, compression, charset);
        }
    }

    private static byte[] mainHeader() throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        header.write(new byte[]{0, 0, 0});
        header.write(MAGIC);
        header.write(new byte[]{12, 12, 2, 0});
        ArchiveIO.le(header, ArchiveIO.dosTime(Instant.now()), 4);
        header.write(new byte[9]);
        return header.toByteArray();
    }

    private static void writeEntry(Path source, Path file, OutputStream output, CompressionStrategy compression,
                                   Charset charset) throws IOException {
        boolean directory = Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS);
        if (!directory && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("ACE підтримує лише звичайні файли й теки: " + file);
        String name = safeName(source.relativize(file).toString());
        ByteBuffer encoded;
        try {
            encoded = charset.newEncoder().encode(CharBuffer.wrap(name));
        } catch (CharacterCodingException failure) {
            throw new IOException("Ім’я не можна записати у " + charset.displayName() + " для ACE: " + name, failure);
        }
        byte[] nameBytes = new byte[encoded.remaining()];
        encoded.get(nameBytes);
        if (nameBytes.length > 65000) throw new IOException("Надто довге ім’я в ACE: " + name);
        long size = directory ? 0 : Files.size(file);
        if (size > MAX_SIZE32) throw new IOException("ACE 1.x підтримує файли менші за 4 ГіБ: " + name);
        Instant modified = Files.getLastModifiedTime(file).toInstant();
        if (size == 0) {
            writeHeader(output, fileHeader(nameBytes, 0, 0, modified, directory ? 0 : MAX_SIZE32, directory, 0));
            return;
        }
        Path temporary = Files.createTempFile("archivator-ace-", ".lz");
        CRC32 crc = new CRC32();
        try {
            try (var data = new CheckedInputStream(new BufferedInputStream(Files.newInputStream(file)), crc);
                 var packed = new BufferedOutputStream(Files.newOutputStream(temporary))) {
                AceLz.compress(data, packed, compression);
            }
            long packedSize = Files.size(temporary);
            boolean compressed = packedSize > 0 && packedSize < size;
            int quality = compressed ? 1 + 2 * compression.ordinal() : 0;
            long storedSize = compressed ? packedSize : size;
            writeHeader(output, fileHeader(nameBytes, storedSize, size, modified, crcValue(crc), false, quality));
            try (var data = new BufferedInputStream(Files.newInputStream(compressed ? temporary : file))) {
                ArchiveIO.copy(data, output, storedSize);
                if (data.read() != -1) throw new IOException("Розмір файла змінився під час архівування: " + name);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static byte[] fileHeader(byte[] name, long packed, long size, Instant modified, long crc,
                                     boolean directory, int quality) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(new byte[]{1, HAS_DATA, 0});
        ArchiveIO.le(body, packed, 4);
        ArchiveIO.le(body, size, 4);
        ArchiveIO.le(body, ArchiveIO.dosTime(modified), 4);
        ArchiveIO.le(body, directory ? 0x10 : 0x20, 4);
        ArchiveIO.le(body, crc, 4);
        body.write(quality == 0 ? 0 : 1);
        body.write(quality);
        ArchiveIO.le(body, quality == 0 ? 0 : 5, 2);
        ArchiveIO.le(body, 0, 2);
        ArchiveIO.le(body, name.length, 2);
        body.write(name);
        return body.toByteArray();
    }

    private static void writeHeader(OutputStream output, byte[] body) throws IOException {
        ArchiveIO.le(output, headerCrc(body), 2);
        ArchiveIO.le(output, body.length, 2);
        output.write(body);
    }

    private static void read(Path archive, Path destination) throws IOException {
        Charset charset = encoding();
        Map<Path, Instant> dates = new HashMap<>();
        Set<String> names = new HashSet<>();
        AceLz.Dictionary dictionary = new AceLz.Dictionary();
        try (var input = new BufferedInputStream(Files.newInputStream(archive))) {
            findHeader(input);
            byte[] header = readHeader(input, ArchiveIO.byteValue(input));
            int mainFlags = validateMain(header);
            if ((mainFlags & MULTIVOLUME) != 0)
                throw new IOException("Багатотомний ACE потрібно попередньо зібрати зовнішньою програмою.");
            boolean solid = (mainFlags & SOLID) != 0;
            int first;
            while ((first = input.read()) != -1) {
                byte[] body = readHeader(input, first);
                int type = body[0] & 255;
                if (type == 0) throw new IOException("Повторний головний заголовок ACE.");
                if (type != 1 && type != 3) {
                    int flags = (int) ArchiveIO.le(body, 1, 2);
                    if ((flags & HAS_DATA) != 0) skipData(input, ArchiveIO.le(body, 3, (flags & SIZE64) != 0 ? 8 : 4));
                    continue;
                }
                Entry entry = entry(body, charset);
                if (!names.add(entry.name().toLowerCase(Locale.ROOT)))
                    throw new IOException("Повторений шлях у ACE: " + entry.name());
                if (!solid) dictionary.reset();
                readEntry(input, entry, destination, dictionary, dates);
            }
        }
        if (destination != null) ArchiveIO.restoreDates(dates);
    }

    private static void findHeader(BufferedInputStream input) throws IOException {
        input.mark(SEARCH_LIMIT + MAGIC.length);
        byte[] first = input.readNBytes(7 + MAGIC.length);
        input.reset();
        if (matches(first, 7)) return;
        byte[] prefix = input.readNBytes(SEARCH_LIMIT + MAGIC.length);
        input.reset();
        for (int i = 8; i + MAGIC.length <= prefix.length; i++) {
            if (prefix[i] == MAGIC[0] && prefix[i - 3] == 0 && matches(prefix, i)) {
                int start = i - 7;
                int size = (prefix[start + 2] & 255) | (prefix[start + 3] & 255) << 8;
                if (size < 27 || start + 4 + size > prefix.length) continue;
                CRC32 crc = new CRC32();
                crc.update(prefix, start + 4, size);
                if ((crcValue(crc) & 0xffff) == ArchiveIO.le(prefix, start, 2)) {
                    input.skipNBytes(start);
                    return;
                }
            }
        }
        throw new IOException("Не знайдено головний заголовок ACE.");
    }

    private static boolean matches(byte[] data, int offset) {
        if (offset + MAGIC.length > data.length) return false;
        for (int i = 0; i < MAGIC.length; i++) if (data[offset + i] != MAGIC[i]) return false;
        return true;
    }

    private static byte[] readHeader(InputStream input, int first) throws IOException {
        int expected = first | ArchiveIO.byteValue(input) << 8;
        int size = (int) ArchiveIO.le(input, 2);
        if (size < 3) throw new IOException("Некоректний розмір заголовка ACE.");
        byte[] body = ArchiveIO.bytes(input, size);
        if (headerCrc(body) != expected) throw new IOException("Не збігається CRC заголовка ACE.");
        return body;
    }

    private static int validateMain(byte[] header) throws IOException {
        int flags = (int) ArchiveIO.le(header, 1, 2);
        if (header.length < 27 || header[0] != 0 || !matches(header, 3) || (flags & HAS_DATA) != 0)
            throw new IOException("Некоректний головний заголовок ACE.");
        int end = 27 + (header[26] & 255);
        if (end > header.length || ((flags & COMMENT) != 0 && end + 2 + ArchiveIO.le(header, end, 2) > header.length))
            throw new IOException("Обрізаний головний заголовок ACE.");
        return flags;
    }

    private record Entry(String name, long compressed, long size, Instant time, long crc, int method,
                         boolean directory) { }

    private static Instant legacyModified(long dosTime) {
        if (dosTime != 0) {
            try { return ArchiveIO.fromDos(dosTime); }
            catch (IOException invalidTimestamp) { }
        }
        return java.time.LocalDateTime.of(1980, 1, 1, 0, 0)
                .atZone(java.time.ZoneId.systemDefault()).toInstant();
    }

    private static Entry entry(byte[] body, Charset charset) throws IOException {
        ByteArrayInputStream header = new ByteArrayInputStream(body);
        int type = ArchiveIO.byteValue(header);
        int flags = (int) ArchiveIO.le(header, 2);
        int sizeWidth = type == 3 ? 8 : 4;
        if ((flags & HAS_DATA) == 0 || ((flags & SIZE64) != 0) != (sizeWidth == 8))
            throw new IOException("Некоректний заголовок файла в ACE.");
        if ((flags & CONTINUED) != 0) throw new IOException("Елемент ACE поділено між томами.");
        if ((flags & ENCRYPTED) != 0) throw new IOException("Зашифровані елементи ACE потребують пароля.");
        long compressed = ArchiveIO.le(header, sizeWidth), size = ArchiveIO.le(header, sizeWidth);
        Instant time = legacyModified(ArchiveIO.le(header, 4));
        long attributes = ArchiveIO.le(header, 4), crc = ArchiveIO.le(header, 4);
        int method = ArchiveIO.byteValue(header);
        header.skipNBytes(5);
        int nameLength = (int) ArchiveIO.le(header, 2);
        String name = safeName(new String(ArchiveIO.bytes(header, nameLength), charset));
        if ((flags & COMMENT) != 0) header.skipNBytes(ArchiveIO.le(header, 2));
        if ((flags & (1 << 10)) != 0) header.skipNBytes(ArchiveIO.le(header, 2));
        boolean directory = (attributes & 0x10) != 0;
        if (compressed < 0 || size < 0 || (directory && (compressed != 0 || size != 0)))
            throw new IOException("Некоректний розмір елемента ACE: " + name);
        return new Entry(name, compressed, size, time, crc, method, directory);
    }

    private static void readEntry(InputStream input, Entry entry, Path destination, AceLz.Dictionary dictionary,
                                  Map<Path, Instant> dates) throws IOException {
        Path target = destination == null ? null : ArchiveIO.target(destination, entry.name());
        if (target != null) {
            if (entry.directory()) Files.createDirectories(target);
            else Files.createDirectories(target.getParent());
            if (!entry.time().equals(Instant.EPOCH)) dates.put(target, entry.time());
        }
        if (entry.directory()) return;
        CRC32 crc = new CRC32();
        var data = new ArchiveIO.Limited(input, entry.compressed());
        try (OutputStream raw = target == null ? OutputStream.nullOutputStream()
                : new BufferedOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW));
             var output = new CheckedOutputStream(raw, crc)) {
            switch (entry.method()) {
                case 0 -> copyStored(data, output, entry.size(), dictionary);
                case 1, 2 -> AceFilters.decode(data, output, entry.size(), entry.method(), dictionary);
                default -> throw new IOException("Невідомий спосіб стискання ACE: " + entry.method());
            }
        }
        if (data.remaining() != 0) throw new IOException("Зайві байти в потоці ACE: " + entry.name());
        if (crcValue(crc) != entry.crc() && !(entry.size() == 0 && entry.crc() == 0))
            throw new IOException("Не збігається CRC32 елемента ACE: " + entry.name());
    }

    private static void copyStored(ArchiveIO.Limited input, OutputStream output, long size, AceLz.Dictionary dictionary)
            throws IOException {
        if (input.remaining() != size) throw new IOException("Некоректна довжина нестисненого файла ACE.");
        byte[] buffer = new byte[FILE_BUFFER];
        int count;
        while ((count = input.read(buffer)) >= 0) {
            output.write(buffer, 0, count);
            dictionary.append(buffer, count);
        }
    }

    private static void skipData(InputStream input, long size) throws IOException {
        if (size < 0) throw new IOException("Некоректний розмір блоку ACE.");
        input.skipNBytes(size);
    }

    private static int headerCrc(byte[] body) {
        CRC32 crc = new CRC32();
        crc.update(body);
        return (int) (crcValue(crc) & 0xffff);
    }

    private static long crcValue(CRC32 crc) { return crc.getValue() ^ MAX_SIZE32; }

    private static Charset encoding() throws IOException {
        String name = System.getProperty("archivator.ace.encoding", "x-IBM1125");
        try {
            return name.equalsIgnoreCase("cp1125") || name.equalsIgnoreCase("x-IBM1125")
                    ? new Cp1125() : Charset.forName(name);
        } catch (IllegalArgumentException error) {
            throw new IOException("Недоступне кодування ACE: " + name, error);
        }
    }

    private static String safeName(String name) throws IOException {
        String path = name.replace('\\', '/');
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        for (String part : path.split("/", -1)) {
            int dot = part.indexOf('.');
            String stem = part.substring(0, dot < 0 ? part.length() : dot).toUpperCase(Locale.ROOT);
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")
                    || stem.matches("CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³]")
                    || part.chars().anyMatch(c -> c < 32 || "<>:\"|?*".indexOf(c) >= 0))
                throw new IOException("Недопустиме ім’я в ACE: " + name);
        }
        return path;
    }
}
