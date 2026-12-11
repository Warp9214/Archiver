package ua.kpi.archivator;

import java.io.IOException;
import java.nio.file.Path;

interface ArchiveCodec {
    void unpack(Path archive, Path destination) throws IOException;
    void pack(Path source, Path archive, CompressionStrategy compression) throws IOException;
    void test(Path archive) throws IOException;

    enum CompressionStrategy {
        FAST("Швидкий") { int searchDepth() { return 4; } },
        NORMAL("Звичайний") { int searchDepth() { return 32; } },
        MAXIMUM("Максимальний") { int searchDepth() { return 256; } };
        final String label;
        CompressionStrategy(String label) { this.label = label; }
        abstract int searchDepth();
        public String toString() { return label; }
    }
}
