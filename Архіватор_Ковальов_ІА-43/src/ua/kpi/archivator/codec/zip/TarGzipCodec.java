package ua.kpi.archivator.codec.zip;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveIO;
import ua.kpi.archivator.codec.Deflate;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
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
import java.util.zip.CheckedOutputStream;

public final class TarGzipCodec implements ArchiveCodec {
    public void pack(Path source, Path archive, CompressionStrategy compression) throws IOException {
        Path tar = Files.createTempFile(archive.getParent(), ".tar-data-", ".tmp");
        try {
            writeTar(source,tar);
            CRC32 crc = new CRC32();
            try (InputStream input = new CheckedInputStream(new BufferedInputStream(Files.newInputStream(tar)),crc);
                 OutputStream output = new BufferedOutputStream(Files.newOutputStream(archive))) {
                output.write(new byte[]{0x1f,(byte)0x8b,8,0,0,0,0,0,0,(byte)255});
                Deflate.compress(input,output,compression);
                ArchiveIO.le(output,crc.getValue(),4); ArchiveIO.le(output,Files.size(tar),4);
            }
        } finally { Files.deleteIfExists(tar); }
    }
    public void unpack(Path archive, Path destination) throws IOException { read(archive,destination); }
    public void test(Path archive) throws IOException { read(archive,null); }
    private static void read(Path archive, Path destination) throws IOException {
        Path tar = Files.createTempFile("archivator-tar-", ".tmp");
        try {
            expandGzip(archive,tar);
            readTar(tar,destination);
        } catch (RuntimeException failure) {
            throw new IOException("Пошкоджені метадані TAR/GZIP.",failure);
        } finally { Files.deleteIfExists(tar); }
    }
    private static void expandGzip(Path archive, Path destination) throws IOException {
        try (PushbackInputStream input = new PushbackInputStream(new BufferedInputStream(Files.newInputStream(archive)),1);
             OutputStream output = new BufferedOutputStream(Files.newOutputStream(destination))) {
            boolean found = false;
            for (;;) {
                int first = input.read();
                if (first < 0) { if (!found) throw broken("Порожній GZIP."); break; }
                if (found && first == 0) {
                    while ((first = input.read()) == 0) { }
                    if (first < 0) break;
                    throw broken("Зайві дані після GZIP.");
                }
                input.unread(first);
                CRC32 headerCrc = new CRC32();
                CheckedInputStream header = new CheckedInputStream(input,headerCrc);
                if (ArchiveIO.le(header,2) != 0x8b1f || ArchiveIO.byteValue(header) != 8) throw broken("Невірний заголовок GZIP.");
                int flags = ArchiveIO.byteValue(header);
                if ((flags&0xe0) != 0) throw broken("Невідомі прапорці GZIP.");
                ArchiveIO.bytes(header,6);
                if ((flags&4) != 0) ArchiveIO.bytes(header,(int)ArchiveIO.le(header,2));
                if ((flags&8) != 0) zeroTerminated(header);
                if ((flags&16) != 0) zeroTerminated(header);
                if ((flags&2) != 0 && (headerCrc.getValue()&65535) != ArchiveIO.le(input,2)) throw broken("CRC заголовка GZIP не збігається.");
                CRC32 crc = new CRC32();
                long size = Deflate.expand(input,new CheckedOutputStream(output,crc),Long.MAX_VALUE);
                if (ArchiveIO.le(input,4) != crc.getValue() || ArchiveIO.le(input,4) != (size&0xffffffffL))
                    throw broken("Пошкоджено GZIP: CRC32 або довжина не збігається.");
                found = true;
            }
        }
    }
    private static void zeroTerminated(InputStream input) throws IOException {
        for (int n = 0; n < 1024*1024; n++) if (ArchiveIO.byteValue(input) == 0) return;
        throw broken("Надто довгий заголовок GZIP.");
    }

