package ua.kpi.archivator.codec;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.Map;

public final class ArchiveIO {
    public static void validateName(String name) throws IOException {
        if (name.isBlank() || name.endsWith(".") || name.endsWith(" ")
                || name.chars().anyMatch(c -> c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0)
                || name.matches("(?i)(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|COM[1-9¹²³]|LPT[1-9¹²³]) *(\\..*)?"))
            throw new IOException("Введіть допустиму назву файла або теки без шляху.");
    }
    private ArchiveIO() { }
    public static int byteValue(InputStream input) throws IOException {
        int value = input.read();
        if (value < 0) throw new EOFException("Обрізаний архів.");
        return value;
    }
    public static long le(InputStream input, int width) throws IOException {
        long value = 0;
        for (int n = 0; n < width; n++) value |= (long)byteValue(input) << (8*n);
        return value;
    }
    public static long le(byte[] data, int offset, int width) throws IOException {
        if (offset < 0 || width < 0 || offset > data.length-width) throw new IOException("Пошкоджений заголовок архіву.");
        long value = 0;
        for (int n = 0; n < width; n++) value |= (long)(data[offset+n]&255) << (8*n);
        return value;
    }
    public static void le(OutputStream output, long value, int width) throws IOException {
        for (int n = 0; n < width; n++) output.write((int)(value >>> (8*n))&255);
    }
    public static byte[] bytes(InputStream input, int length) throws IOException {
        if (length < 0) throw new IOException("Пошкоджений розмір заголовка.");
        byte[] data = input.readNBytes(length);
        if (data.length != length) throw new EOFException("Обрізаний архів.");
        return data;
    }
    public static long copy(InputStream input, OutputStream output, long length) throws IOException {
        byte[] data = new byte[65536];
        long left = length;
        while (left > 0) {
            int count = input.read(data, 0, (int)Math.min(left,data.length));
            if (count < 0) throw new EOFException("Обрізані дані архіву.");
            if (count == 0) continue;
            output.write(data,0,count); left -= count;
        }
        return length;
    }
    public static Path target(Path directory, String name) throws IOException {
        String portable = name.replace('\\','/');
        if (portable.isEmpty() || portable.startsWith("/") || portable.indexOf(':') >= 0 || portable.indexOf('\0') >= 0)
            throw new IOException("Небезпечне ім’я елемента архіву: " + name);
        for (String component : portable.split("/")) {
            if (component.equals(".")) continue;
            String stem = component.split("\\.",2)[0].toUpperCase(java.util.Locale.ROOT);
            if (component.isEmpty() || component.equals("..") || component.endsWith(" ") || component.endsWith(".")
                    || component.chars().anyMatch(ch -> ch < 32 || "<>\"|?*".indexOf(ch) >= 0)
                    || java.util.Set.of("CON","PRN","AUX","NUL").contains(stem)
                    || stem.matches("(?:COM|LPT)[1-9¹²³]"))
                throw new IOException("Неприпустиме ім’я елемента архіву: " + name);
        }
        try {
            Path relative = Path.of(portable);
            Path base = directory.toAbsolutePath().normalize(), target = base.resolve(relative).normalize();
            if (target.equals(base) || !target.startsWith(base)) throw new IOException("Елемент виходить за теку розпакування: " + name);
            for (Path part = target; part != null && part.startsWith(base); part = part.getParent())
                if (Files.isSymbolicLink(part)) throw new IOException("Посилання в теці призначення не підтримуються: " + part);
            return target;
        } catch (InvalidPathException failure) { throw new IOException("Неприпустиме ім’я елемента архіву: " + name, failure); }
    }
    public static void restoreDates(Map<Path,Instant> dates) throws IOException {
        for (Path path : dates.keySet().stream().sorted(Comparator.comparingInt(Path::getNameCount).reversed()).toList())
            Files.setLastModifiedTime(path, FileTime.from(dates.get(path)));
    }
    public static long dosTime(Instant instant) {
        LocalDateTime time = LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
        int year = Math.max(1980, Math.min(2107,time.getYear()));
        return ((long)(year-1980)<<25) | ((long)time.getMonthValue()<<21) | ((long)time.getDayOfMonth()<<16)
                | ((long)time.getHour()<<11) | ((long)time.getMinute()<<5) | time.getSecond()/2;
    }
    public static Instant fromDos(long value) throws IOException {
        try {
            if (value == 0) return Instant.EPOCH;
            return LocalDateTime.of((int)(value>>>25)+1980, (int)(value>>>21)&15, (int)(value>>>16)&31,
                    (int)(value>>>11)&31, (int)(value>>>5)&63, (int)(value&31)*2).atZone(ZoneId.systemDefault()).toInstant();
        } catch (RuntimeException failure) { throw new IOException("Некоректна дата в архіві.", failure); }
    }
    public static final class Limited extends InputStream {
        private final InputStream input;
        private long left;
        public Limited(InputStream input, long length) throws IOException {
            if (length < 0) throw new IOException("Некоректний розмір даних архіву.");
            this.input = input; left = length;
        }
        public long remaining() { return left; }
        public int read() throws IOException {
            if (left == 0) return -1;
            int value = input.read();
            if (value < 0) throw new EOFException("Обрізані дані архіву.");
            left--; return value;
        }
        public int read(byte[] data, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (left == 0) return -1;
            int count = input.read(data, offset, (int)Math.min(left,length));
            if (count < 0) throw new EOFException("Обрізані дані архіву.");
            left -= count; return count;
        }
    }
}
