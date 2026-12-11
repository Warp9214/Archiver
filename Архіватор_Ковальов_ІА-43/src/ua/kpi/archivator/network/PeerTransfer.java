package ua.kpi.archivator.network;

import ua.kpi.archivator.codec.ArchiveIO;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

public final class PeerTransfer {
    private static final String PROTOCOL = "ARCHIVATOR-2";
    private static final int BLOCK_BYTES = 64 * 1024;
    private static final int CONNECT_MILLIS = 10_000;
    public static final Options DEFAULT = new Options(0, 120);

    public record Options(long maxBytes, int idleSeconds) {
        public Options {
            if (maxBytes < 0 || idleSeconds < 1 || idleSeconds > 3600)
                throw new IllegalArgumentException("Час очікування має бути від 1 до 3600 секунд.");
        }
    }

    public record Receipt(Path file, long resumedAt) { }

    public static final class Control {
        private final Set<Closeable> active = new HashSet<>();
        private final BiConsumer<Long, Long> progress;
        private volatile boolean cancelled;
        private long lastReport;

        public Control(BiConsumer<Long, Long> progress) { this.progress = progress; }
        public Control() { this((done, total) -> { }); }

        synchronized void attach(Closeable resource) throws IOException {
            if (cancelled) {
                resource.close();
                check();
            }
            active.add(resource);
        }

        synchronized void detach(Closeable resource) { active.remove(resource); }

        public synchronized void cancel() {
            cancelled = true;
            for (Closeable resource : active) {
                try { resource.close(); } catch (IOException ignored) { }
            }
        }

        public boolean cancelled() { return cancelled; }

        void check() throws IOException {
            if (cancelled) throw new IOException("Передавання скасовано.");
        }

        void report(long done, long total) {
            long now = System.nanoTime();
            if (done == total || now - lastReport >= TimeUnit.MILLISECONDS.toNanos(200)) {
                lastReport = now;
                progress.accept(done, total);
            }
        }
    }

    private static final class Activity implements AutoCloseable {
        private final ScheduledExecutorService timer;
        private volatile long last = System.nanoTime();
        private volatile boolean expired;

        Activity(Socket socket, int timeoutSeconds) {
            long limit = TimeUnit.SECONDS.toNanos(timeoutSeconds);
            timer = Executors.newSingleThreadScheduledExecutor(task -> {
                Thread worker = new Thread(task, "archivator-transfer-timeout");
                worker.setDaemon(true);
                return worker;
            });
            timer.scheduleAtFixedRate(() -> {
                if (System.nanoTime() - last >= limit) {
                    expired = true;
                    try { socket.close(); } catch (IOException ignored) { }
                }
            }, 250, 250, TimeUnit.MILLISECONDS);
        }

        void mark() { last = System.nanoTime(); }
        @Override public void close() { timer.shutdownNow(); }
    }

    static void send(Path archive, String host, int port) throws IOException {
        send(archive, host, port, DEFAULT, new Control());
    }

    public static long send(Path archive, String host, int port, Options options, Control control) throws IOException {
        validatePort(port);
        if (host.isBlank()) throw new IOException("Вкажіть адресу одержувача.");
        try (FileChannel source = FileChannel.open(archive, StandardOpenOption.READ)) {
            long size = source.size();
            String hash = digestPrefix(source, size, control, null);
            return send(source, archive.getFileName().toString(), size, hash, host, port, options, control);
        }
    }

    private static long send(FileChannel source, String name, long size, String hash, String host, int port,
                             Options options, Control control) throws IOException {
        try (Socket socket = new Socket()) {
            control.attach(socket);
            try {
                try { socket.connect(new InetSocketAddress(host, port), CONNECT_MILLIS); }
                catch (IOException error) {
                    control.check();
                    throw new IOException("Не вдалося підключитися. Перевірте, чи одержувач очікує, та повторіть пошук.", error);
                }
                try (Activity activity = new Activity(socket, options.idleSeconds())) {
                    try {
                        return sendFile(source, name, size, hash, socket, control, activity);
                    } catch (IOException error) {
                        throw transferError(error, control, activity);
                    }
                }
            } finally { control.detach(socket); }
        }
    }

    private static long sendFile(FileChannel source, String name, long size, String hash, Socket socket,
                                 Control control, Activity activity) throws IOException {
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        DataInputStream in = new DataInputStream(socket.getInputStream());
        out.writeUTF(PROTOCOL);
        out.writeUTF(name);
        out.writeLong(size);
        out.writeUTF(hash);
        out.flush();
        expectOk(in);
        long offset = in.readLong();
        String prefix = in.readUTF();
        if (offset < 0 || offset > size || !validHash(prefix))
            throw new IOException("Некоректна позиція продовження.");
        activity.mark();
        if (offset > 0 && !digestPrefix(source, offset, control, activity).equals(prefix)) offset = 0;
        out.writeLong(offset);
        out.flush();
        expectOk(in);
        source.position(offset);
        byte[] block = new byte[BLOCK_BYTES];
        control.report(offset, size);
        activity.mark();
        for (long done = offset; done < size; ) {
            control.check();
            int count = source.read(ByteBuffer.wrap(block, 0, (int)Math.min(size - done, block.length)));
            if (count < 0) throw new IOException("Файл змінився під час передавання.");
            out.write(block, 0, count);
            activity.mark();
            done += count;
            control.report(done, size);
        }
        out.flush();
        expectOk(in);
        return offset;
    }

