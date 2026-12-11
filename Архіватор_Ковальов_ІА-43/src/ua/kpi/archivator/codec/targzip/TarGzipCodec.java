package ua.kpi.archivator.codec.targzip;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveIO;
import ua.kpi.archivator.codec.Deflate;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

public final class TarGzipCodec implements ArchiveCodec {
    public void pack(Path source, Path archive, CompressionStrategy compression) throws IOException {
        Path tar = Files.createTempFile(archive.getParent(), ".tar-data-", ".tmp");
        try {
            TarArchive.write(source,tar);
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
            TarArchive.read(tar,destination);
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

    private static IOException broken(String message) { return new IOException(message); }
}
