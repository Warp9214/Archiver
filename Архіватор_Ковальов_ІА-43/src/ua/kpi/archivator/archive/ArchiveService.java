package ua.kpi.archivator.archive;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveCodecFactory;
import ua.kpi.archivator.codec.ArchiveIO;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

public final class ArchiveService implements AutoCloseable {
    private Path archive;
    private Path stage;
    private ArchiveCodec codec;
    private ArchiveCodec.CompressionStrategy compression = ArchiveCodec.CompressionStrategy.NORMAL;

    public void setCompression(ArchiveCodec.CompressionStrategy compression) { this.compression = compression; }
    public Path archive() { return archive; }

    public void open(Path file) throws IOException {
        Path absolute = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(absolute)) throw new IOException("Файл архіву не знайдено.");
        ArchiveCodec next = ArchiveCodecFactory.from(absolute);
        Path nextStage = Files.createTempDirectory("archivator-");
        try { next.unpack(absolute, nextStage); }
        catch (IOException e) { deleteTree(nextStage); throw e; }
        close();
        archive = absolute;
        codec = next;
        stage = nextStage;
    }

    public void create(Path file) throws IOException {
        createWithFiles(file, List.of());
    }

    public void createWithFiles(Path file, List<Path> sources) throws IOException {
        Path absolute = file.toAbsolutePath().normalize();
        ArchiveCodec next = ArchiveCodecFactory.from(absolute);
        if (Files.exists(absolute)) throw new IOException("Файл уже існує. Оберіть іншу назву.");
        Path parent = absolute.getParent();
        Files.createDirectories(parent);
        Path empty = Files.createTempDirectory("archivator-new-");
        try {
            for (Path source : sources) {
                if (!Files.exists(source) || Files.isSymbolicLink(source))
                    throw new IOException("Недоступний файл або посилання: " + source);
                copyTree(source, empty.resolve(source.getFileName()));
            }
            writeNewArchive(next, empty, absolute);
        } finally {
            deleteTree(empty);
        }
        open(absolute);
    }

    public List<ArchiveItem> entries() throws IOException {
        requireOpen();
        List<ArchiveItem> items = new ArrayList<>();
        try (var walk = Files.walk(stage)) {
            for (Path path : walk.filter(p -> !p.equals(stage)).sorted().toList()) {
                Path relative = stage.relativize(path);
                Instant modified = Files.getLastModifiedTime(path).toInstant();
                if (Files.isDirectory(path)) items.add(new ArchiveItem.FolderItem(path.getFileName().toString(), relative, modified));
                else items.add(new ArchiveItem.FileItem(path.getFileName().toString(), relative, modified, Files.size(path)));
            }
        }
        return items;
    }

    public void add(List<Path> files) throws IOException {
        add(files, Path.of(""));
    }

    public void add(List<Path> files, Path relativeDirectory) throws IOException {
        requireOpen();
        Path directory = stage.resolve(relativeDirectory).normalize();
        if (!directory.startsWith(stage) || !Files.isDirectory(directory) || Files.isSymbolicLink(directory)
                || !directory.toRealPath().startsWith(stage.toRealPath()))
            throw new IOException("Не знайдено теку призначення в архіві.");
        mutate(() -> {
            for (Path source : files) {
                if (!Files.exists(source) || Files.isSymbolicLink(source)) throw new IOException("Недоступний файл або посилання: " + source);
                copyTree(source, directory.resolve(source.getFileName()));
            }
        });
    }

    public void remove(List<Path> paths) throws IOException {
        requireOpen();
        mutate(() -> {
            for (Path relative : paths) if (Files.exists(stage.resolve(relative))) deleteTree(resolveEntry(relative));
        });
    }

    public Path saveAsZip(Path destination) throws IOException {
        requireOpen();
        Path target = destination.toAbsolutePath().normalize();
        if (!target.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".zip"))
            throw new IOException("Назва копії має закінчуватися на .zip.");
        if (Files.exists(target)) throw new IOException("Файл уже існує. Оберіть іншу назву.");
        Files.createDirectories(target.getParent());
        writeNewArchive(ArchiveCodecFactory.from(target), stage, target);
        return target;
    }

    private void writeNewArchive(ArchiveCodec writer, Path source, Path target) throws IOException {
        Path workspace = Files.createTempDirectory(target.getParent(), ".archivator-");
        try {
            Path temporary = workspace.resolve(target.getFileName());
            writer.pack(source, temporary, compression);
            writer.test(temporary);
            Files.move(temporary, target);
        } finally {
            deleteTree(workspace);
        }
    }

    public void setModified(Path relative, Instant instant) throws IOException {
        requireOpen();
        mutate(() -> Files.setLastModifiedTime(resolveEntry(relative), FileTime.from(instant)));
    }

    public void rename(Path relative, String name) throws IOException {
        requireOpen();
        ArchiveIO.validateName(name);
        Path source = resolveEntry(relative);
        if (source.getFileName().toString().equals(name)) return;
        Path target = source.resolveSibling(name);
        boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        if (exists && (!source.getFileName().toString().equalsIgnoreCase(name) || !Files.isSameFile(source, target)))
            throw new IOException("Елемент із такою назвою вже існує.");
        mutate(() -> {
            if (exists) {
                Path holding = Files.createTempDirectory(source.getParent(), ".rename-");
                Path intermediate = holding.resolve(source.getFileName());
                Files.move(source, intermediate);
                Files.move(intermediate, target);
                Files.delete(holding);
            } else Files.move(source, target);
        });
    }

    public void extract(Path destination) throws IOException {
        requireOpen();
        Path target = destination.toAbsolutePath().normalize();
        if (target.startsWith(stage)) throw new IOException("Оберіть іншу теку призначення.");
        Files.createDirectories(target);
        target = target.toRealPath();
        Path realArchive = archive.toRealPath();
        if (realArchive.startsWith(target) && Files.exists(stage.resolve(target.relativize(realArchive))))
            throw new IOException("Оберіть теку, в якій розпакування не перезапише відкритий архів.");
        try (var files = Files.list(stage)) {
            for (Path path : files.toList()) copyTree(path, target.resolve(path.getFileName()));
        }
    }

    public void test() throws IOException { requireOpen(); codec.test(archive); }

    public String checksum() throws IOException { requireOpen(); return sha256(archive); }

    public boolean checkChecksum(String expected) throws IOException {
        validateChecksum(expected);
        return checksum().equalsIgnoreCase(expected);
    }

    public String checksumOrCompute(String expected) throws IOException {
        String actual = checksum();
        if (!expected.isBlank()) {
            validateChecksum(expected);
            if (!actual.equalsIgnoreCase(expected))
                throw new IOException("SHA-256 не збігається. Обчислено: " + actual);
        }
        return actual;
    }

    private static void validateChecksum(String expected) throws IOException {
        if (!expected.matches("(?i)[0-9a-f]{64}"))
            throw new IOException("Введіть SHA-256: 64 шістнадцяткові символи.");
    }

    public List<Path> split(long partBytes) throws IOException {
        requireOpen();
        if (partBytes < 1024) throw new IOException("Розмір частини має бути не менше 1 КіБ.");
        List<Path> parts = new ArrayList<>();
        Path manifest = Path.of(archive + ".parts.txt");
        if (Files.exists(manifest)) throw new IOException("Файл опису частин уже існує.");
        long total = Files.size(archive);
        long needed = total == 0 ? 1 : 1 + (total - 1) / partBytes;
        if (needed > 9999) throw new IOException("Забагато частин. Збільште їхній розмір.");
        int count = (int) needed;
        for (int n = 1; n <= count; n++)
            if (Files.exists(Path.of(archive + String.format(java.util.Locale.ROOT, ".part%04d", n))))
                throw new IOException("Файли частин уже існують.");
        try (InputStream in = Files.newInputStream(archive)) {
            for (int n = 1; n <= count; n++) {
                Path part = Path.of(archive + String.format(java.util.Locale.ROOT, ".part%04d", n));
                try (OutputStream out = Files.newOutputStream(part, StandardOpenOption.CREATE_NEW)) {
                    parts.add(part);
                    long remaining = partBytes;
                    byte[] buffer = new byte[64 * 1024];
                    while (remaining > 0) {
                        int read = in.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                        if (read < 0) break;
                        out.write(buffer, 0, read);
                        remaining -= read;
                    }
                }
            }
            try (OutputStream out = Files.newOutputStream(manifest, StandardOpenOption.CREATE_NEW)) {
                parts.add(manifest);
                String description = "ARCHIVATOR-PARTS-1\n" + archive.getFileName() + "\n"
                        + total + "\n" + count + "\n" + checksum() + "\n";
                out.write(description.getBytes(StandardCharsets.UTF_8));
            }
            return parts;
        } catch (IOException e) {
            for (Path part : parts) Files.deleteIfExists(part);
            throw e;
        }
    }

    public static Path join(Path manifest, Path destination) throws IOException {
        List<String> lines = Files.readAllLines(manifest, StandardCharsets.UTF_8);
        if (lines.size() < 5 || !lines.get(0).equals("ARCHIVATOR-PARTS-1")) throw new IOException("Невірний опис частин.");
        String name = lines.get(1);
        if (!Path.of(name).getFileName().toString().equals(name)) throw new IOException("Невірне ім'я архіву.");
        long size;
        int count;
        try { size = Long.parseLong(lines.get(2)); count = Integer.parseInt(lines.get(3)); }
        catch (NumberFormatException e) { throw new IOException("Пошкоджений опис частин.", e); }
        if (size < 0 || count < 1 || count > 9999 || !lines.get(4).matches("(?i)[0-9a-f]{64}"))
            throw new IOException("Пошкоджений опис частин.");
        Path base = manifest.resolveSibling(name);
        Path output = destination.resolve(name).toAbsolutePath().normalize();
        if (Files.exists(output)) throw new IOException("Цільовий архів уже існує.");
        Files.createDirectories(output.getParent());
        Path temporary = Files.createTempFile(output.getParent(), ".join-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temporary)) {
                for (int n = 1; n <= count; n++) {
                    Path part = Path.of(base + String.format(java.util.Locale.ROOT, ".part%04d", n));
                    if (!Files.isRegularFile(part)) throw new IOException("Бракує частини: " + part.getFileName());
                    Files.copy(part, out);
                }
            }
            if (Files.size(temporary) != size || !sha256(temporary).equalsIgnoreCase(lines.get(4)))
                throw new IOException("Зібраний файл не пройшов перевірку SHA-256.");
            Files.move(temporary, output);
            return output;
        } finally { Files.deleteIfExists(temporary); }
    }

    private void save() throws IOException {
        Path temporary = Files.createTempFile(archive.getParent(), ".archivator-", "-" + archive.getFileName());
        try {
            Files.delete(temporary);
            codec.pack(stage, temporary, compression);
            codec.test(temporary);
            try { Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private interface Operation { void execute() throws IOException; }
    private void mutate(Operation operation) throws IOException {
        try { operation.execute(); save(); }
        catch (IOException e) {
            try { open(archive); } catch (IOException restore) { e.addSuppressed(restore); }
            throw e;
        }
    }

    private Path resolveEntry(Path relative) throws IOException {
        Path result = stage.resolve(relative).normalize();
        if (result.equals(stage) || !result.startsWith(stage) || !Files.exists(result, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Не знайдено елемент архіву.");
        return result;
    }

    private void requireOpen() throws IOException { if (archive == null) throw new IOException("Спочатку відкрийте архів."); }
    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(dir)) throw new IOException("Посилання в теці не підтримуються: " + dir);
                Path target = to.resolve(from.relativize(dir));
                if (Files.isSymbolicLink(target)) throw new IOException("Тека призначення є посиланням: " + target);
                Files.createDirectories(target);
                return FileVisitResult.CONTINUE;
            }
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.setLastModifiedTime(to.resolve(from.relativize(dir)), Files.getLastModifiedTime(dir));
                return FileVisitResult.CONTINUE;
            }
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink()) throw new IOException("Посилання не підтримуються: " + file);
                Path target = to.resolve(from.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    public static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    @Override public void close() throws IOException {
        Path previous = stage;
        stage = null; archive = null; codec = null;
        deleteTree(previous);
    }
}
