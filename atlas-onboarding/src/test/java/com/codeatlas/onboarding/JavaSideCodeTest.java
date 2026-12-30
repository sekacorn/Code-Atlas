package com.codeatlas.onboarding;

import com.codeatlas.tools.AtlasToolApi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Examples, benchmarks and tests in main source folders are found, and product code is not taken for one. */
class JavaSideCodeTest {

    private static final String CORE = "src/main/java/org/shop/";

    @TempDir
    Path work;

    private final Map<String, String> kinds = new TreeMap<>();

    /** Writes a class that uses the other classes, each given by its full name. */
    private void type(String path, boolean program, String... uses) throws IOException {
        Path file = work.resolve("repo").resolve(path);
        Files.createDirectories(file.getParent());
        String packages = path.replaceFirst("^(.*/)?src/\\w+/java/", "").replaceFirst("/[^/]*$", "").replace('/', '.');
        StringBuilder b = new StringBuilder("package " + packages + ";\n\n");
        for (String use : uses) {
            b.append("import ").append(use).append(";\n");
        }
        b.append("public class ").append(file.getFileName().toString().replace(".java", "")).append(" {\n");
        b.append(program ? "    public static void main(String[] args) { }\n" : "").append("}\n");
        Files.writeString(file, b);
        kinds.put(path, "");
    }

    private void core(String root) throws IOException {
        type(root + CORE + "Shop.java", false, "org.shop.Cart");
        type(root + CORE + "Cart.java", false);
        type(root + CORE + "Price.java", false);
        type(root + CORE + "Tax.java", false);
    }

    private void check(String... pathsWithKind) throws IOException {
        for (String p : pathsWithKind) {
            String[] parts = p.split(" ");
            assertEquals("", kinds.put(parts[0], parts[1]), parts[0]);
        }
        var scanned = OnboardingTestSupport.scan(work.resolve("repo"), work.resolve("index").resolve("atlas"));
        try (AtlasToolApi api = scanned.api()) {
            JavaSideCode sideCode = new JavaSideCode(api);
            Map<String, String> found = new TreeMap<>(kinds);
            found.replaceAll((f, k) -> sideCode.of(f) == null ? "" : sideCode.of(f).word);
            assertEquals(kinds, found);
        }
    }

    @Test
    void packagesWithProgramsBelowTheMainSourceFolder() throws IOException {
        core("");
        type(CORE + "examples/basket/ShowCart.java", true, "org.shop.Cart");
        type(CORE + "benchmark/Speed.java", true, "org.shop.Shop");
        type(CORE + "test/ManualCheck.java", true, "org.shop.Shop");
        check(CORE + "examples/basket/ShowCart.java example", CORE + "benchmark/Speed.java benchmark",
                CORE + "test/ManualCheck.java test");
    }

    @Test
    void modulesAndSourceFolders() throws IOException {
        core("shop/");
        type("shop-examples/src/main/java/org/shown/Show.java", true, "org.shop.Cart");
        type("test-minify/src/main/java/org/minify/Small.java", false, "org.shop.Cart");
        type("shop/src/jmh/java/org/fast/Fast.java", false, "org.shop.Cart");
        check("shop-examples/src/main/java/org/shown/Show.java example",
                "test-minify/src/main/java/org/minify/Small.java test",
                "shop/src/jmh/java/org/fast/Fast.java benchmark");
    }

    @Test
    void aFolderWhereMostFilesAreBenchmarks() throws IOException {
        core("shop/");
        String speed = "speed/src/main/java/org/speed/";
        type(speed + "CartBenchmark.java", true, "org.shop.Cart", "org.speed.Data");
        type(speed + "TaxBenchmark.java", true, "org.shop.Tax");
        type(speed + "Data.java", false);
        check(speed + "CartBenchmark.java benchmark", speed + "TaxBenchmark.java benchmark", speed + "Data.java benchmark");
    }

    @Test
    void anExampleThatOnlyAnotherExampleUses() throws IOException {
        core("shop/");
        type("shop-demo/src/main/java/org/demo/Demo.java", true, "org.shop.Cart");
        type("shop-benchmarks/src/main/java/org/fast/Fast.java", true, "org.demo.Demo");
        check("shop-demo/src/main/java/org/demo/Demo.java example",
                "shop-benchmarks/src/main/java/org/fast/Fast.java benchmark");
    }

    /** As in spring-petclinic, where all code is in "org.springframework.samples". */
    @Test
    void anApplicationInsideAPackageNamedSamplesIsSource() throws IOException {
        type("src/main/java/org/samples/clinic/ClinicApplication.java", true, "org.samples.clinic.Owner");
        type("src/main/java/org/samples/clinic/Owner.java", false);
        check();
    }

    /** Each service has such a package, and uses shared code outside its own folder. */
    @Test
    void servicesInsidePackagesNamedSamplesAreSource() throws IOException {
        for (String service : new String[]{"pets", "vets", "visits"}) {
            type(service + "/src/main/java/org/samples/" + service + "/App.java", true, "org.samples.common.Money");
        }
        type("common/src/main/java/org/samples/common/Money.java", false);
        check();
    }

    /** In a laboratory a sample is part of the work. */
    @Test
    void aProductPackageWithSuchANameIsSource() throws IOException {
        core("");
        type(CORE + "samples/BloodSample.java", true, "org.shop.Cart");
        type(CORE + "Laboratory.java", true, "org.shop.samples.BloodSample"); // the product uses it
        type(CORE + "demo/DemoController.java", false, "org.shop.Cart"); // no program
        type(CORE + "test/Standalone.java", true); // uses no other code
        check();
    }

    @Test
    void aBenchmarkToolAndATestLibraryAreSource() throws IOException {
        core("");
        type(CORE + "PgBenchmark.java", true, "org.shop.Shop");
        type("shop-test/src/main/java/org/help/MockShop.java", false, "org.shop.Shop");
        check();
    }
}
