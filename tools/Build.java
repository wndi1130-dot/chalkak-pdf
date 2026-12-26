import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;
import java.util.stream.Stream;

/** Build with the installed Android SDK. No dependency manager, signing service or downloads. */
class Build {
    static final Path OUT = Path.of("out");
    static final Path SRC = Path.of("app/src");
    static final String PKG = "com.chalkak.pdf.";
    static final boolean WIN = File.separatorChar == '\\';
    static final String EXE = WIN ? ".exe" : "";
    static final Path BIN = Path.of(System.getProperty("java.home"), "bin");
    static final List<String> CORE = List.of("Draft", "Quad", "Detector", "OutlineModel", "Page", "PaperTone", "JpegPdf");
    static final Path KEYS = Path.of(".local", "signing");
    static Path androidJar, tools, temp;
    static String signingPass;

    public static void main(String[] args) throws Exception {
        String action = args.length == 0 ? "all" : args[0];
        if (!List.of("all", "test", "train", "apk").contains(action))
            throw new IllegalArgumentException("Use all, test, train or apk");
        Files.createDirectories(OUT);
        temp = Files.createTempDirectory(OUT, "compile-");
        if (!action.equals("apk")) {
            List<String> sources = sources(SRC.resolve("test/java"));
            for (String name : CORE) sources.add(SRC.resolve("main/java/com/chalkak/pdf/" + name + ".java").toString());
            Path classes = temp.resolve("jvm");
            compile(classes, sources, null);
            run(List.of(java(), "-Djava.awt.headless=true", "-Xmx192m", "-XX:ActiveProcessorCount=2",
                    "-cp", classes.toString(), PKG + (action.equals("train") ? "Train" : "CoreTest")));
        }
        if (action.equals("test") || action.equals("train")) return;
        String sdk = System.getenv("ANDROID_HOME");
        if (sdk == null || sdk.isBlank()) sdk = System.getenv("ANDROID_SDK_ROOT");
        if (sdk == null || sdk.isBlank()) throw new IOException("Set ANDROID_HOME to the Android SDK.");
        androidJar = Path.of(sdk, "platforms", "android-36", "android.jar");
        tools = Path.of(sdk, "build-tools", "36.0.0");
        if (!Files.isRegularFile(androidJar) || !Files.isDirectory(tools))
            throw new IOException("Install platforms;android-36 and build-tools;36.0.0");
        signingKey();
        build("main", "chalkak-pdf");
        build("androidTest", "device-checks");
        System.out.println("PASS signed APKs in out/");
    }

    static String java() { return BIN.resolve("java" + EXE).toString(); }
    static String tool(String name) { return tools.resolve(name + EXE).toString(); }

