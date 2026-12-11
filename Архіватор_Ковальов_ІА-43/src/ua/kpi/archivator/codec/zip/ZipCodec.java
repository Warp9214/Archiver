package ua.kpi.archivator.codec.zip;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveIO;
import ua.kpi.archivator.codec.Deflate;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

public final class ZipCodec implements ArchiveCodec {
    private static final long U32 = 0xffffffffL;
    private record Entry(String name, int flags, int method, long crc, long packed, long size,
                         Instant modified, long offset, boolean directory) { }

    public void pack(Path source, Path archive, CompressionStrategy compression) throws IOException {
        List<Entry> entries = new ArrayList<>();
        try (var walk = Files.walk(source); Counter output = new Counter(new BufferedOutputStream(Files.newOutputStream(archive)))) {
            for (Path path : walk.filter(p -> !p.equals(source)).sorted().toList()) {
                if (Files.isSymbolicLink(path)) throw new IOException("Посилання в ZIP не підтримуються: " + path);
                boolean directory = Files.isDirectory(path);
                String name = source.relativize(path).toString().replace('\\','/')+(directory ? "/" : "");
                byte[] encoded = name.getBytes(StandardCharsets.UTF_8);
                if (encoded.length > 65535) throw new IOException("Надто довге ім’я ZIP.");
                long size = directory ? 0 : Files.size(path);
                Instant modified = Files.getLastModifiedTime(path).toInstant();
                CRC32 crc = new CRC32();
                Path temporary = directory ? null : Files.createTempFile(archive.getParent(), ".zip-data-", ".tmp");
                try {
                    if (!directory) try (InputStream input = new CheckedInputStream(new BufferedInputStream(Files.newInputStream(path)),crc);
                                         OutputStream packed = new BufferedOutputStream(Files.newOutputStream(temporary))) {
                        Deflate.compress(input,packed,compression);
                    }
                    long packed = directory ? 0 : Files.size(temporary);
                    int method = !directory && packed < size ? 8 : 0;
                    if (method == 0) packed = size;
                    Entry entry = new Entry(name,0x800,method,crc.getValue(),packed,size,modified,output.count,directory);
                    byte[] extra = extra(entry,false);
                    long dos = ArchiveIO.dosTime(modified);
                    le(output,0x04034b50,4); le(output,size >= U32 || packed >= U32 ? 45 : 20,2);
                    le(output,entry.flags,2); le(output,method,2); le(output,dos,4); le(output,entry.crc,4);
                    le(output,packed >= U32 ? U32 : packed,4); le(output,size >= U32 ? U32 : size,4);
                    le(output,encoded.length,2); le(output,extra.length,2); output.write(encoded); output.write(extra);
                    if (!directory) try (InputStream input = new BufferedInputStream(Files.newInputStream(method == 8 ? temporary : path))) {
                        ArchiveIO.copy(input,output,packed);
                        if (input.read() != -1) throw new IOException("Джерело змінилося під час створення ZIP.");
                    }
                    entries.add(entry);
                } finally { if (temporary != null) Files.deleteIfExists(temporary); }
            }
            long start = output.count;
            for (Entry entry : entries) {
                byte[] encoded = entry.name.getBytes(StandardCharsets.UTF_8), extra = extra(entry,true);
                le(output,0x02014b50,4); le(output,45,2);
                le(output,entry.size >= U32 || entry.packed >= U32 || entry.offset >= U32 ? 45 : 20,2);
                le(output,entry.flags,2); le(output,entry.method,2); le(output,ArchiveIO.dosTime(entry.modified),4);
                le(output,entry.crc,4); le(output,Math.min(entry.packed,U32),4); le(output,Math.min(entry.size,U32),4);
                le(output,encoded.length,2); le(output,extra.length,2); le(output,0,2); le(output,0,2); le(output,0,2);
                le(output,entry.directory ? 0x10 : 0x20,4); le(output,Math.min(entry.offset,U32),4);
                output.write(encoded); output.write(extra);
            }
            long size = output.count-start;
            if (entries.size() >= 65535 || start >= U32 || size >= U32) {
                long record = output.count;
                le(output,0x06064b50,4); le(output,44,8); le(output,45,2); le(output,45,2);
                le(output,0,4); le(output,0,4); le(output,entries.size(),8); le(output,entries.size(),8);
                le(output,size,8); le(output,start,8);
                le(output,0x07064b50,4); le(output,0,4); le(output,record,8); le(output,1,4);
            }
            le(output,0x06054b50,4); le(output,0,2); le(output,0,2);
            le(output,Math.min(entries.size(),65535),2); le(output,Math.min(entries.size(),65535),2);
            le(output,Math.min(size,U32),4); le(output,Math.min(start,U32),4); le(output,0,2);
        }
    }
    private static byte[] extra(Entry entry, boolean central) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(), zip64 = new ByteArrayOutputStream();
        if (entry.size >= U32) le(zip64,entry.size,8);
        if (entry.packed >= U32) le(zip64,entry.packed,8);
        if (central && entry.offset >= U32) le(zip64,entry.offset,8);
        if (zip64.size() > 0) { le(output,1,2); le(output,zip64.size(),2); zip64.writeTo(output); }
        long seconds = entry.modified.getEpochSecond();
        if (seconds >= 0 && seconds <= U32) {
            le(output,0x5455,2); le(output,5,2); output.write(1); le(output,seconds,4);
        }
        return output.toByteArray();
    }

    public void unpack(Path archive, Path destination) throws IOException { read(archive,destination); }
    public void test(Path archive) throws IOException { read(archive,null); }
    private static void read(Path archive, Path destination) throws IOException {
        Map<Path,Instant> dates = new HashMap<>();
        Set<Path> names = new HashSet<>();
        Path base = destination == null ? Path.of(System.getProperty("java.io.tmpdir"), "zip-validation") : destination;
        try (RandomAccessFile input = new RandomAccessFile(archive.toFile(),"r")) {
            List<Entry> entries = directory(input);
            for (Entry entry : entries) {
                Path path = ArchiveIO.target(base,entry.name);
                if (!names.add(path)) throw new IOException("ZIP містить повторюваний шлях: " + entry.name);
                input.seek(entry.offset);
                if (read(input,4) != 0x04034b50) throw broken();
                read(input,2);
                int flags = (int)read(input,2), method = (int)read(input,2);
                if ((flags&1) != 0 || method != entry.method) throw broken();
                input.skipBytes(16);
                int nameLength = (int)read(input,2), extraLength = (int)read(input,2);
                byte[] encoded = new byte[nameLength]; input.readFully(encoded);
                String localName = new String(encoded,(flags&0x800) != 0 ? StandardCharsets.UTF_8 : Charset.forName("IBM437"));
                if (!localName.equals(entry.name)) throw broken();
                if (input.skipBytes(extraLength) != extraLength || entry.packed > input.length()-input.getFilePointer()) throw broken();
                if (destination != null) {
                    if (entry.directory) Files.createDirectories(path); else Files.createDirectories(path.getParent());
                }
                CRC32 crc = new CRC32();
                try (OutputStream file = destination != null && !entry.directory
                        ? new BufferedOutputStream(Files.newOutputStream(path)) : OutputStream.nullOutputStream()) {
                    CheckedOutputStream checked = new CheckedOutputStream(file,crc);
                    ArchiveIO.Limited payload = new ArchiveIO.Limited(new InputStream() {
                        public int read() throws IOException { return input.read(); }
                        public int read(byte[] data,int offset,int length) throws IOException { return input.read(data,offset,length); }
                    },entry.packed);
                    long size;
                    if (entry.method == 0) size = ArchiveIO.copy(payload,checked,entry.packed);
                    else if (entry.method == 8) size = Deflate.expand(payload,checked,entry.size);
                    else throw new IOException("Метод ZIP не підтримується: " + entry.method + ". Підтримуються store і DEFLATE.");
                    if (size != entry.size || payload.remaining() != 0 || crc.getValue() != entry.crc) throw new IOException("ZIP: пошкоджено дані «"+entry.name+"» (розмір або CRC32).");
                }
                if (destination != null) dates.put(path,entry.modified);
            }
        }
        if (destination != null) ArchiveIO.restoreDates(dates);
    }

    private static List<Entry> directory(RandomAccessFile input) throws IOException {
        long length = input.length(), end = -1;
        if (length < 22) throw broken();
        byte[] tail = new byte[(int)Math.min(length,65557)]; input.seek(length-tail.length); input.readFully(tail);
        for (int pos = tail.length-22; pos >= 0; pos--) if (ArchiveIO.le(tail,pos,4) == 0x06054b50
                && pos+22+ArchiveIO.le(tail,pos+20,2) == tail.length) { end = length-tail.length+pos; break; }
        if (end < 0) throw broken();
        input.seek(end+4);
        if (read(input,2) != 0 || read(input,2) != 0) throw new IOException("Багатотомні ZIP не підтримуються.");
        long diskCount = read(input,2), count = read(input,2), size = read(input,4), start = read(input,4);
        if (diskCount != count) throw broken();
        if (count == 65535 || size == U32 || start == U32) {
            if (end < 20) throw broken();
            input.seek(end-20);
            if (read(input,4) != 0x07064b50 || read(input,4) != 0) throw broken();
            long offset = read(input,8);
            if (read(input,4) != 1 || offset < 0 || offset > end-56) throw broken();
            input.seek(offset);
            if (read(input,4) != 0x06064b50 || read(input,8) < 44) throw broken();
            read(input,2); read(input,2);
            if (read(input,4) != 0 || read(input,4) != 0) throw broken();
            diskCount = read(input,8); count = read(input,8); size = read(input,8); start = read(input,8);
            if (diskCount != count) throw broken();
        }
        if (count < 0 || count > Integer.MAX_VALUE || start < 0 || size < 0 || start > end || size > end-start || count > size/46) throw broken();
        List<Entry> entries = new ArrayList<>(); input.seek(start);
        for (long n = 0; n < count; n++) {
            if (input.getFilePointer() > start+size-46 || read(input,4) != 0x02014b50) throw broken();
            int madeBy = (int)read(input,2); read(input,2);
            int flags = (int)read(input,2), method = (int)read(input,2);
            long dos = read(input,4), crc = read(input,4), packed = read(input,4), unpacked = read(input,4);
            int nameLength = (int)read(input,2), extraLength = (int)read(input,2), commentLength = (int)read(input,2);
            if (read(input,2) != 0) throw new IOException("Багатотомні ZIP не підтримуються.");
            read(input,2); long attributes = read(input,4), offset = read(input,4);
            if ((flags&1) != 0) throw new IOException("Зашифровані ZIP не підтримуються.");
            if ((madeBy>>>8) == 3 && ((attributes>>>16)&0xf000) == 0xa000) throw new IOException("Символічні посилання в ZIP не підтримуються.");
            if (nameLength+extraLength+commentLength > start+size-input.getFilePointer()) throw broken();
            byte[] name = new byte[nameLength], extra = new byte[extraLength]; input.readFully(name); input.readFully(extra);
            input.skipBytes(commentLength);
            Instant modified = ArchiveIO.fromDos(dos);
            for (int pos = 0; pos < extra.length;) {
                if (pos > extra.length-4) throw broken();
                int tag = (int)ArchiveIO.le(extra,pos,2), bytes = (int)ArchiveIO.le(extra,pos+2,2); pos += 4;
                if (bytes > extra.length-pos) throw broken();
                ByteArrayInputStream field = new ByteArrayInputStream(extra,pos,bytes);
                if (tag == 1) {
                    if (unpacked == U32) unpacked = ArchiveIO.le(field,8);
                    if (packed == U32) packed = ArchiveIO.le(field,8);
                    if (offset == U32) offset = ArchiveIO.le(field,8);
                } else if (tag == 0x5455 && bytes >= 5 && (ArchiveIO.byteValue(field)&1) != 0)
                    modified = Instant.ofEpochSecond(ArchiveIO.le(field,4));
                pos += bytes;
            }
            if (offset < 0 || offset > start-30 || unpacked < 0 || packed < 0 || packed > start-offset-30) throw broken();
            String decoded = new String(name,(flags&0x800) != 0 ? StandardCharsets.UTF_8 : Charset.forName("IBM437"));
            entries.add(new Entry(decoded,flags,method,crc,packed,unpacked,modified,offset,decoded.endsWith("/")));
        }
        if (input.getFilePointer() != start+size) throw broken();
        return entries;
    }
    private static long read(RandomAccessFile input,int width) throws IOException {
        long value = 0;
        for (int n = 0; n < width; n++) value |= (long)input.readUnsignedByte() << (8*n);
        return value;
    }
    private static void le(OutputStream output,long value,int width) throws IOException { ArchiveIO.le(output,value,width); }
    private static IOException broken() { return new IOException("Пошкоджена структура ZIP."); }
    private static final class Counter extends OutputStream {
        final OutputStream output; long count;
        Counter(OutputStream output) { this.output = output; }
        public void write(int value) throws IOException { output.write(value); count++; }
        public void write(byte[] data,int offset,int length) throws IOException { output.write(data,offset,length); count += length; }
        public void close() throws IOException { output.close(); }
    }
}
