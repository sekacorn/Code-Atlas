package com.codeatlas.core;

import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.model.SoftwareModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Links from Ada names to the packages of the repository, and the names that must get no link. */
class AdaPackageLinksTest {

    @TempDir
    Path repo;

    @BeforeEach
    void library() throws IOException {
        write("lib.ads", "package Lib is\nend Lib;\n");
        write("lib-text.ads", """
                package Lib.Text is
                   type Line is new Integer;
                   procedure Put (X : Integer);
                   procedure Show (X : Integer);
                   procedure Show (X : Float);
                   package Colors is
                      procedure Red;
                   end Colors;
                end Lib.Text;
                """);
        write("lib-lists.ads", """
                generic
                   type T is private;
                package Lib.Lists is
                   procedure Add (X : T);
                end Lib.Lists;
                """);
        write("other.ads", """
                package Other is
                   procedure Put (X : Integer);
                   procedure Red;
                   procedure Add (X : Integer);
                end Other;
                """);
    }

    @Test
    void withAndUseClausesReachChildPackages() throws IOException {
        write("main.adb", """
                with Lib.Text, Other; use Lib.Text;
                procedure Main is
                   use Colors;
                begin
                   null;
                end Main;
                """);
        assertEquals(List.of("with 1 Lib.Text", "with 1 Other", "use 1 Lib.Text", "use 3 Lib.Text.Colors"), imports("main.adb"));
    }

    @Test
    void lastPartOfANameIsNotEnough() throws IOException {
        write("main.adb", """
                with Ada.Text; use Ada.Text;
                with Text;
                with Ada.Other;
                procedure Main is
                   package T renames Ada.Text;
                begin
                   Ada.Other.Put (1);
                   T.Put (1);
                end Main;
                """);
        assertEquals(List.of(), imports("main.adb"));
        assertEquals(List.of(), linked(RelationshipKind.RENAMES));
        assertEquals(List.of(), linked(RelationshipKind.CALLS));
    }

    @Test
    void unitWithoutAWithClauseIsNotVisible() throws IOException {
        write("main.adb", """
                procedure Main is
                   package T renames Lib.Text;
                   use Lib.Text;
                begin
                   null;
                end Main;
                """);
        assertEquals(List.of(), imports("main.adb"));
        assertEquals(List.of(), linked(RelationshipKind.RENAMES));
    }

    @Test
    void renamedPackageIsFollowed() throws IOException {
        write("main.adb", """
                with Lib.Text;
                procedure Main is
                   package T renames Lib.Text;
                   package C renames T.Colors;
                   procedure Print (X : Integer) renames T.Put;
                   use C;
                begin
                   T.Put (1);
                   C.Red;
                end Main;
                """);
        assertEquals(List.of("with 1 Lib.Text", "use 6 Lib.Text.Colors"), imports("main.adb"));
        assertEquals(List.of("3 Lib.Text", "4 Lib.Text.Colors", "5 Lib.Text.Put(Integer)"), linked(RelationshipKind.RENAMES));
        assertEquals(List.of("8 Lib.Text.Put(Integer)", "9 Lib.Text.Colors.Red"), linked(RelationshipKind.CALLS));
    }

    @Test
    void renamedLibraryUnitIsFollowed() throws IOException {
        write("short.ads", "with Lib.Text;\npackage Short renames Lib.Text;\n");
        write("main.adb", """
                with Short;
                procedure Main is
                begin
                   Short.Put (1);
                   Short.Colors.Red;
                end Main;
                """);
        assertEquals(List.of("with 1 Lib.Text"), imports("main.adb"));
        assertEquals(List.of("4 Lib.Text.Put(Integer)", "5 Lib.Text.Colors.Red"), linked(RelationshipKind.CALLS));
    }

    @Test
    void renamingInTheSpecificationCountsInTheBodyAndForOthers() throws IOException {
        write("shop.ads", """
                with Lib.Text;
                package Shop is
                   package T renames Lib.Text;
                   procedure Open;
                end Shop;
                """);
        write("shop.adb", """
                package body Shop is
                   procedure Open is
                   begin
                      T.Put (1);
                   end Open;
                end Shop;
                """);
        write("main.adb", """
                with Shop;
                procedure Main is
                begin
                   Shop.T.Colors.Red;
                end Main;
                """);
        assertEquals(List.of("4 Lib.Text.Colors.Red", "4 Lib.Text.Put(Integer)"), linked(RelationshipKind.CALLS));
    }

    @Test
    void renamingInOneProgramDoesNotCountInAnotherWithTheSameName() throws IOException {
        write("a/test.adb", """
                with Lib.Text;
                procedure Test is
                   package T renames Lib.Text;
                begin
                   null;
                end Test;
                """);
        write("b/test.adb", """
                with T;
                procedure Test is
                begin
                   T.Put (1);
                end Test;
                """);
        assertEquals(List.of(), linked(RelationshipKind.CALLS).stream().filter(c -> c.contains("Lib")).toList());
    }

