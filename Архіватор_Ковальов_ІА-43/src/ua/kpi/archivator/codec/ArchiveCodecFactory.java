package ua.kpi.archivator.codec;

import ua.kpi.archivator.codec.ace.AceCodec;
import ua.kpi.archivator.codec.rar.RarCodec;
import ua.kpi.archivator.codec.targzip.TarGzipCodec;
import ua.kpi.archivator.codec.zip.ZipCodec;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

public abstract class ArchiveCodecFactory {
    protected abstract ArchiveCodec createCodec();

    public static ArchiveCodec from(Path archive) throws IOException {
        String name = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        ArchiveCodecFactory factory;
        if (name.endsWith(".tar.gz")) factory = new DeflateFactory(Kind.TAR_GZ);
        else if (name.endsWith(".zip")) factory = new DeflateFactory(Kind.ZIP);
        else if (name.endsWith(".rar")) factory = new RarFactory();
        else if (name.endsWith(".ace")) factory = new AceFactory();
        else throw new IOException("Підтримувані розширення: .zip, .tar.gz, .rar, .ace");
        return factory.createCodec();
    }

    private enum Kind { ZIP, TAR_GZ }

    private static final class DeflateFactory extends ArchiveCodecFactory {
        private final Kind kind;
        DeflateFactory(Kind kind) { this.kind = kind; }
        @Override protected ArchiveCodec createCodec() {
            return kind == Kind.ZIP ? new ZipCodec() : new TarGzipCodec();
        }
    }

    private static final class RarFactory extends ArchiveCodecFactory {
        @Override protected ArchiveCodec createCodec() { return new RarCodec(); }
    }
    private static final class AceFactory extends ArchiveCodecFactory {
        @Override protected ArchiveCodec createCodec() { return new AceCodec(); }
    }
}
