package com.codeatlas.cli;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The job that runs the build cannot publish, and the job that publishes does not run the build. */
class ReleaseWorkflowTest {

    private final String workflow;
    private final String build;
    private final String publish;

    ReleaseWorkflowTest() throws IOException {
        workflow = Files.readString(Path.of("..", ".github", "workflows", "release.yml")).replace("\r\n", "\n");
        build = job("build");
        publish = job("publish");
    }

    private String job(String name) {
        int start = workflow.indexOf("\n  " + name + ":\n");
        assertTrue(start > 0, "no job " + name);
        String rest = workflow.substring(start + 1);
        var next = java.util.regex.Pattern.compile("\n  [a-z-]+:\n").matcher(rest);
        return next.find() ? rest.substring(0, next.start()) : rest;
    }

    @Test
    void theBuildCanOnlyRead() {
        String top = workflow.substring(0, workflow.indexOf("\njobs:\n"));
        assertTrue(top.contains("\npermissions:\n  contents: read\n"), top);
        assertFalse(top.contains("write") || build.contains("write") || build.contains("secrets.")
                || build.contains("github.token") || build.contains("GH_TOKEN"), build);
        assertTrue(build.contains("persist-credentials: false"), build);
        assertTrue(build.contains("package-release.ps1") && build.contains("verify-release.ps1"), build);
        assertFalse(build.contains("-SkipBuild") || build.contains("skipTests"), build);
    }

    @Test
    void thePublishJobDoesNotBuild() {
        assertFalse(publish.contains("mvn") || publish.contains("actions/checkout")
                || publish.contains("setup-java") || publish.contains("./scripts/"), publish);
        assertTrue(publish.contains("needs: build") && publish.contains("sha256sum --check --strict"), publish);
        assertTrue(publish.contains("--verify-tag"), publish);
    }

    @Test
    void aManualRunPublishesNothing() {
        assertTrue(workflow.contains("\n  workflow_dispatch:\n"), workflow);
        assertTrue(publish.contains(
                "if: github.event_name == 'push' && startsWith(github.ref, 'refs/tags/v')\n"), publish);
        assertEquals(2, workflow.split("\n  [a-z-]+:\n    name: ", -1).length - 1, "only build and publish");
    }

    /** Each edition has its own SBOM, and the attestation of one edition never names the other. */
    @Test
    void eachEditionHasItsOwnSbom() {
        String name = "dist/code-atlas-${{ needs.build.outputs.version }}";
        for (String edition : new String[] {name + "-with-python", name}) {
            assertTrue(publish.contains("            " + edition + ".zip\n            " + edition + ".tar.gz\n"
                    + "          sbom-path: " + edition + ".cdx.json\n"), publish);
        }
        assertEquals(2, publish.split("sbom-path:", -1).length - 1, publish);
    }

    @Test
    void theScriptsMakeAndCheckBothEditions() throws IOException {
        Path scripts = Path.of("..", "scripts");
        String editions = Files.readString(scripts.resolve("release-editions.ps1"));
        assertTrue(editions.contains("suffix = \"-with-python\"") && editions.contains("suffix = \"\""), editions);
        assertTrue(editions.contains("mavenArguments = @(\"-Ptreesitter\")"), editions);
        for (String script : new String[] {"package-release.ps1", "verify-release.ps1"}) {
            assertTrue(Files.readString(scripts.resolve(script)).contains("release-editions.ps1"), script);
        }
    }

    /** The notices name each license file, so no component of an edition is without its license. */
    @Test
    void eachLicenseFileIsInTheNoticesOfItsEdition() throws IOException {
        Path licenses = Path.of("..", "third-party-licenses");
        String notices = Files.readString(Path.of("..", "THIRD_PARTY_NOTICES.txt"));
        String python = Files.readString(licenses.resolve("python-parser/NOTICE.txt"));
        assertTrue(python.contains("tree-sitter") && !notices.contains("tree-sitter"), notices);
        try (var files = Files.walk(licenses)) {
            for (Path file : files.filter(f -> f.toString().endsWith("-LICENSE.txt")).toList()) {
                boolean onlyPython = file.getParent().endsWith("python-parser");
                assertTrue((onlyPython ? python : notices).contains(file.getFileName().toString()), file.toString());
            }
        }
    }

    @Test
    void theToolsHaveFixedVersions() {
        assertTrue(build.contains("org.apache.maven.plugins:maven-help-plugin:3.5.2:evaluate"), build);
        assertFalse(build.contains("help:evaluate"), build);
        assertTrue(build.contains("distribution: microsoft\n"), build);
        workflow.lines().filter(l -> l.contains("uses:"))
                .forEach(l -> assertTrue(l.matches(".*uses: [\\w./-]+@[0-9a-f]{40} # v[\\d.]+"), l));
    }
}