    private static void writeTar(Path source, Path destination) throws IOException {
        try (var walk = Files.walk(source); OutputStream output = new BufferedOutputStream(Files.newOutputStream(destination))) {
            int number = 0;
            for (Path path : walk.filter(p -> !p.equals(source)).sorted().toList()) {
                if (Files.isSymbolicLink(path)) throw broken("Посилання в TAR не підтримуються: "+path);
                boolean directory = Files.isDirectory(path);
                String name = source.relativize(path).toString().replace('\\','/')+(directory ? "/" : "");
                long size = directory ? 0 : Files.size(path), seconds = Files.getLastModifiedTime(path).toInstant().getEpochSecond();
                Map<String,String> pax = new java.util.LinkedHashMap<>();
                String storedName = name;
                if (!fitsName(name)) { pax.put("path",name); storedName = "entry-"+number; }
                if (seconds < 0 || seconds > 077777777777L) pax.put("mtime",Long.toString(seconds));
                if (size > 077777777777L) pax.put("size",Long.toString(size));
                if (!pax.isEmpty()) {
                    ByteArrayOutputStream data = new ByteArrayOutputStream();
                    for (var item : pax.entrySet()) {
                        String value = item.getKey()+"="+item.getValue()+"\n";
                        int body = value.getBytes(StandardCharsets.UTF_8).length, length = body+2;
                        while (length != body+Integer.toString(length).length()+1) length = body+Integer.toString(length).length()+1;
                        data.write((length+" "+value).getBytes(StandardCharsets.UTF_8));
                    }
                    output.write(header("PaxHeaders/entry-"+number,data.size(),Math.max(0,seconds),'x'));
                    data.writeTo(output); padding(output,data.size());
                }
                output.write(header(storedName,size > 077777777777L ? 0 : size,seconds < 0 || seconds > 077777777777L ? 0 : seconds,directory ? '5' : '0'));
                if (!directory) try (InputStream input = new BufferedInputStream(Files.newInputStream(path))) {
                    ArchiveIO.copy(input,output,size);
                    if (input.read() != -1) throw broken("Джерело змінилося під час створення TAR.");
                }
                padding(output,size); number++;
            }
            output.write(new byte[1024]);
        }
    }
    private static boolean fitsName(String value) {
        if (value.getBytes(StandardCharsets.UTF_8).length <= 100) return true;
        return splitName(value) >= 0;
    }
    private static int splitName(String value) {
        for (int pos = value.length()-1; pos > 0; pos--) if (value.charAt(pos) == '/' && pos < value.length()-1
                && value.substring(0,pos).getBytes(StandardCharsets.UTF_8).length <= 155
                && value.substring(pos+1).getBytes(StandardCharsets.UTF_8).length <= 100) return pos;
        return -1;
    }
    private static byte[] header(String name,long size,long seconds,char type) throws IOException {
        byte[] header = new byte[512];
        if (name.getBytes(StandardCharsets.UTF_8).length <= 100) string(header,0,100,name);
        else {
            int split = splitName(name);
            if (split < 0) throw broken("Надто довге ім’я TAR.");
            string(header,0,100,name.substring(split+1)); string(header,345,155,name.substring(0,split));
        }
        number(header,100,8,type == '5' ? 0755 : 0644); number(header,108,8,0); number(header,116,8,0);
        number(header,124,12,size); number(header,136,12,seconds); Arrays.fill(header,148,156,(byte)' ');
        header[156] = (byte)type; string(header,257,6,"ustar"); string(header,263,2,"00");
        long checksum = 0; for (byte value : header) checksum += value&255;
        String encoded = String.format(java.util.Locale.ROOT,"%06o",checksum);
        string(header,148,6,encoded); header[154] = 0; header[155] = ' ';
        return header;
    }
    private static void string(byte[] data,int offset,int width,String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > width) throw broken("Надто довге поле TAR.");
        System.arraycopy(bytes,0,data,offset,bytes.length);
    }
    private static void number(byte[] data,int offset,int width,long value) throws IOException {
        if (value < 0) throw broken("Некоректне числове поле TAR.");
        String encoded = Long.toOctalString(value);
        if (encoded.length() > width-1) throw broken("Надто велике числове поле TAR.");
        Arrays.fill(data,offset,offset+width-1,(byte)'0');
        string(data,offset+width-1-encoded.length(),encoded.length(),encoded);
    }
    private static void padding(OutputStream output,long size) throws IOException { output.write(new byte[(int)((512-size%512)%512)]); }

    private static void readTar(Path archive,Path destination) throws IOException {
        Map<String,String> global = new HashMap<>(), local = new HashMap<>();
        Map<Path,Instant> dates = new HashMap<>(); Set<Path> names = new HashSet<>();
        Path base = destination == null ? Path.of(System.getProperty("java.io.tmpdir"),"tar-validation") : destination;
        try (InputStream input = new BufferedInputStream(Files.newInputStream(archive))) {
            for (;;) {
                byte[] header = ArchiveIO.bytes(input,512);
                if (zero(header)) {
                    byte[] second = ArchiveIO.bytes(input,512);
                    if (!zero(second)) throw broken("Пошкоджений кінець TAR.");
                    for (int value; (value = input.read()) >= 0;) if (value != 0) throw broken("Зайві дані після TAR.");
                    break;
                }
                long sum = 0, signed = 0;
                for (int n = 0; n < header.length; n++) {
                    int value = n >= 148 && n < 156 ? 32 : header[n]&255;
                    sum += value; signed += n >= 148 && n < 156 ? 32 : header[n];
                }
                long expected = numeric(header,148,8);
                if (sum != expected && signed != expected) throw broken("CRC заголовка TAR не збігається.");
                char type = (char)header[156];
                long size = numeric(header,124,12), mtime = numeric(header,136,12);
                if (size < 0) throw broken("Некоректний розмір TAR.");
                String name = text(header,0,100), prefix = text(header,345,155);
                if (!prefix.isEmpty() && text(header,257,6).startsWith("ustar")) name = prefix+"/"+name;
                if (type == 'x' || type == 'g' || type == 'L') {
                    if (size > 16*1024*1024) throw broken("Надто великий додатковий заголовок TAR.");
                    byte[] data = ArchiveIO.bytes(input,(int)size); input.skipNBytes((512-size%512)%512);
                    if (type == 'L') local.put("path",text(data,0,data.length));
                    else parsePax(data,type == 'g' ? global : local);
                    continue;
                }
                Map<String,String> values = new HashMap<>(global); values.putAll(local); local.clear();
                name = values.getOrDefault("path",name);
                try {
                    size = values.containsKey("size") ? Long.parseLong(values.get("size")) : size;
                    mtime = values.containsKey("mtime") ? new java.math.BigDecimal(values.get("mtime"))
                            .setScale(0,java.math.RoundingMode.FLOOR).longValueExact() : mtime;
                } catch (RuntimeException failure) { throw broken("Некоректні числові поля PAX."); }
                if (size < 0) throw broken("Некоректний розмір TAR.");
                if ((name.equals(".") || name.equals("./")) && type == '5' && size == 0) continue;
                Path path = ArchiveIO.target(base,name);
                if (!names.add(path)) throw broken("TAR містить повторюваний шлях: "+name);
                boolean directory = type == '5';
                if (!directory && type != 0 && type != '0' && type != '7')
                    throw broken("Тип елемента TAR не підтримується (посилання чи спеціальний файл): "+name);
                if (directory && size != 0) throw broken("Тека TAR має непорожній потік даних.");
                if (destination != null) {
                    if (directory) Files.createDirectories(path); else Files.createDirectories(path.getParent());
                }
                try (OutputStream output = destination != null && !directory
                        ? new BufferedOutputStream(Files.newOutputStream(path)) : OutputStream.nullOutputStream()) {
                    ArchiveIO.copy(input,output,size);
                }
                input.skipNBytes((512-size%512)%512);
                if (destination != null) dates.put(path,Instant.ofEpochSecond(mtime));
            }
        }
        if (destination != null) ArchiveIO.restoreDates(dates);
    }
    private static boolean zero(byte[] data) { for (byte value : data) if (value != 0) return false; return true; }
    private static String text(byte[] data,int offset,int length) {
        int end = offset;
        while (end < offset+length && data[end] != 0) end++;
        return new String(data,offset,end-offset,StandardCharsets.UTF_8);
    }
    private static long numeric(byte[] data,int offset,int width) throws IOException {
        if ((data[offset]&128) != 0) {
            if ((data[offset]&64) != 0) throw broken("Від’ємне числове поле TAR не підтримується.");
            long value = data[offset]&127;
            for (int n = 1; n < width; n++) {
                if (value > (Long.MAX_VALUE >>> 8)) throw broken("Переповнення числового поля TAR.");
                value = (value << 8) | (data[offset+n]&255);
            }
            return value;
        }
        String value = text(data,offset,width).trim();
        try { return value.isEmpty() ? 0 : Long.parseLong(value,8); }
        catch (NumberFormatException failure) { throw broken("Некоректне числове поле TAR."); }
    }
    private static void parsePax(byte[] data,Map<String,String> values) throws IOException {
        for (int pos = 0; pos < data.length;) {
            int space = pos; while (space < data.length && data[space] != ' ') space++;
            if (space == data.length) throw broken("Пошкоджений заголовок PAX.");
            int length;
            try { length = Integer.parseInt(new String(data,pos,space-pos,StandardCharsets.US_ASCII)); }
            catch (NumberFormatException failure) { throw broken("Пошкоджена довжина PAX."); }
            if (length <= space-pos+2 || length > data.length-pos || data[pos+length-1] != '\n') throw broken("Пошкоджений запис PAX.");
            String value = new String(data,space+1,pos+length-space-2,StandardCharsets.UTF_8);
            int equals = value.indexOf('=');
            if (equals <= 0) throw broken("Пошкоджене поле PAX.");
            values.put(value.substring(0,equals),value.substring(equals+1)); pos += length;
        }
    }
    private static IOException broken(String message) { return new IOException(message); }
}
