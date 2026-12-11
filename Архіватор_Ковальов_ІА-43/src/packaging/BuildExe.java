package packaging;

import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

public final class BuildExe {
    public static void main(String[] args) throws Exception {
        Path project = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path src = project.resolve("src");
        Path launcher = project.resolve("src/packaging/Launcher.cs");
        Path javaLibraries = project.resolve("src/vendor/java");
        Path output = project.resolve(System.getProperty("archivator.output", "Архіватор")).normalize();
        if (!project.equals(output.getParent()) || output.equals(src)
                || output.getFileName().toString().startsWith("."))
            throw new IOException("Оберіть окрему теку збирання в корені проєкту.");
        if (Files.exists(output) && (!Files.isRegularFile(output.resolve("Архіватор.exe"))
                || !Files.isRegularFile(output.resolve("Архіватор.jar"))))
            throw new IOException("Вихідна тека вже існує і не містить збірки архіватора.");
        if (!Files.isDirectory(src) || !Files.isRegularFile(launcher))
            throw new IOException("Запустіть конфігурацію з кореня проєкту.");

        Path workspace = Files.createTempDirectory(project, ".archivator-build-");
        Path assembled = Files.createDirectory(workspace.resolve("app"));
        Path classes = Files.createDirectory(workspace.resolve("classes"));
        Path previous = workspace.resolve("previous");
        try {
            build(project, src, launcher, javaLibraries, assembled, classes);
            if (Files.exists(output)) Files.move(output, previous);
            try {
                Files.move(assembled, output);
            } catch (IOException publishFailure) {
                if (Files.exists(previous)) {
                    try {
                        Files.move(previous, output);
                    } catch (IOException restoreFailure) {
                        publishFailure.addSuppressed(restoreFailure);
                        throw new IOException("Попередня збірка збережена в " + previous, publishFailure);
                    }
                }
                throw publishFailure;
            }
            deleteTree(previous);
        } finally {
            if (!Files.exists(previous)) deleteTree(workspace);
        }

        Path exe = output.resolve("Архіватор.exe");
        System.out.println("Готово: " + exe);
        if (args.length == 0) new ProcessBuilder(exe.toString()).directory(output.toFile()).start();
    }

    private static void build(Path project, Path src, Path launcher,
                              Path javaLibraries, Path output, Path classes) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IOException("Для збирання потрібен JDK 17.");
        List<Path> sources;
        try (var walk = Files.walk(src.resolve("ua"))) {
            sources = walk.filter(p -> p.toString().endsWith(".java")).toList();
        }
        List<Path> libraries;
        try (var walk = Files.list(javaLibraries)) {
            libraries = walk.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
        }
        if (libraries.size() != 3) throw new IOException("Неповний комплект Java-бібліотек читання старого RAR.");
        String classpath = libraries.stream().map(Path::toString).collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
            var units = files.getJavaFileObjectsFromPaths(sources);
            if (!Boolean.TRUE.equals(compiler.getTask(null, files, null,
                    List.of("-encoding", "UTF-8", "--release", "17", "-classpath", classpath, "-d", classes.toString()),
                    null, units).call())) throw new IOException("Не вдалося скомпілювати застосунок.");
        }

        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "ua.kpi.archivator.ui.Main");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, libraries.stream()
                .map(p -> "lib/" + p.getFileName()).collect(java.util.stream.Collectors.joining(" ")));
        Path jar = output.resolve("Архіватор.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
             var walk = Files.walk(classes)) {
            out.putNextEntry(new JarEntry("META-INF/LICENSE-acefile.md"));
            Files.copy(src.resolve("vendor/ACEFILE_LICENSE.md"), out);
            out.closeEntry();
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                String name = classes.relativize(file).toString().replace('\\', '/');
                out.putNextEntry(new JarEntry(name));
                Files.copy(file, out);
                out.closeEntry();
            }
        }

        Path jdkBin = Path.of(System.getProperty("java.home"), "bin");
        run(List.of(jdkBin.resolve("jlink.exe").toString(), "--add-modules", "java.desktop,jdk.charsets",
                "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=2",
                "--output", output.resolve("runtime").toString()), project);
        Files.deleteIfExists(output.resolve("runtime/conf/security/policy/README.txt"));
        Path compilerExe = Path.of("C:/Windows/Microsoft.NET/Framework64/v4.0.30319/csc.exe");
        if (!Files.isRegularFile(compilerExe)) throw new IOException("Не знайдено компілятор Windows .NET Framework.");
        run(List.of(compilerExe.toString(), "/nologo", "/target:winexe", "/platform:x64",
                "/reference:System.Windows.Forms.dll", "/out:" + output.resolve("Архіватор.exe"),
                launcher.toString()), project);
        copyTree(javaLibraries, output.resolve("lib"));
    }

    private static void run(List<String> command, Path directory) throws Exception {
        Process process = new ProcessBuilder(command).directory(directory.toFile()).inheritIO().start();
        if (process.waitFor() != 0) throw new IOException("Не вдалося виконати: " + command.get(0));
    }

    private static void deleteTree(Path root) throws IOException {
        if (Files.notExists(root)) return;
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (var walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path destination = target.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(destination);
                else Files.copy(path, destination);
            }
        }
    }
}
