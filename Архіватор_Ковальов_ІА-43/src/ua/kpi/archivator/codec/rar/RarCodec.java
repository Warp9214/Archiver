package ua.kpi.archivator.codec.rar;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveIO;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;

public final class RarCodec implements ArchiveCodec {
    public void pack(Path source,Path archive,CompressionStrategy compression) throws IOException { Rar5Writer.pack(source,archive,compression); }
    public void unpack(Path archive,Path destination) throws IOException { read(archive,destination); }
    public void test(Path archive) throws IOException { read(archive,null); }

    private static void read(Path archive,Path destination) throws IOException {
        Map<Path,Instant> dates = new HashMap<>(); Set<Path> names = new HashSet<>();
        Path base = destination == null ? Path.of(System.getProperty("java.io.tmpdir"),"rar-validation") : destination;
        try (InputStream input = new BufferedInputStream(Files.newInputStream(archive))) {
            byte[] prefix = ArchiveIO.bytes(input,7);
            if (!Arrays.equals(Arrays.copyOf(prefix,6),new byte[]{0x52,0x61,0x72,0x21,0x1a,0x07})) throw broken();
            if (prefix[6] == 1) {
                if (ArchiveIO.byteValue(input) != 0) throw broken();
                rar5(input,destination,base,dates,names);
            } else if (prefix[6] == 0) LegacyRarReader.read(archive,destination);
            else throw new IOException("Невідома версія RAR.");
        } catch (RuntimeException failure) { throw new IOException("Пошкоджені метадані RAR.",failure); }
        if (destination != null) ArchiveIO.restoreDates(dates);
    }

    private static void rar5(InputStream input,Path destination,Path base,Map<Path,Instant> dates,Set<Path> names) throws IOException {
        boolean main = false, ended = false;
        RarLz decoder = null; long oldDictionary = 0;
        while (!ended) {
            long expectedCrc = ArchiveIO.le(input,4);
            ByteArrayOutputStream sizeBytes = new ByteArrayOutputStream();
            long size = vint(input,sizeBytes);
            if (size < 2 || size > 2*1024*1024) throw broken();
            byte[] body = ArchiveIO.bytes(input,(int)size);
            CRC32 crc = new CRC32(); crc.update(sizeBytes.toByteArray()); crc.update(body);
            if (crc.getValue() != expectedCrc) throw new IOException("Пошкоджено CRC32 заголовка RAR5.");
            ByteArrayInputStream header = new ByteArrayInputStream(body);
            long type = vint(header), flags = vint(header);
            long extra = (flags&1) != 0 ? vint(header) : 0, packed = (flags&2) != 0 ? vint(header) : 0;
            if (extra > header.available() || (flags&24) != 0) throw new IOException("Багатотомні RAR не підтримуються.");
            if (type == 1) {
                if (main) throw broken();
                long archiveFlags = vint(header);
                if ((archiveFlags&1) != 0) throw new IOException("Багатотомні RAR не підтримуються.");
                main = true;
            } else if (type == 4) throw new IOException("Зашифровані RAR не підтримуються.");
            else if (type == 5) {
                if (!main || (vint(header)&1) != 0 || packed != 0) throw broken();
                ended = true;
            } else if (type == 2) {
                if (!main) throw broken();
                long fileFlags = vint(header), unpacked = vint(header), attributes = vint(header);
                if ((fileFlags&8) != 0) throw new IOException("RAR із невідомим розміром елемента не підтримується.");
                Instant modified = (fileFlags&2) != 0 ? Instant.ofEpochSecond(ArchiveIO.le(header,4)) : Instant.EPOCH;
                Long fileCrc = (fileFlags&4) != 0 ? ArchiveIO.le(header,4) : null;
                long compression = vint(header), host = vint(header), nameSize = vint(header);
                if (nameSize > header.available()-extra) throw broken();
                String name = new String(ArchiveIO.bytes(header,(int)nameSize),StandardCharsets.UTF_8);
                boolean directory = (fileFlags&1) != 0;
                if (host == 1 && (attributes&0xf000) == 0xa000) throw new IOException("Посилання в RAR не підтримуються.");
                int extraStart = body.length-(int)extra;
                if (body.length-header.available() > extraStart) throw broken();
                ByteArrayInputStream extras = new ByteArrayInputStream(body,extraStart,(int)extra);
                while (extras.available() > 0) {
                    long recordSize = vint(extras);
                    if (recordSize > extras.available()) throw broken();
                    ByteArrayInputStream record = new ByteArrayInputStream(ArchiveIO.bytes(extras,(int)recordSize));
                    long recordType = vint(record);
                    if (recordType == 1) throw new IOException("Зашифровані RAR не підтримуються.");
                    if (recordType == 5) throw new IOException("Посилання в RAR не підтримуються.");
                    if (recordType == 3) {
                        long timeFlags = vint(record);
                        if ((timeFlags&2) != 0) {
                            if ((timeFlags&1) != 0) modified = Instant.ofEpochSecond(ArchiveIO.le(record,4));
                            else { long ticks = ArchiveIO.le(record,8); modified = Instant.ofEpochSecond(Math.floorDiv(ticks,10000000)-11644473600L); }
                        }
                    }
                }
                int method = (int)((compression>>>7)&7), version = (int)(compression&63);
                if (version != 0 || method > 5) throw new IOException("Підтримується алгоритм RAR5 версії 0 (RAR 5.x–6.x).");
                long dictionary = 131072L << ((compression>>>10)&31);
                boolean solid = (compression&64) != 0;
                if (!directory) {
                    if (decoder == null || !solid) { decoder = new RarLz(dictionary); oldDictionary = dictionary; }
                    else if (oldDictionary != dictionary) throw new IOException("Зміна словника всередині solid-RAR не підтримується.");
                }
                Path path = entry(base,name,directory,packed,unpacked,names);
                ArchiveIO.Limited payload = new ArchiveIO.Limited(input,packed);
                if (directory) { if (destination != null) Files.createDirectories(path); }
                else extract(payload,decoder,method == 0 ? 0 : 5,unpacked,fileCrc,path,destination != null);
                if (payload.remaining() != 0) throw broken();
                if (destination != null) dates.put(path,modified);
                packed = 0;
            }
            if (packed > 0) input.skipNBytes(packed);
        }
        if (input.read() != -1) throw new IOException("Зайві дані після завершення RAR5.");
    }

