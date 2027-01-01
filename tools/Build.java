import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.MessageDigest;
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
    static final List<String> CORE = List.of("Draft", "Selection", "Quad", "Detector", "OutlineModel", "Page", "PageResolution", "PaperTone", "Lighting", "ScanQuality", "OutlineTracker", "PageBoundary", "PageMask", "ForegroundSession", "PaperCorners", "CornerSession", "JpegPdf", "ScanJpeg", "MarginModel", "FormGeometry", "OuterEdges", "InferenceRun", "PreviewMatch");
    static final Path KEYS = Path.of(".local", "signing");
    static final Path CACHE = Path.of(".local", "dependencies");
    static final String MODEL_BASE = "https://huggingface.co/kittypdf/DocAligner-ONNX/";
    static final String MODEL_REV = "b5bcc39f281246b5a62ee671bb262b82f7f00328";
    static final String ORT_BASE = "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/";
    static Path androidJar, tools, temp, ortAar, ortClasses, desktop;
    static final Map<String, Path> assets = new TreeMap<>();
    static String signingPass;

    public static void main(String[] args) throws Exception {
        String action = args.length == 0 ? "all" : args[0];
        if (!List.of("all", "test", "train", "apk", "benchmark").contains(action))
            throw new IllegalArgumentException("Use all, test, train, benchmark or apk");
        Files.createDirectories(OUT);
        temp = Files.createTempDirectory(OUT, "compile-");
        Files.createDirectories(CACHE);
        assets.put("corners.onnx", dependency("corners.onnx", MODEL_BASE + "resolve/" + MODEL_REV
                + "/docaligner-lcnet100.onnx", "f4117b786e3a18470f3865c93f3c2bd69d9b998edd60f385574a5c665e79594e"));
        assets.put("u2netp.onnx", dependency("u2netp.onnx",
                "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx",
                "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8"));
        if (!action.equals("apk")) {
            desktop = dependency("cpu.jar", ORT_BASE + "onnxruntime/1.23.2/onnxruntime-1.23.2.jar",
                    "e0ab4a1af57d2da09097202f2dfd691e390c82e81183314788ccde4cf7c3cc38");
            List<String> sources = sources(SRC.resolve("test/java"));
            for (String name : CORE) sources.add(SRC.resolve("main/java/com/chalkak/pdf/" + name + ".java").toString());
            Path classes = temp.resolve("jvm");
            compile(classes, sources, null);
            if (action.equals("benchmark")) {
                if (args.length != 3) throw new IllegalArgumentException("benchmark <FairScan v2.1 zip> <SmartDoc frames.tar.gz>");
                if (!sha256(Path.of(args[1])).equals("3f0980c220c62229793bf5220f04e00a2d733aae24243921f2e29ee3a451bda2")
                        || !sha256(Path.of(args[2])).equals("3acb8be143fc86c507d90d298097cba762e91a3abf7e2d35ccd5303e13a79eae"))
                    throw new IOException("Expected the unmodified public archives listed in README.md");
                run(List.of(java(), "-Djava.awt.headless=true", "-Xmx280m", "-XX:ActiveProcessorCount=2",
                        "-cp", classes + File.pathSeparator + desktop, PKG + "PublicBenchmark", args[1], args[2]));
                return;
            }
            run(List.of(java(), "-Djava.awt.headless=true", "-Xmx192m", "-XX:ActiveProcessorCount=2",
                    "-cp", classes + File.pathSeparator + desktop, PKG + (action.equals("train") ? "Train" : "CoreTest")));
        }
        if (action.equals("test") || action.equals("train")) return;
        String sdk = System.getenv("ANDROID_HOME");
        if (sdk == null || sdk.isBlank()) sdk = System.getenv("ANDROID_SDK_ROOT");
        if (sdk == null || sdk.isBlank()) throw new IOException("Set ANDROID_HOME to the Android SDK.");
        androidJar = Path.of(sdk, "platforms", "android-36", "android.jar");
        tools = Path.of(sdk, "build-tools", "36.0.0");
        if (!Files.isRegularFile(androidJar) || !Files.isDirectory(tools))
            throw new IOException("Install platforms;android-36 and build-tools;36.0.0");
        prepareRuntime();
        signingKey();
        build("main", "chalkak-pdf");
        build("androidTest", "device-checks");
        System.out.println("PASS signed APKs in out/");
    }

    static String java() { return BIN.resolve("java" + EXE).toString(); }
    static String tool(String name) { return tools.resolve(name + EXE).toString(); }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(file)) {
            byte[] block = new byte[65536];
            for (int n; (n = input.read(block)) != -1;) digest.update(block, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Path dependency(String name, String url, String expected) throws Exception {
        Path file = CACHE.resolve(name);
        if (!Files.exists(file)) {
            Path incoming = temp.resolve(name + ".download");
            String curl = WIN ? Path.of(System.getenv("SystemRoot"), "System32", "curl.exe").toString() : "curl";
            run(List.of(curl, "--location", "--fail", "--silent", "--show-error", "--proto", "=https",
                    "--retry", "2", "--connect-timeout", "45", "--max-time", "240",
                    "--output", incoming.toString(), url));
            if (!sha256(incoming).equals(expected)) throw new IOException("Unexpected download: " + name);
            Files.move(incoming, file);
        }
        if (!sha256(file).equals(expected)) throw new IOException("Bad dependency checksum: " + name);
        return file;
    }

    static void prepareRuntime() throws Exception {
        String modelInfo = MODEL_BASE + "raw/" + MODEL_REV + "/";
        String ortInfo = "https://raw.githubusercontent.com/microsoft/onnxruntime/v1.23.2/";
        assets.put("licenses/DocAligner.txt", dependency("weights-license.txt", modelInfo + "LICENSE",
                "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"));
        assets.put("licenses/DocAligner-NOTICE.txt", dependency("weights-notice.txt", modelInfo + "NOTICE.txt",
                "35365747b3ee2797aa477406af3ac1f261efef3bbf26ae6e0f93695af5e7db92"));
        assets.put("licenses/U2Net-Apache-2.0.txt", assets.get("licenses/DocAligner.txt"));
        assets.put("licenses/rembg-MIT.txt", dependency("rembg-license.txt",
                "https://raw.githubusercontent.com/danielgatis/rembg/main/LICENSE.txt",
                "90a3215072968fd304669c5389f04f1274a587abdd0507d99dead0f5511f8999"));
        assets.put("licenses/onnxruntime.txt", dependency("ort-license.txt", ortInfo + "LICENSE",
                "2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c"));
        assets.put("licenses/onnxruntime-ThirdPartyNotices.txt", dependency("ort-third-party.txt", ortInfo + "ThirdPartyNotices.txt",
                "e9e90971a8e75a9a8ac0c6412e29c1202d079998389915aa485f46c816c3b4cc"));
        ortAar = dependency("android.aar", ORT_BASE + "onnxruntime-android/1.23.2/onnxruntime-android-1.23.2.aar",
                "82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827");
        ortClasses = temp.resolve("onnxruntime.jar");
        try (ZipFile archive = new ZipFile(ortAar.toFile());
                InputStream jar = archive.getInputStream(archive.getEntry("classes.jar"))) {
            Files.copy(jar, ortClasses);
        }
    }

    static void addRuntime(ZipOutputStream output) throws IOException {
        for (var entry : assets.entrySet()) {
            output.putNextEntry(new ZipEntry("assets/" + entry.getKey()));
            Files.copy(entry.getValue(), output);
            output.closeEntry();
        }
        output.putNextEntry(new ZipEntry("assets/licenses/U2Net-NOTICE.txt"));
        output.write(("U-2-Net small model by Xuebin Qin and contributors, Apache-2.0.\n"
                + "https://github.com/NathanUA/U-2-Net\nUnmodified ONNX release distributed by rembg (MIT).\n"
                + "https://github.com/danielgatis/rembg/releases/tag/v0.0.0\n").getBytes(StandardCharsets.UTF_8));
        output.closeEntry();
        try (ZipFile archive = new ZipFile(ortAar.toFile())) {
            for (String abi : List.of("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                for (String name : List.of("libonnxruntime.so", "libonnxruntime4j_jni.so")) {
                    ZipEntry source = archive.getEntry("jni/" + abi + "/" + name);
                    if (source == null) throw new IOException("Missing native library");
                    output.putNextEntry(new ZipEntry("lib/" + abi + "/" + name));
                    try (InputStream input = archive.getInputStream(source)) { input.transferTo(output); }
                    output.closeEntry();
                }
            }
        }
    }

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
        else cmd.addAll(List.of("-classpath", desktop.toString()));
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
        compile(classes, inputs, (test ? appJar : androidJar) + File.pathSeparator + ortClasses);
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
        if (!test) d8.add(ortClasses.toString());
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
            if (!test) addRuntime(output);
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
            int limit = command.contains(PKG + "PublicBenchmark") ? 18000 : 1200;
            if (!p.waitFor(limit, TimeUnit.SECONDS)) throw new IOException("Timed out: " + command.get(0));
            if (p.exitValue() != 0) throw new IOException(command.get(0) + " failed (" + p.exitValue() + ")");
        } finally {
            if (p.isAlive()) {
                p.destroyForcibly();
                p.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
