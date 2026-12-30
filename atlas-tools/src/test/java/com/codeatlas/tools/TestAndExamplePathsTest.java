package com.codeatlas.tools;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one rule that every report and page uses to keep tests and examples apart. */
class TestAndExamplePathsTest {

    @Test
    void aTestIsKnownByItsPath() {
        assertTrue(FileRole.isTest("src/test/java/com/example/PetClinicIntegrationTests.java"));
        assertTrue(FileRole.isTest("tests/test_core.py"));
        assertTrue(FileRole.isTest("testsuite/core/main.adb"));
        assertTrue(FileRole.isTest("examples/tutorial/tests/test_blog.py"));
        assertTrue(FileRole.isTest("src/pkg/test_thing.py"));
        assertFalse(FileRole.isTest("src/main/java/com/example/Contest.java"));
        assertFalse(FileRole.isTest("src/main/java/com/example/test/Runner.java"));
        assertFalse(FileRole.isTest("src/testing.py"));
        assertFalse(FileRole.isTest(""));
    }

    @Test
    void anExampleIsInAnExampleFolderAndNotInAPackageWithThatName() {
        assertTrue(FileRole.isExample("examples/aliases/aliases.py"));
        assertTrue(FileRole.isExample("samples/shop/src/main/java/com/example/Shop.java"));
        assertFalse(FileRole.isExample("src/main/java/org/springframework/samples/petclinic/Owner.java"));
        assertFalse(FileRole.isExample("examples/tutorial/tests/test_blog.py"));
        assertFalse(FileRole.isExample("src/click/core.py"));
        assertFalse(FileRole.isExample("java/com/example/mission/Runner.java"));
        assertTrue(FileRole.isExample("examples/com/example/Runner.java"));
    }
}
