package com.timelapse.backend.service.ai.analysis;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.timelapse.backend.service.git.GitRepositoryService;
import static org.junit.jupiter.api.Assertions.*;

class AiRepositoryContextTest {
    @TempDir Path directory;

    private void write(String path, String content) throws Exception {
        Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
    private String commit(Git git) throws Exception {
        git.add().addFilepattern(".").call();
        return git.commit().setMessage("Fixture").setAuthor("Test", "test@example.com").call().getName();
    }
    private AiRepositoryContext service() { return new AiRepositoryContext(new GitRepositoryService()); }

    @Test
    void retrievesImportsCallersAndTestsWithRevisionAndLineReferences() throws Exception {
        try (var git = Git.init().setDirectory(directory.toFile()).call()) {
            for (var file : Map.of(
                    "src/OrderController.ts", "import { OrderService } from './OrderService';\nexport class OrderController {\n submit() { return new OrderService().createOrder(); }\n}\n",
                    "src/OrderService.ts", "export class OrderService {\n createOrder() { return 'saved-order'; }\n}\n",
                    "src/app.ts", "import { OrderController } from './OrderController';\nnew OrderController().submit();\n",
                    "tests/OrderController.test.ts", "import { OrderController } from '../src/OrderController';\ntest('orders', () => new OrderController().submit());\n",
                    "src/Unrelated.ts", "export class Unrelated { value = 'DO_NOT_INCLUDE'; }",
                    "node_modules/Hidden.ts", "export const OrderController = 'VENDOR_MUST_NOT_APPEAR';",
                    "generated/Hidden.ts", "export const OrderController = 'GENERATED_MUST_NOT_APPEAR';"
            ).entrySet()) write(file.getKey(), file.getValue());
            String sha = commit(git);
            String evidence = service().evidence(directory.resolve(".git"), sha, "src/OrderController.ts");
            assertTrue(evidence.contains("Source: src/OrderService.ts @ " + sha));
            assertTrue(evidence.contains("resolved import path"));
            assertTrue(evidence.contains("Source: src/app.ts"));
            assertTrue(evidence.contains("Source: tests/OrderController.test.ts"));
            assertTrue(evidence.contains("L2:"));
            assertTrue(evidence.contains("saved-order"));
            assertFalse(evidence.contains("DO_NOT_INCLUDE"));
            assertFalse(evidence.contains("VENDOR_MUST_NOT_APPEAR"));
            assertFalse(evidence.contains("GENERATED_MUST_NOT_APPEAR"));
            assertTrue(evidence.contains("do not prove a call"));
        }
    }

    @Test
    void historicalRetrievalNeverUsesNewerFilesEvenWithBlobCaching() throws Exception {
        try (var git = Git.init().setDirectory(directory.toFile()).call()) {
            write("src/Controller.ts", "import { Service } from './Service';\nexport class Controller { run() { return new Service().run(); } }");
            write("src/Service.ts", "export class Service { run() { return 'OLD_BEHAVIOR'; } }");
            String old = commit(git);
            write("src/Service.ts", "export class Service { run() { return 'NEW_BEHAVIOR'; } }");
            write("src/FutureCaller.ts", "import { Controller } from './Controller';\nnew Controller().run(); // FUTURE_CALLER");
            String latest = commit(git);
            var service = service();
            String current = service.evidence(directory.resolve(".git"), latest, "src/Controller.ts");
            assertTrue(current.contains("NEW_BEHAVIOR"));
            String historical = service.evidence(directory.resolve(".git"), old, "src/Controller.ts");
            assertTrue(historical.contains("OLD_BEHAVIOR"));
            assertFalse(historical.contains("NEW_BEHAVIOR"));
            assertFalse(historical.contains("FUTURE_CALLER"));
            assertEquals(historical, service.evidence(directory.resolve(".git"), old, "src/Controller.ts"));
        }
    }

    @Test
    void resolvesJavaPackageImportsAndPythonRelativeImports() throws Exception {
        try (var git = Git.init().setDirectory(directory.toFile()).call()) {
            write("src/main/java/shop/Controller.java", "package shop;\nimport shop.Service;\nclass Controller { Service service; }");
            write("src/main/java/shop/Service.java", "package shop;\nclass Service { String execute() { return \"JAVA_SERVICE\"; } }");
            write("api.py", "from .billing import calculate_order\ndef create_order():\n return calculate_order()\n");
            write("billing.py", "def calculate_order():\n return 'PYTHON_SERVICE'\n");
            String sha = commit(git);
            var service = service();
            assertTrue(service.evidence(directory.resolve(".git"), sha, "src/main/java/shop/Controller.java").contains("JAVA_SERVICE"));
            String python = service.evidence(directory.resolve(".git"), sha, "api.py");
            assertTrue(python.contains("resolved import path"));
            assertTrue(python.contains("PYTHON_SERVICE"));
        }
    }

    @Test
    void boundsReadsAndEvidenceAndSkipsBinaryAndSymlinks() throws Exception {
        try (var git = Git.init().setDirectory(directory.toFile()).call()) {
            write("src/Main.ts", "import { Large } from './Large';\nimport { Binary } from './Binary';\nexport class Main { value = new Large(); }");
            write("src/Large.ts", "export class Large { value = 'BEGIN'; }\n" + "// filler\n".repeat(4000) + "LATE_CONTENT_MUST_NOT_APPEAR");
            write("src/Binary.ts", "\0import { Main } from './Main'; BINARY_MUST_NOT_APPEAR");
            Files.createSymbolicLink(directory.resolve("src/Link.ts"), Path.of("Main.ts"));
            String sha = commit(git);
            String evidence = service().evidence(directory.resolve(".git"), sha, "src/Main.ts");
            assertTrue(evidence.contains("BEGIN"));
            assertTrue(evidence.contains("Source read truncated"));
            assertFalse(evidence.contains("LATE_CONTENT_MUST_NOT_APPEAR"));
            assertFalse(evidence.contains("BINARY_MUST_NOT_APPEAR"));
            assertFalse(evidence.contains("Source: src/Link.ts"));
            assertTrue(evidence.getBytes(StandardCharsets.UTF_8).length <= AiRepositoryContext.MAX_CONTEXT_BYTES);
            assertTrue(service().evidence(directory.resolve(".git"), sha, "deleted.ts").contains("selected file is absent"));
        }
    }

    @Test
    void searchStopsAtTheReadLimitAndReportsPartialCoverage() throws Exception {
        try (var git = Git.init().setDirectory(directory.toFile()).call()) {
            write("Main.ts", "export class Main {}");
            for (int i = 0; i < 100; i++) write("src/File" + i + ".ts", "export const usage = new Main();");
            String evidence = service().evidence(directory.resolve(".git"), commit(git), "Main.ts");
            assertTrue(evidence.contains("Scanned 80 source files; supplied 6 related snippets"));
            assertTrue(evidence.contains("source read limits reached: true"));
        }
    }

    @Test
    void utf8BudgetsPreserveCharactersAndDisclosure() {
        String evidence = AiRepositoryContext.utf8Bounded("🙂".repeat(100), 65);
        assertTrue(evidence.getBytes(StandardCharsets.UTF_8).length <= 65);
        assertFalse(evidence.contains("\ufffd"));
        assertTrue(evidence.contains("Evidence truncated"));
    }
}
