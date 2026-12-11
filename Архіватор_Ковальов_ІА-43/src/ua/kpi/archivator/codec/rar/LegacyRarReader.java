package ua.kpi.archivator.codec.rar;

import ua.kpi.archivator.codec.ArchiveIO;

import com.github.junrar.Archive;
import com.github.junrar.ArchiveOptions;
import com.github.junrar.exception.RarException;
import com.github.junrar.rarfile.FileHeader;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

final class LegacyRarReader {
    private LegacyRarReader() { }
    static void read(Path source,Path destination) throws IOException {
        Path base = destination == null ? Path.of(System.getProperty("java.io.tmpdir"),"legacy-rar-validation") : destination;
        Map<Path,Instant> dates = new HashMap<>(); Set<Path> names = new HashSet<>();
        try (Archive archive = new Archive(source.toFile(),ArchiveOptions.builder().maxDictionarySize(256L*1024*1024).build())) {
            if (archive.isEncrypted()) throw new IOException("Зашифровані RAR не підтримуються.");
            if (archive.getMainHeader() == null || archive.getMainHeader().isMultiVolume())
                throw new IOException("Багатотомні або пошкоджені RAR не підтримуються.");
            for (FileHeader header : archive.getFileHeaders()) {
                if (header.isEncrypted() || header.isSplitBefore() || header.isSplitAfter())
                    throw new IOException("Зашифровані або багатотомні RAR не підтримуються.");
                if (header.getHostOS() != null && header.getHostOS().name().equalsIgnoreCase("unix")
                        && (header.getFileAttr()&0xf000) == 0xa000)
                    throw new IOException("Посилання в RAR не підтримуються.");
                Path path = ArchiveIO.target(base,header.getFileName());
                if (!names.add(path)) throw new IOException("RAR містить повторюваний шлях: "+header.getFileName());
                long expected = header.getFullUnpackSize();
                if (expected < 0) throw new IOException("Некоректний розмір старого RAR.");
                if (header.isDirectory()) { if (destination != null) Files.createDirectories(path); }
                else {
                    if (destination != null) Files.createDirectories(path.getParent());
                    try (OutputStream file = destination == null ? OutputStream.nullOutputStream()
                            : new BufferedOutputStream(Files.newOutputStream(path))) {
                        VerifiedOutput output = new VerifiedOutput(file,expected);
                        archive.extractFile(header,output);
                        if (output.count != expected || header.hasFileCrc() && output.crc.getValue() != (header.getFileCRC()&0xffffffffL))
                            throw new IOException("Пошкоджено старий RAR: розмір або CRC32 не збігається.");
                    }
                }
                if (destination != null) dates.put(path,header.getLastModifiedTime() == null ? Instant.EPOCH : header.getLastModifiedTime().toInstant());
            }
        } catch (RarException | RuntimeException failure) { throw new IOException("Не вдалося прочитати старий RAR: "+failure.getClass().getSimpleName(),failure); }
        if (destination != null) ArchiveIO.restoreDates(dates);
    }
    private static final class VerifiedOutput extends OutputStream {
        final OutputStream output; final long limit; final CRC32 crc = new CRC32(); long count;
        VerifiedOutput(OutputStream output,long limit) { this.output = output; this.limit = limit; }
        public void write(int value) throws IOException {
            if (count >= limit) throw new IOException("RAR перевищив оголошений розмір елемента.");
            output.write(value); crc.update(value); count++;
        }
        public void write(byte[] data,int offset,int length) throws IOException {
            if (length > limit-count) throw new IOException("RAR перевищив оголошений розмір елемента.");
            output.write(data,offset,length); crc.update(data,offset,length); count += length;
        }
    }
}
