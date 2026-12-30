package com.codeatlas.parser.ada;

import com.codeatlas.model.Entity;
import com.codeatlas.model.EntityKind;
import com.codeatlas.model.EvidenceKeys;
import com.codeatlas.model.Relationship;
import com.codeatlas.model.RelationshipKind;
import com.codeatlas.parser.api.ParseRequest;
import com.codeatlas.parser.api.ParseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where units start and end, what contains them, and how complex they are. */
class AdaStructureTest {

    /** Each unit with content or complexity as "qualified name start-end complexity". */
    private static List<String> units(ParseResult result) {
        return result.entities().stream()
                .filter(e -> e.kind() != EntityKind.FILE && e.kind() != EntityKind.VARIABLE)
                .map(e -> e.qualifiedName() + " " + e.location().orElseThrow().startLine() + "-"
                        + e.location().get().endLine() + e.attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY)
                        .map(c -> " " + c).orElse(""))
                .sorted().toList();
    }

    private static List<String> variables(ParseResult result) {
        return result.entities().stream().filter(e -> e.kind() == EntityKind.VARIABLE)
                .map(Entity::qualifiedName).sorted().toList();
    }

    @Test
    void anInstanceOnTheNextLineOpensNothing() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                package body P is
                   procedure Free is
                     new Ada.Unchecked_Deallocation (Item, Item_Access);
                   procedure Run is
                   begin
                      if A then
                         Free (X);
                      end if;
                   end Run;
                end P;
                """);
        assertEquals(List.of("P 1-10", "P.Free 2-2", "P.Run 4-9 2"), units(r));
        assertTrue(r.relationships().stream().anyMatch(x -> x.kind() == RelationshipKind.INSTANTIATES
                && x.toId().equals("Ada.Unchecked_Deallocation")));
    }

    @Test
    void aHeaderCanHaveManyLines() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                package body P is
                   function F
                     (Left  : Integer;
                      Right : access function (X : Integer) return Boolean)
                      return Boolean
                   is
                      Count : Integer;
                   begin
                      return Left > 0 and
                        then Right (Left);
                   end F;
                end P;
                """);
        assertEquals(List.of("P 1-12",
                "P.F(Integer,access function (X : Integer) return Boolean) 2-11 2"), units(r));
        assertEquals(List.of(), variables(r), "a parameter is no package state");
    }

    @Test
    void anExpressionFunctionEndsAtItsSemicolon() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                package body P is
                   function A return Boolean is (Is_Open (1) or else Is_Open (2));
                   function B (X : Integer) return Integer
                   is
                     (case X is
                         when 1 => 5,
                         when others => 6);
                   procedure C is null;
                   procedure D is
                   begin
                      null;
                   end D;
                end P;
                """);
        assertEquals(List.of("P 1-13", "P.A 2-2 2", "P.B(Integer) 3-7 3", "P.C 8-8 1", "P.D 9-12 1"), units(r));
        assertTrue(r.relationships().stream().anyMatch(x -> x.kind() == RelationshipKind.CALLS
                && x.fromId().equals("ada:function:P.A") && x.toId().equals("Is_Open")));
    }

    @Test
    void anExpressionFunctionInASpecificationIsPublicAndHasABody() {
        ParseResult r = BothLineEnds.parse("p.ads", """
                package P is
                   function A return Boolean;
                   function B return Boolean is (True);
                   procedure C is abstract;
                private
                   function A return Boolean is
                     (False);
                end P;
                """);
        List<Entity> a = r.entities().stream().filter(e -> e.name().equals("A")).toList();
        assertEquals(List.of("spec", "body"), a.stream()
                .map(e -> e.attribute(Entity.Attributes.ADA_PART).orElseThrow()).toList());
        Entity b = r.entities().stream().filter(e -> e.name().equals("B")).findFirst().orElseThrow();
        assertTrue(b.boolAttribute(Entity.Attributes.EXTERNALLY_EXPOSED, false));
        assertTrue(b.boolAttribute(Entity.Attributes.HAS_SPEC, false));
        assertTrue(b.boolAttribute(Entity.Attributes.HAS_BODY, false));
        assertEquals("1", b.attribute(Entity.Attributes.CYCLOMATIC_COMPLEXITY).orElseThrow());
    }

    @Test
    void operatorsAndChildUnitsHaveTheirFullNames() {
        ParseResult r = BothLineEnds.parse("a-b.adb", """
                procedure A.B is
                   function "=" (L, R : T) return Boolean is
                   begin
                      return L.X = R.X;
                   end "=";
                begin
                   loop
                      exit when Done;
                   end loop;
                end A.B;
                """);
        assertEquals(List.of("A.B 1-10 3", "A.B.\"=\"(T,T) 2-5 1"), units(r));
        assertEquals("B", r.entities().stream().filter(e -> e.qualifiedName().equals("A.B")).findFirst()
                .orElseThrow().name());
    }

    @Test
    void aSeparateBodyBelongsToTheUnitThatItNames() {
        ParseResult parent = BothLineEnds.parse("p.adb", """
                package body P is
                   procedure Run (X : Integer) is separate;
                   procedure Last is
                   begin
                      null;
                   end Last;
                end P;
                """);
        ParseResult body = BothLineEnds.parse("p-run.adb", """
                separate (P)
                procedure Run (X : Integer) is
                begin
                   null;
                end Run;
                """);
        assertEquals(List.of("P 1-7", "P.Last 3-6 1"), units(parent));
        assertEquals(List.of("P.Run(Integer) 2-5 1"), units(body));
        Relationship contains = parent.relationships().stream()
                .filter(x -> x.kind() == RelationshipKind.CONTAINS && x.toId().contains("Run")).findFirst().orElseThrow();
        assertEquals("ada:package:P", contains.fromId());
        assertEquals("ada:procedure:P.Run(Integer)", contains.toId());
        assertTrue(body.entities().stream().anyMatch(e -> e.id().equals(contains.toId())));
    }

    @Test
    void tasksAndProtectedObjectsContainTheirCode() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                package body P is
                   procedure Run is
                      task Worker;
                      task body Worker is
                      begin
                         select
                            accept Start (X : Integer) do
                               if X > 0 then
                                  null;
                               end if;
                            end Start;
                         or
                            terminate;
                         end select;
                      end Worker;
                   begin
                      if A then
                         null;
                      end if;
                   end Run;
                   protected body Lock is
                      entry Take when Free is
                      begin
                         Free := False;
                      end Take;
                      procedure Give is
                      begin
                         Free := True;
                      end Give;
                   end Lock;
                end P;
                """);
        assertEquals(List.of("P 1-31", "P.Lock 21-30", "P.Lock.Give 26-29 1", "P.Run 2-20 2",
                "P.Run.Worker 3-3", "P.Run.Worker 4-15"), units(r));
    }

    @Test
    void blocksAndLocalPackagesDoNotEndTheirSubprogram() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                with Q; use Q;
                procedure P is
                   package Local is
                      procedure Go;
                   end Local;
                   package body Local is
                      procedure Go is begin null; end Go;
                   end Local;
                   type R is
                      record
                         A : Integer;
                         B : Boolean;
                      end record;
                begin
                   Again :
                   declare
                      C : Character := '"';
                   begin
                      if C = '"' and then C /= ';' then -- a quote " here
                         begin
                            Local.Go;
                         end;
                      end if;
                   end Again;
                   while X loop
                      null;
                   end loop;
                end;
                """);
        assertEquals(List.of("P 2-28 4", "P.Local 3-5", "P.Local 6-8", "P.Local.Go 4-4", "P.Local.Go 7-7 1"), units(r));
        assertEquals(List.of(), variables(r));
        assertEquals(1, r.relationships().stream().filter(x -> x.kind() == RelationshipKind.CALLS
                && x.fromId().equals("ada:procedure:P")).count());
    }

    @Test
    void useClauseBelongsToTheUnitAroundIt() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                with A; use A; use type A.T;
                package body P is
                   use A.B,
                      A.C;
                   for T use (X => 1);
                   for T'Size use 8;
                   use all type A.T;
                   procedure Q is
                      package L renames A.Long;
                      use L;
                   begin
                      declare
                         use A.D;
                      begin
                         null;
                      end;
                   end Q;
                end P;
                """);
        assertEquals(List.of("file:p.adb A 1", "ada:package:P A.B 3", "ada:package:P A.C 4",
                        "ada:procedure:P.Q L 10", "ada:procedure:P.Q A.D 13"),
                r.relationships().stream().filter(x -> x.attributes().containsKey(EvidenceKeys.CLAUSE))
                        .map(x -> x.fromId() + " " + x.toId() + " " + x.location().orElseThrow().startLine()).toList());
    }

    @Test
    void onlyAContextClauseIsAnImport() {
        ParseResult r = BothLineEnds.parse("p.ads", """
                with A,
                     B.C; use A;
                private with D;
                limited with E; with F;
                generic
                   with procedure Visit (X : Integer;
                                         Y : Integer);
                   with package G is new H (<>);
                package P is
                   procedure Fast
                     with Inline;
                   function Slow return Integer with Import;
                end P;
                """);
        assertEquals(List.of("A", "B.C", "D", "E", "F", "use A"), r.relationships().stream()
                .filter(x -> x.kind() == RelationshipKind.IMPORTS)
                .map(x -> x.attributes().getOrDefault(EvidenceKeys.CLAUSE, "") + " " + x.toId())
                .map(String::strip).toList());
        assertEquals(List.of("P 9-13", "P.Fast 10-10", "P.Slow 12-12"), units(r));
        assertEquals(List.of(), variables(r));
    }

    @Test
    void aFileWithAnErrorKeepsTheUnitsAfterTheError() {
        ParseResult r = BothLineEnds.parse("p.adb", """
                package body P is
                   procedure A is
                   begin
                      if X then
                         begin
                      end if;
                   end A;
                   procedure B (X : Integer is
                   begin
                      null;
                   end Wrong;
                   end B;
                   procedure C is
                   begin
                      null;
                   end C;
                end P;
                """);
        assertTrue(units(r).containsAll(List.of("P 1-17", "P.A 2-7 2", "P.C 13-16 1")), units(r).toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "end", "end;", "end end;", "procedure", "procedure is", "function \"", "package body",
        "package P is new", "separate (", "separate () procedure is begin end;", "with", "with ;", "with A", "is", "begin begin",
        "task body is", "protected", "entry", "accept", "accept X do", "end record;", "type T is record", ")))(((", "'",
        "X'", "'''", "\uFEFFwith A;", "#if X then", "procedure A renames", "procedure A. is begin end;", "procedure .B is",
        "package A renames B; procedure C is", "function F is (", "function F is (1", "declare", "generic", "16#", "1..2"})
    void aBrokenFileIsReadToItsEnd(String text) {
        BothLineEnds.parse("a.adb", text);
        BothLineEnds.parse("a.ads", "package P is\n" + text + "\nprocedure Q;\nend P;\n");
    }

    @Test
    void deepNestingNeedsNoDeepStack() {
        int depth = 1_000;
        String text = "procedure A is\n".repeat(depth) + "begin null; end A;\n".repeat(depth);
        ParseResult r = new AdaLanguageParser().parse(new ParseRequest("a.adb", Path.of("a.adb"), text, "hash", "ada"));
        List<Entity> all = r.entities().stream().filter(e -> e.kind() == EntityKind.PROCEDURE).toList();
        assertEquals(depth, all.size());
        assertTrue(all.stream().allMatch(e -> e.location().orElseThrow().startLine()
                + e.location().get().endLine() == 2 * depth + 1));
        assertFalse(r.hasErrors());
    }
}
