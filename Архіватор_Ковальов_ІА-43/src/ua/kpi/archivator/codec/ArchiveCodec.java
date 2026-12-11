package ua.kpi.archivator.codec;

import java.io.IOException;
import java.nio.file.Path;

public interface ArchiveCodec {
    void unpack(Path archive, Path destination) throws IOException;
    void pack(Path source, Path archive, CompressionStrategy compression) throws IOException;
    void test(Path archive) throws IOException;

    enum CompressionStrategy {
        FAST("Швидкий") { public int searchDepth() { return 4; } },
        NORMAL("Звичайний") { public int searchDepth() { return 32; } },
        MAXIMUM("Максимальний") { public int searchDepth() { return 256; } };
        final String label;
        CompressionStrategy(String label) { this.label = label; }
        public abstract int searchDepth();
        public String toString() { return label; }
    }
}
