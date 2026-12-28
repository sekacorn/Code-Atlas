package com.codeatlas.onboarding;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileRoleTest {

    @ParameterizedTest
    @CsvSource({
            "src/app/db.py, SOURCE",
            "app.py, SOURCE",
            "src/app/testing.py, SOURCE",          // a test helper that users import, not a test
            "src/app/latest_news.py, SOURCE",      // contains 'test_' but does not start with it
            "src/contest/entry.py, SOURCE",        // folder names must match completely
            "src/tests.py, SOURCE",                // only folders use the folder names
            "tests/helpers.py, TEST",
            "pkg/test/data.py, TEST",
            "src/app/test_db.py, TEST",
            "src/app/db_test.py, TEST",
            "conftest.py, TEST",
            "docs/conf.py, DOCS",
            "Docs/conf.py, DOCS",
            "docs\\conf.py, DOCS",
            "examples/shop/app.py, EXAMPLE",
            "examples/shop/tests/test_app.py, EXAMPLE", // the outermost folder decides
            "tests/examples/app.py, TEST",
            "scripts/release.py, TOOLING",
            "setup.py, TOOLING",
            "noxfile.py, TOOLING"})
    void roleComesFromTheOutermostKnownFolderThenTheFileName(String path, FileRole role) {
        assertEquals(role, FileRole.of(path));
    }
}