    static void signingKey() throws Exception {
        Files.createDirectories(KEYS);
        Path passFile = KEYS.resolve("local.pass");
        Path keyFile = KEYS.resolve("install.p12");
        if (!Files.exists(passFile) && !Files.exists(keyFile)) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            Files.writeString(passFile, Base64.getEncoder().encodeToString(bytes), StandardOpenOption.CREATE_NEW);
        }
        signingPass = Files.readString(passFile).trim();
        if (!Files.exists(keyFile))
            run(List.of(BIN.resolve("keytool" + EXE).toString(), "-genkeypair", "-noprompt",
                    "-keystore", keyFile.toString(), "-storetype", "PKCS12", "-alias", "install",
                    "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000",
                    "-storepass:env", "CHALKAK_INSTALL_PASS", "-dname", "CN=Chalkak PDF"));
    }

    static List<String> sources(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return new ArrayList<>(files.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().toList());
        }
    }

    static void compile(Path dest, List<String> inputs, String classpath) throws Exception {
        Files.createDirectories(dest);
        List<String> cmd = new ArrayList<>(List.of(BIN.resolve("javac" + EXE).toString(),
                "-J-Xmx320m", "-J-XX:ActiveProcessorCount=2", "-encoding", "UTF-8", "-proc:none",
                "-Xlint:all,-options", "-Werror", "-d", dest.toString()));
        if (classpath != null)
            cmd.addAll(List.of("-source", "8", "-target", "8", "-bootclasspath", androidJar + File.pathSeparator + tools.resolve("core-lambda-stubs.jar"),
                    "-classpath", classpath));
        cmd.addAll(inputs);
        run(cmd);
    }

    static void build(String sourceSet, String name) throws Exception {
        boolean test = sourceSet.equals("androidTest");
        Path root = SRC.resolve(sourceSet), work = temp.resolve(sourceSet);
        Path classes = work.resolve("classes"), res = work.resolve("compiled.zip");
        Path generated = work.resolve("gen"), base = work.resolve("base.apk");
        Path raw = work.resolve("raw.apk"), aligned = work.resolve("aligned.apk");
        Path jar = work.resolve("app.jar"), dex = work.resolve("dex");
        Path appJar = temp.resolve("main/app.jar");
        Path apk = OUT.resolve(name + ".apk");
        Files.createDirectories(generated);
        Files.createDirectories(dex);

        List<String> link = new ArrayList<>(List.of(tool("aapt2"), "link", "-I", androidJar.toString(),
                "--manifest", root.resolve("AndroidManifest.xml").toString(), "--java", generated.toString(),
                "-o", base.toString(), "--min-sdk-version", "29", "--target-sdk-version", "36"));
        if (!test) {
            run(List.of(tool("aapt2"), "compile", "--dir", root.resolve("res").toString(), "-o", res.toString()));
            link.add(res.toString());
        }
        run(link);
        List<String> inputs = sources(root.resolve("java"));
        inputs.addAll(sources(generated));
        compile(classes, inputs, test ? appJar.toString() : androidJar.toString());
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(jar));
                Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                z.putNextEntry(new ZipEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, z);
                z.closeEntry();
            }
        }
        List<String> d8 = new ArrayList<>(List.of(java(), "-Xmx384m", "-XX:ActiveProcessorCount=2",
                "-cp", tools.resolve("lib/d8.jar").toString(), "com.android.tools.r8.D8",
                "--release", "--min-api", "29", "--lib", androidJar.toString(), "--output", dex.toString()));
        if (test) d8.addAll(List.of("--classpath", appJar.toString()));
        d8.add(jar.toString());
        run(d8);
        try (ZipInputStream input = new ZipInputStream(Files.newInputStream(base));
                ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(raw))) {
            ZipEntry e;
            while ((e = input.getNextEntry()) != null) {
                ZipEntry entry = new ZipEntry(e.getName());
                if (e.getMethod() == ZipEntry.STORED) {
                    entry.setMethod(ZipEntry.STORED);
                    entry.setCrc(e.getCrc());
                    entry.setSize(e.getSize());
                }
                output.putNextEntry(entry);
                input.transferTo(output);
                output.closeEntry();
            }
            output.putNextEntry(new ZipEntry("classes.dex"));
            Files.copy(dex.resolve("classes.dex"), output);
            output.closeEntry();
        }
        run(List.of(tool("zipalign"), "-f", "-p", "4", raw.toString(), aligned.toString()));
        String signer = tools.resolve("lib/apksigner.jar").toString();
        run(List.of(java(), "-Xmx192m", "-jar", signer, "sign", "--ks", KEYS.resolve("install.p12").toString(),
                "--ks-pass", "env:CHALKAK_INSTALL_PASS", "--ks-key-alias", "install",
                "--v4-signing-enabled", "false", "--out", apk.toString(), aligned.toString()));
        run(List.of(java(), "-Xmx192m", "-jar", signer, "verify", "--verbose", apk.toString()));
        run(List.of(tool("zipalign"), "-c", "4", apk.toString()));
    }

    static void run(List<String> command) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command).inheritIO();
        if (command.contains("env:CHALKAK_INSTALL_PASS") || command.contains("-storepass:env"))
            pb.environment().put("CHALKAK_INSTALL_PASS", signingPass);
        Process p = pb.start();
        try {
            if (!p.waitFor(720, TimeUnit.SECONDS)) throw new IOException("Timed out: " + command.get(0));
            if (p.exitValue() != 0) throw new IOException(command.get(0) + " failed (" + p.exitValue() + ")");
        } finally {
            if (p.isAlive()) {
                p.destroyForcibly();
                p.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
