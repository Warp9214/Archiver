package ua.kpi.archivator.archive;

import java.nio.file.Path;
import java.time.Instant;

public sealed interface ArchiveItem permits ArchiveItem.FileItem, ArchiveItem.FolderItem {
    String name();
    Path relativePath();
    Instant modified();
    void accept(Visitor visitor);

    interface Visitor {
        void visit(FileItem file);
        void visit(FolderItem folder);
    }

    record FileItem(String name, Path relativePath, Instant modified, long size) implements ArchiveItem {
        public void accept(Visitor visitor) { visitor.visit(this); }
    }

    record FolderItem(String name, Path relativePath, Instant modified) implements ArchiveItem {
        public void accept(Visitor visitor) { visitor.visit(this); }
    }

    final class Statistics implements Visitor {
        private int files;
        private int folders;
        private long bytes;
        public void visit(FileItem file) { files++; bytes += file.size(); }
        public void visit(FolderItem folder) { folders++; }
        public int files() { return files; }
        public int folders() { return folders; }
        public long bytes() { return bytes; }
    }
}
