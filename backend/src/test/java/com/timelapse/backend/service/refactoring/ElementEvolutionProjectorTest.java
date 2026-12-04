package com.timelapse.backend.service.refactoring;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ElementEvolutionProjectorTest {
    final ObjectMapper mapper=new ObjectMapper();
    final ElementEvolutionProjector projector=new ElementEvolutionProjector();
    ArrayNode locations(String type,String path,String signature,String description,int start,int end) {
        var result=mapper.createArrayNode();
        var node=result.addObject().put("filePath",path).put("codeElement",signature).put("description",description)
                .put("startLine",start).put("endLine",end).put("startColumn",1).put("endColumn",2);
        if(type!=null)node.put("codeElementType",type);
        return result;
    }
    @Test void renameAndMoveStoreDistinctSnapshotsWithoutConflatingOverloads() {
        var before=locations("METHOD_DECLARATION","A.java","public compute(value int) : int","original method declaration",2,5);
        var after=locations("METHOD_DECLARATION","B.java","public calculate(value int) : int","moved method declaration",4,7);
        var link=projector.project("MOVE_AND_RENAME_OPERATION",before,after).getFirst();
        assertEquals("MOVE_RENAME",link.relation());assertEquals("CONFIRMED",link.confidence());
        assertNotEquals(ElementEvolutionProjector.identity(1,"a".repeat(40),link.before()),ElementEvolutionProjector.identity(1,"b".repeat(40),link.after()));
        var overloaded=locations("METHOD_DECLARATION","A.java","public compute(value String) : int","original method declaration",2,5);
        assertNotEquals(ElementEvolutionProjector.identity(1,"a".repeat(40),link.before()),ElementEvolutionProjector.identity(1,"a".repeat(40),projector.project("RENAME_METHOD",overloaded,after).getFirst().before()));
    }
    @Test void extractionCreatesABranchAndSourceContinuationWithoutLinkingCallsOrStatements() {
        var before=locations("METHOD_DECLARATION","A.java","compute()","source method declaration before extraction",2,12);
        before.addAll(locations("RETURN_STATEMENT","A.java","return value;","extracted code from source method declaration",8,8));
        var after=locations("METHOD_DECLARATION","B.java","fee()","extracted method declaration",3,5);
        after.addAll(locations("METHOD_DECLARATION","A.java","compute()","source method declaration after extraction",2,9));
        after.addAll(locations("METHOD_INVOCATION","A.java","fee()","extracted method invocation",5,5));
        var links=projector.project("EXTRACT_AND_MOVE_OPERATION",before,after);
        assertEquals(2,links.size());
        assertTrue(links.stream().anyMatch(l->l.relation().equals("EXTRACT") && l.after().filePath().equals("B.java")));
        assertTrue(links.stream().anyMatch(l->l.relation().equals("CONTINUE") && l.after().signature().equals("compute()")));
        assertTrue(links.stream().allMatch(l->l.confidence().equals("CONFIRMED")));
    }
    @Test void declarationChangesPreserveTheElementRelationship() {
        var before=locations("METHOD_DECLARATION","A.java","compute()","original method declaration",2,4);
        var after=locations("METHOD_DECLARATION","A.java","compute()","method declaration with added annotation",2,5);
        var links=projector.project("ADD_METHOD_ANNOTATION",before,after);
        assertEquals(1,links.size());
        assertEquals("CHANGE",links.getFirst().relation());
        assertEquals("CONFIRMED",links.getFirst().confidence());
    }
    @Test void ambiguousDeclarationsNeverCreateCartesianConfirmedLinks() {
        var before=locations("METHOD_DECLARATION","A.java","compute()","original method declaration",2,4);
        before.addAll(locations("METHOD_DECLARATION","A.java","compute()","original method declaration",10,12));
        var after=locations("METHOD_DECLARATION","B.java","compute()","moved method declaration",2,4);
        assertTrue(projector.project("MOVE_OPERATION",before,after).isEmpty());
    }
    @Test void legacyLocationsAreInferredAndUnsafeOrNonElementLocationsAreIgnored() {
        var legacy=locations(null,"A.java","old()","original method declaration",2,4);
        var current=locations("METHOD_DECLARATION","A.java","newName()","renamed method declaration",2,4);
        assertEquals("INFERRED",projector.project("RENAME_METHOD",legacy,current).getFirst().confidence());
        assertTrue(projector.project("RENAME_METHOD",locations("METHOD_INVOCATION","A.java","old()","method invocation",2,2),current).isEmpty());
        assertTrue(projector.project("RENAME_METHOD",locations("METHOD_DECLARATION","../A.java","old()","original method declaration",2,4),current).isEmpty());
        assertTrue(projector.project("ADD_VARIABLE_ANNOTATION",legacy,current).isEmpty());
    }
}