    @Test
    void variableHidesAPackage() throws IOException {
        write("main.adb", """
                with Other;
                with Things;
                procedure Main (Lib : Things.T) is
                   Other : Things.T;
                begin
                   Other.Red;
                end Main;
                """);
        Relationship call = scan().relationships().stream()
                .filter(r -> r.kind() == RelationshipKind.CALLS && !r.resolved()).findFirst().orElseThrow();
        assertEquals("true", call.attributes().get(EvidenceKeys.QUALIFIER_IS_OBJECT));
    }

    @Test
    void instanceLeadsToItsGenericPackage() throws IOException {
        write("main.adb", """
                with Lib.Lists;
                procedure Main is
                   package Numbers is new Lib.Lists (Integer);
                begin
                   Numbers.Add (1);
                end Main;
                """);
        assertEquals(List.of("3 Lib.Lists"), linked(RelationshipKind.INSTANTIATES));
        assertEquals(List.of("5 Lib.Lists.Add(T)"), linked(RelationshipKind.CALLS));
    }

    @Test
    void packageInTwoDirectoriesIsNotCertain() throws IOException {
        write("one/mylib.ads", "package Mylib is\nend Mylib;\n");
        write("two/mylib.ads", "package Mylib is\nend Mylib;\n");
        write("os/sys__unix.ads", "package Sys is\nend Sys;\n");
        write("os/sys__windows.ads", "package Sys is\nend Sys;\n");
        write("main.adb", "with Mylib;\nwith Sys;\nprocedure Main is\nbegin\n   null;\nend Main;\n");
        assertEquals(List.of("with 2 Sys"), imports("main.adb"));
    }

    @Test
    void nestedPackageHidesALibraryUnit() throws IOException {
        write("main.adb", """
                with Other;
                procedure Main is
                   package Other is
                      procedure Red;
                   end Other;
                   use Other;
                begin
                   Other.Red;
                end Main;
                """);
        assertEquals(List.of("with 1 Other", "use 6 Main.Other"), imports("main.adb"));
        assertEquals(List.of("8 Main.Other.Red"), linked(RelationshipKind.CALLS));
    }

    @Test
    void renamingOfItselfEnds() throws IOException {
        write("main.adb", """
                procedure Main is
                   package A renames B;
                   package B renames A;
                   package C renames C.D;
                   use A; use B; use C;
                begin
                   A.Put (1);
                   C.Put (1);
                end Main;
                """);
        assertEquals(List.of(), imports("main.adb"));
        assertEquals(List.of(), linked(RelationshipKind.RENAMES));
    }

    @Test
    void useClauseWithoutAPackageLeavesNothing() throws IOException {
        write("main.adb", "with Ada.Text_IO; use Ada.Text_IO;\nprocedure Main is\nbegin\n   null;\nend Main;\n");
        assertTrue(scan().relationships().stream().noneMatch(AdaPackages::isUseClause));
    }

    // ---- helpers ----

    private void write(String file, String text) throws IOException {
        Path path = repo.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private SoftwareModel scan() {
        return CodeAtlasPipeline.withDiscoveredParsers().run(repo, PipelineConfig.defaults()).model();
    }

    private List<String> imports(String file) {
        SoftwareModel model = scan();
        return model.relationships().stream()
                .filter(r -> r.kind() == RelationshipKind.IMPORTS && r.resolved())
                .filter(r -> r.location().orElseThrow().filePath().equals(file))
                .map(r -> r.attributes().getOrDefault(EvidenceKeys.CLAUSE, "with") + " "
                        + r.location().orElseThrow().startLine() + " "
                        + model.entity(r.toId()).orElseThrow().qualifiedName()).toList();
    }

    /** The line and the target of each link. */
    private List<String> linked(RelationshipKind kind) {
        SoftwareModel model = scan();
        return model.relationships().stream().filter(r -> r.kind() == kind && r.resolved())
                .map(r -> r.location().orElseThrow().startLine() + " "
                        + model.entity(r.toId()).orElseThrow().qualifiedName()).sorted().toList();
    }

    /** A call with the name of the package is no call of the procedure around it, although the last names are the same. */
    @Test
    void aProcedureCanCallProceduresWithItsOwnNameInOtherPackages() throws IOException {
        write("main.ads", "package Main is\n   procedure Put (X : Integer);\nend Main;\n");
        write("main.adb", """
                with Lib.Text, Other;
                package body Main is
                   procedure Put (X : Integer) is
                   begin
                      Lib.Text.Put (X);
                      Other.Put (X);
                      Main.Put (X);
                   end Put;
                end Main;
                """);
        assertEquals(List.of("5 Lib.Text.Put(Integer)", "6 Other.Put(Integer)"), linked(RelationshipKind.CALLS));
    }
}