    static Path transferLocally(Path archive, Path destination) throws IOException {
        return transferLocally(archive, destination, DEFAULT, new Control()).file();
    }

    public static Receipt transferLocally(Path archive, Path destination, Options options, Control control) throws IOException {
        archive = archive.toAbsolutePath().normalize();
        long size;
        String hash;
        try (FileChannel source = FileChannel.open(archive, StandardOpenOption.READ)) {
            size = source.size();
            hash = digestPrefix(source, size, control, null);
        }
        try (ServerSocket server = new ServerSocket()) {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            Path java = Path.of(System.getProperty("java.home"), "bin", executable);
            control.check();
            Process sender = new ProcessBuilder(java.toString(), "-Djava.awt.headless=true",
                    "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"),
                    PeerTransfer.class.getName(), "--send-local", archive.toString(),
                    Integer.toString(server.getLocalPort()), Long.toString(size), hash,
                    Integer.toString(options.idleSeconds()))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            sender.onExit().thenAccept(process -> {
                if (process.exitValue() != 0) {
                    try { server.close(); } catch (IOException ignored) { }
                }
            });
            try {
                Receipt receipt = receiveOnce(server, destination, options, control);
                if (!sender.waitFor(10, TimeUnit.SECONDS) || sender.exitValue() != 0)
                    throw new IOException("Локальний вузол не підтвердив завершення передавання.");
                return receipt;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Локальне передавання перервано.", interrupted);
            } finally { if (sender.isAlive()) sender.destroyForcibly(); }
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 6 || !args[0].equals("--send-local"))
            throw new IOException("Некоректний виклик локального вузла.");
        Path archive = Path.of(args[1]);
        try (FileChannel source = FileChannel.open(archive, StandardOpenOption.READ)) {
            send(source, archive.getFileName().toString(), Long.parseLong(args[3]), args[4], "127.0.0.1",
                    Integer.parseInt(args[2]), new Options(0, Integer.parseInt(args[5])), new Control());
        }
    }

    static Path receiveOnce(int port, Path destination) throws IOException {
        return receiveOnce(port, destination, DEFAULT, new Control()).file();
    }

    static Receipt receiveOnce(int port, Path destination, Options options, Control control) throws IOException {
        validatePort(port);
        return receiveOnce(new ServerSocket(port), destination, options, control);
    }

    static Path receiveOnce(ServerSocket server, Path destination) throws IOException {
        return receiveOnce(server, destination, DEFAULT, new Control()).file();
    }

    static Receipt receiveOnce(ServerSocket server, Path destination, Options options, Control control) throws IOException {
        return receiveOnce(server, destination, options, control, () -> { });
    }

    public static Receipt receiveOnce(ServerSocket server, Path destination, Options options, Control control,
                               Runnable connected) throws IOException {
        try (server) {
            control.attach(server);
            try {
                Files.createDirectories(destination);
                Path directory = destination.toRealPath();
                server.setSoTimeout(options.idleSeconds() * 1000);
                try (Socket socket = server.accept()) {
                    control.attach(socket);
                    try (Activity activity = new Activity(socket, options.idleSeconds())) {
                        connected.run();
                        try {
                            return receiveFile(directory, socket, options, control, activity);
                        } catch (IOException error) {
                            throw transferError(error, control, activity);
                        }
                    } finally { control.detach(socket); }
                } catch (java.net.SocketTimeoutException error) {
                    throw new IOException("Не надійшло підключення від відправника.", error);
                }
            } catch (IOException error) {
                control.check();
                throw error;
            } finally { control.detach(server); }
        }
    }

    private static Receipt receiveFile(Path directory, Socket socket, Options options, Control control,
                                       Activity activity) throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        try {
            if (!PROTOCOL.equals(in.readUTF()))
                throw new IOException("Несумісна версія P2P. Використайте однакові версії програми.");
            String name = in.readUTF();
            long size = in.readLong();
            String hash = in.readUTF();
            ArchiveIO.validateName(name);
            if (size < 0 || !validHash(hash)) throw new IOException("Некоректний опис файла.");
            if (options.maxBytes() > 0 && size > options.maxBytes())
                throw new IOException("Розмір файла перевищує встановлену межу приймання.");
            Path target = directory.resolve(name);
            requireNewTarget(target);
            activity.mark();

            Path stateDirectory = directory.resolve(".archivator-p2p");
            if (target.equals(stateDirectory)) throw new IOException("Ця назва зарезервована для часткових передавань.");
            if (!Files.isDirectory(stateDirectory, LinkOption.NOFOLLOW_LINKS))
                Files.createDirectories(stateDirectory);
            if (!Files.isDirectory(stateDirectory, LinkOption.NOFOLLOW_LINKS)
                    || !stateDirectory.toRealPath().equals(stateDirectory))
                throw new IOException("Недоступна робоча тека P2P.");
            String identity = hex(digest().digest((name + "\n" + size + "\n" + hash).getBytes(StandardCharsets.UTF_8)));
            Path partial = stateDirectory.resolve(identity + ".part");
            try (FileChannel lockFile = FileChannel.open(stateDirectory.resolve("receive.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 FileLock lock = lockFile.tryLock()) {
                if (lock == null) throw new IOException("У цю теку вже приймається файл.");
                requireNewTarget(target);
                long offset = receivePartial(partial, directory, size, hash, in, out, control, activity);
                control.check();
                Files.move(partial, target);
                out.writeUTF("OK");
                out.flush();
                return new Receipt(target, offset);
            } catch (OverlappingFileLockException busy) {
                throw new IOException("У цю теку вже приймається файл.", busy);
            }
        } catch (IOException error) {
            try { out.writeUTF(error.getMessage() == null ? "Приймання зупинено." : error.getMessage()); out.flush(); }
            catch (IOException ignored) { }
            throw error;
        }
    }

    private static long receivePartial(Path partial, Path directory, long size, String hash,
                                       DataInputStream in, DataOutputStream out, Control control,
                                       Activity activity) throws IOException {
        long offset;
        boolean matches;
        if (Files.notExists(partial, LinkOption.NOFOLLOW_LINKS)) requireSpace(directory, size);
        try (FileChannel file = FileChannel.open(partial, StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            if (file.size() > size) file.truncate(0);
            long offered = file.size();
            requireSpace(directory, size - offered);
            MessageDigest received = digest();
            updateDigest(file, offered, received, control, activity);
            String prefix;
            try { prefix = hex(((MessageDigest)received.clone()).digest()); }
            catch (CloneNotSupportedException error) {
                prefix = digestPrefix(file, offered, control, activity);
            }
            out.writeUTF("OK");
            out.writeLong(offered);
            out.writeUTF(prefix);
            out.flush();
            offset = in.readLong();
            if (offset != 0 && offset != offered) throw new IOException("Некоректна позиція продовження.");
            activity.mark();
            if (offset == 0) {
                file.truncate(0);
                received.reset();
                requireSpace(directory, size);
            }
            file.position(offset);
            out.writeUTF("OK");
            out.flush();
            byte[] block = new byte[BLOCK_BYTES];
            control.report(offset, size);
            for (long done = offset; done < size; ) {
                control.check();
                int count = in.read(block, 0, (int)Math.min(size - done, block.length));
                if (count < 0) throw new EOFException("Передавання обірвалося. Отриману частину збережено.");
                ByteBuffer buffer = ByteBuffer.wrap(block, 0, count);
                while (buffer.hasRemaining()) file.write(buffer);
                received.update(block, 0, count);
                activity.mark();
                done += count;
                control.report(done, size);
            }
            matches = hex(received.digest()).equals(hash);
            if (matches) file.force(false);
        }
        if (!matches) {
            Files.deleteIfExists(partial);
            throw new IOException("SHA-256 отриманого файла не збігається. Почніть передавання заново.");
        }
        return offset;
    }

    private static void expectOk(DataInputStream in) throws IOException {
        String reply = in.readUTF();
        if (!reply.equals("OK")) throw new IOException("Одержувач: " + reply);
    }

    private static void requireSpace(Path directory, long needed) throws IOException {
        if (needed > Files.getFileStore(directory).getUsableSpace())
            throw new IOException("На диску приймача бракує місця. Потрібно ще " + needed + " байт.");
    }

    private static void requireNewTarget(Path target) throws IOException {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Цільовий файл уже існує. Оберіть іншу теку.");
    }

    private static void validatePort(int port) throws IOException {
        if (port < 1024 || port > 65535) throw new IOException("Порт має бути від 1024 до 65535.");
    }

    private static IOException transferError(IOException error, Control control, Activity activity) {
        if (control.cancelled()) return new IOException("Передавання скасовано.", error);
        if (activity.expired) return new IOException("Вичерпано час очікування без поступу. Можна повторити передавання в ту саму теку.", error);
        if (error instanceof java.net.SocketException
                || error instanceof EOFException && error.getMessage() == null)
            return new IOException("З’єднання перервано. Можна повторити передавання в ту саму теку.", error);
        return error;
    }

    private static boolean validHash(String hash) { return hash.matches("[0-9a-f]{64}"); }
    private static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static String digestPrefix(FileChannel file, long length, Control control, Activity activity) throws IOException {
        MessageDigest hash = digest();
        updateDigest(file, length, hash, control, activity);
        return hex(hash.digest());
    }

    private static void updateDigest(FileChannel file, long length, MessageDigest digest, Control control,
                                     Activity activity) throws IOException {
        file.position(0);
        ByteBuffer data = ByteBuffer.allocate(BLOCK_BYTES);
        while (length > 0) {
            control.check();
            data.clear().limit((int)Math.min(length, data.capacity()));
            int count = file.read(data);
            if (count < 0) throw new IOException("Файл змінився під час перевірки.");
            data.flip();
            digest.update(data);
            length -= count;
            if (activity != null) activity.mark();
        }
    }
}
