package com.codeatlas.onboarding;

import com.codeatlas.onboarding.model.CentralComponentSummary;
import com.codeatlas.onboarding.model.OnboardingOptions;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.onboarding.model.ReadingRecommendation;
import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Java: tests stay out of the main start, each controller is one step, and the main types follow. */
class JavaReadingOrderTest {

    private static final String MAIN = "    public static void main(String[] args) { }\n";

    @TempDir
    Path work;

    private Path repo;

    @BeforeEach
    void shop() throws IOException {
        repo = work.resolve("repo");
        type("src/main/java/shop/ShopApplication.java", "public class ShopApplication {\n" + MAIN + "}");
        type("src/main/java/shop/CartController.java", """
                @RestController
                public class CartController {
                    private Cart cart;
                    @GetMapping("/cart")
                    public Cart show() { return cart; }
                    @PostMapping("/cart")
                    public Cart add() { return cart; }
                }""");
        type("src/main/java/shop/ABookController.java", """
                @RestController
                public class ABookController {
                    private Book book;
                    @GetMapping("/book")
                    public Book show() { return book; }
                }""");
        type("src/main/java/shop/Cart.java", "public class Cart { Book book; Price price; }");
        type("src/main/java/shop/Book.java", "public class Book { Price price; }");
        type("src/main/java/shop/Price.java", "public class Price { }");
        type("src/main/java/shop/Hidden.java", "class Hidden { }");
        type("src/test/java/shop/BookTests.java", "class BookTests { Book book; Hidden hidden; }");
        type("src/test/java/shop/HiddenTests.java", "class HiddenTests { Hidden hidden; }");
        type("src/test/java/shop/ZStartTests.java", "class ZStartTests {\n    Book book;\n" + MAIN + "}");
        type("examples/demo/src/main/java/demo/Demo.java", "public class Demo {\n" + MAIN + "}");
    }

    private void type(String path, String body) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        String folder = path.substring(0, path.lastIndexOf('/'));
        Files.writeString(file, "package " + folder.substring(folder.lastIndexOf('/') + 1) + ";\n\nimport org.springframework.web.bind.annotation.*;\n\n" + body + "\n");
    }

    private OnboardingResult onboard() throws IOException {
        var scanned = OnboardingTestSupport.scan(repo, work.resolve("index").resolve("atlas"));
        try (AtlasToolApi api = scanned.api()) {
            return new OnboardingService(api, OnboardingOptions.forRepository("shop", "test"), scanned.coverage()).run();
        }
    }

    private static List<String> names(List<ReadingRecommendation> steps) {
        return steps.stream().map(ReadingRecommendation::displayName).toList();
    }

    private static ReadingRecommendation step(OnboardingResult r, String name) {
        return r.readingOrder().stream().filter(s -> s.displayName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void theOrderIsStartThenControllersThenMainTypesThenExamplesThenTests() throws IOException {
        // The controller with the most endpoints is first. Book is a front door: two tests use it.
        // Two tests also use Hidden, but it is not public.
        assertEquals(List.of("shop.ShopApplication#main(String[])", "shop.CartController", "shop.ABookController",
                "shop.Book", "shop.Cart", "shop.Price", "demo.Demo#main(String[])",
                "src/test/java/shop/ZStartTests.java", "src/test/java/shop/BookTests.java",
                "src/test/java/shop/HiddenTests.java"), names(onboard().readingOrder()));
    }

    @Test
    void eachStepSaysWhyItIsThere() throws IOException {
        OnboardingResult r = onboard();
        assertEquals("Controller - handles 2 REST endpoints: GET /cart, POST /cart.",
                step(r, "shop.CartController").reason());
        assertEquals("Controller - handles 1 REST endpoint: GET /book.", step(r, "shop.ABookController").reason());
        assertEquals("Front door - used by 2 test files; used by 2 source file(s), uses 1.", step(r, "shop.Book").reason());
        assertEquals("Main type - used by 1 source file(s), uses 2.", step(r, "shop.Cart").reason());
        assertEquals("Example (Java main method in an example) - shows how the code is used.",
                step(r, "demo.Demo#main(String[])").reason());
    }

    @Test
    void entryPointsOfTheProductComeFirstAndAllStayInTheList() throws IOException {
        assertEquals(List.of("Java main method: shop.ShopApplication#main(String[])", "REST endpoint: GET /book",
                "REST endpoint: GET /cart", "REST endpoint: POST /cart",
                "Java main method in an example: demo.Demo#main(String[])",
                "Java main method in a test: shop.ZStartTests#main(String[])"), onboard().entryPoints().stream()
                .map(e -> e.type() + ": " + e.displayName()).toList());
    }

    @Test
    void aTestIsNoCentralComponent() throws IOException {
        List<String> central = onboard().centralComponents().stream().map(CentralComponentSummary::displayName).toList();
        assertTrue(central.contains("shop.Book"), central.toString());
        assertTrue(central.stream().noneMatch(c -> c.endsWith("Tests")), central.toString());
    }

    @Test
    void theSummarySaysWhenOnlyTestsAndExamplesHaveAStart() throws IOException {
        for (String f : List.of("ShopApplication", "CartController", "ABookController")) {
            Files.delete(repo.resolve("src/main/java/shop/" + f + ".java"));
        }
        OnboardingResult r = onboard();
        assertEquals("no start was found outside tests and examples; in those: demo.Demo#main(String[]) (Java main "
                + "method in an example); shop.ZStartTests#main(String[]) (Java main method in a test)",
                r.summary().answers().stream().filter(a -> a.question().equals("Where does it start?"))
                        .findFirst().orElseThrow().answer());
        assertFalse(names(r.readingOrder()).contains("shop.ZStartTests#main(String[])"));
    }
}