    private static Path entry(Path base,String name,boolean directory,long packed,long size,Set<Path> names) throws IOException {
        if (packed < 0 || size < 0 || directory && (packed != 0 || size != 0)) throw broken();
        Path path = ArchiveIO.target(base,name);
        if (!names.add(path)) throw new IOException("RAR містить повторюваний шлях: "+name);
        return path;
    }
    private static void extract(ArchiveIO.Limited input,RarLz decoder,int format,long size,Long expectedCrc,Path path,boolean publish) throws IOException {
        Path raw = Files.createTempFile("archivator-rar-", ".tmp");
        try {
            try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(raw))) {
                decoder.begin(output,size);
                if (size == 0 && input.remaining() == 0) { }
                else if (format == 0) { if (input.remaining() != size) throw broken(); decoder.stored(input,size); }
                else decoder.rar5(input);
            }
            decoder.applyFilters(raw);
            CRC32 crc = new CRC32();
            try (InputStream data = new CheckedInputStream(new BufferedInputStream(Files.newInputStream(raw)),crc)) { data.transferTo(OutputStream.nullOutputStream()); }
            if (Files.size(raw) != size || expectedCrc != null && crc.getValue() != expectedCrc)
                throw new IOException("Пошкоджено RAR: розмір або CRC32 елемента не збігається.");
            if (publish) {
                Files.createDirectories(path.getParent());
                Files.copy(raw,path,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(raw); }
    }
    private static long vint(InputStream input) throws IOException { return vint(input,null); }
    private static long vint(InputStream input,ByteArrayOutputStream encoded) throws IOException {
        long value = 0;
        for (int n = 0; n < 9; n++) {
            int next = ArchiveIO.byteValue(input); if (encoded != null) encoded.write(next);
            value |= (long)(next&127) << (7*n);
            if ((next&128) == 0) return value;
        }
        throw broken();
    }
    private static IOException broken() { return new IOException("Пошкоджена структура RAR."); }
}
