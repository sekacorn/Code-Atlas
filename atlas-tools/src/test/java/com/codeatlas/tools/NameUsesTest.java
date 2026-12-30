package com.codeatlas.tools;

import com.codeatlas.index.AtlasStore;
import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import com.codeatlas.model.SourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which uses are certain, which are only possible, and how a user of a package writes a name. */
class NameUsesTest {

    private static final String CART = "python:type:src.shop.cart.Cart";

    @TempDir
    Path work;
    private final SoftwareModel model = new SoftwareModel();

    private AtlasToolApi open() {
        Path index = work.resolve("atlas");
        try (AtlasStore store = AtlasStore.atPath(index)) {
            store.persistCompletedScan(store.beginScan("s", "repo", 1), model, Map.of(), List.of(), Set.of(),
                    Map.of());
        }
        return AtlasToolApi.open(index);
    }

    private void module(String path, String name) {
        model.addEntity(Entity.builder(EntityKind.FILE, path.substring(path.lastIndexOf('/') + 1)).qualifiedName(path)
                .language("python").location(SourceLocation.ofFile(path)).build());
        add(EntityKind.NAMESPACE, name, path, "file:" + path);
    }

    private String add(EntityKind kind, String name, String path, String parent) {
        Entity e = Entity.builder(kind, name.substring(name.lastIndexOf('.') + 1)).qualifiedName(name).language("python")
                .location(SourceLocation.of(path, 1, 9)).build();
        model.addEntity(e);
        model.addRelationship(Relationship.builder(RelationshipKind.CONTAINS, parent, e.id()).build());
        return e.id();
    }

    private void unresolved(RelationshipKind kind, String from, String name, String file, int line, String... attributes) {
        Relationship.Builder r = Relationship.builder(kind, from, name).resolved(false)
                .location(SourceLocation.of(file, line, line));
        for (int i = 0; i < attributes.length; i += 2) {
            r.attribute(attributes[i], attributes[i + 1]);
        }
        model.addRelationship(r.build());
    }

    /** A package that passes Cart on, and one test with a call that has a full name and one that has not. */
    private void shop() {
        module("src/shop/__init__.py", "src.shop");
        module("src/shop/cart.py", "src.shop.cart");
        module("tests/test_cart.py", "tests.test_cart");
        add(EntityKind.CLASS, "src.shop.cart.Cart", "src/shop/cart.py", "python:namespace:src.shop.cart");
        String one = add(EntityKind.FUNCTION, "tests.test_cart.test_one", "tests/test_cart.py", "python:namespace:tests.test_cart");
        String two = add(EntityKind.FUNCTION, "tests.test_cart.test_two", "tests/test_cart.py", "python:namespace:tests.test_cart");
        unresolved(RelationshipKind.IMPORTS, "file:src/shop/__init__.py", "src.shop.cart.Cart", "src/shop/__init__.py", 1,
                EvidenceKeys.TYPE_NAME, "src.shop.cart.Cart", EvidenceKeys.LOCAL_NAME, "Cart");
        unresolved(RelationshipKind.CALLS, one, "Cart", "tests/test_cart.py", 4,
                EvidenceKeys.CALL_NAME, "Cart", EvidenceKeys.ABSOLUTE_NAME, "shop.Cart");
        unresolved(RelationshipKind.CALLS, one, "Cart", "tests/test_cart.py", 5, EvidenceKeys.CALL_NAME, "Cart");
        unresolved(RelationshipKind.CALLS, two, "Cart", "tests/test_cart.py", 8, EvidenceKeys.CALL_NAME, "Cart");
        unresolved(RelationshipKind.CALLS, two, "Cart", "tests/test_cart.py", 9,
                EvidenceKeys.CALL_NAME, "Cart", EvidenceKeys.ABSOLUTE_NAME, "library.Cart");
    }

    private static List<String> text(List<NameUses.Use> uses) {
        return uses.stream().map(u -> u.kind() + " " + u.user().name() + " " + u.line() + " " + u.written()).toList();
    }

    @Test
    void eachUserIsInOneListOnly() {
        shop();
        try (AtlasToolApi api = open()) {
            NameUses.Uses uses = api.getNameUses().usersOf(CART);
            assertEquals(List.of("IMPORTS __init__.py 1 ", "CALLS test_one 4 shop.Cart"), text(uses.proven()));
            assertEquals(List.of("CALLS test_two 8 "), text(uses.possible()), "a call of a library is not possible");
            assertEquals(List.of("shop.Cart"), api.getNameUses().packageNamesOf(CART).stream()
                    .map(NameUses.PackageName::name).toList());
            assertTrue(api.getNameUses().recordsFullPythonNames());
        }
    }

    @Test
    void onlyAPackageFileMakesANameAvailable() {
        shop();
        unresolved(RelationshipKind.IMPORTS, "file:tests/test_cart.py", "shop.Cart", "tests/test_cart.py", 1,
                EvidenceKeys.TYPE_NAME, "shop.Cart", EvidenceKeys.LOCAL_NAME, "Cart");
        try (AtlasToolApi api = open()) {
            assertEquals(1, api.getNameUses().packageNamesOf(CART).size());
        }
    }

    @Test
    void aNameWithoutACallIsAUseWithItsForm() {
        shop();
        model.addRelationship(Relationship.builder(RelationshipKind.CONTAINS, "file:src/shop/cart.py",
                "python:namespace:src.shop.cart").attribute(EvidenceKeys.NAMES_IN_FILE,
                "hint\tpython:namespace:src.shop.cart\tsrc.shop.cart.Cart\t3,7\nbroken line").build());
        try (AtlasToolApi api = open()) {
            assertTrue(text(api.getNameUses().usersOf(CART).proven())
                    .containsAll(List.of("HINT cart 3 ", "HINT cart 7 ")), "" + api.getNameUses().usersOf(CART));
        }
    }

    @Test
    void anOldScanSaysThatItHasNoFullNames() {
        module("src/shop/cart.py", "src.shop.cart");
        try (AtlasToolApi api = open()) {
            assertFalse(api.getNameUses().recordsFullPythonNames());
        }
    }

    @Test
    void pythonNamesAreShownAsUsersImportThem() {
        shop();
        try (AtlasToolApi api = open()) {
            assertEquals("shop.cart.Cart", api.shownPythonName("src.shop.cart.Cart"));
            assertEquals("tests.test_cart", api.shownPythonName("tests.test_cart"));
            assertEquals("shop.cart.Cart", api.shownName(api.searchByRelevance("shop.cart.cart", null, null, 1).value().get(0)));
            assertEquals("src.shop.cart.Cart", api.searchEntities("Cart", "CLASS", null, 1).value().get(0).qualifiedName(),
                    "the names of the tools do not change");
        }
    }
}
