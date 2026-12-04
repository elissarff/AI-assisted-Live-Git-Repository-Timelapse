package com.timelapse.backend.service.refactoring;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.timelapse.backend.entity.RepositoryEntity;
import com.timelapse.backend.repository.RepositoryJpaRepository;
import com.timelapse.backend.service.git.*;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.eclipse.jgit.api.Git;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="AI_TEST_DATABASE_URL",matches=".+")
class ElementEvolutionServiceTest {
    @TempDir Path directory;
    HikariDataSource pool;
    JdbcTemplate jdbc;
    String schema;
    final ObjectMapper mapper=new ObjectMapper();
    final UUID key=UUID.randomUUID(),otherKey=UUID.randomUUID();
    String root,rename,unchanged,move,extract,otherBranch;
    ElementEvolutionService service;
    @BeforeEach void setup() throws Exception {
        schema="evolution_"+UUID.randomUUID().toString().replace("-","");
        var config=new HikariConfig();config.setJdbcUrl(System.getenv("AI_TEST_DATABASE_URL"));
        config.setUsername(System.getenv().getOrDefault("AI_TEST_DATABASE_USER",System.getProperty("user.name")));config.setMaximumPoolSize(4);
        pool=new HikariDataSource(config);jdbc=new JdbcTemplate(pool);jdbc.execute("CREATE SCHEMA "+schema);pool.close();
        config.setConnectionInitSql("SET search_path TO "+schema);pool=new HikariDataSource(config);jdbc=new JdbcTemplate(pool);
        Flyway.configure().dataSource(pool).schemas(schema).load().migrate();
        try(var git=Git.init().setInitialBranch("main").setDirectory(directory.toFile()).call()) {
            write("src/Calc.java",calc("old"));root=commit(git,"Initial");
            write("src/Calc.java",calc("compute"));rename=commit(git,"Rename calculation");
            write("README.md","Unrelated documentation\n");unchanged=commit(git,"Document calculation");
            write("src/Calc.java","class Calc {}\n");write("src/Math.java",calc("compute").replace("class Calc","class Math"));move=commit(git,"Move calculation");
            write("src/Math.java","class Math {\n int compute(int n) {\n  return fee(n);\n }\n int fee(int n) {\n  return n * 2;\n }\n}\n");extract=commit(git,"Extract fee");
            git.checkout().setCreateBranch(true).setName("other").setStartPoint(root).call();
            write("src/Calc.java",calc("branchOnly"));otherBranch=commit(git,"Other branch rename");
        }
        for(var pair:List.of(Map.entry(key,"test"),Map.entry(otherKey,"other"))) jdbc.update("INSERT INTO repositories(repo_key,name,remote_url,local_git_directory,created_at,updated_at) VALUES (?,?,?,?,now(),now())",pair.getKey(),pair.getValue(),pair.getValue(),directory.resolve(".git").toString());
        for(String sha:List.of(root,rename,unchanged,move,extract,otherBranch))jdbc.update("INSERT INTO refactoring_jobs(repository_id,commit_sha,status) VALUES (1,?,'COMPLETED')",sha);
        detect(rename,root,"RENAME_METHOD",location("src/Calc.java","old(int)","original method declaration",2,4),location("src/Calc.java","compute(int)","renamed method declaration",2,4));
        detect(move,unchanged,"MOVE_OPERATION",location("src/Calc.java","compute(int)","original method declaration",2,4),location("src/Math.java","compute(int)","moved method declaration",2,4));
        var after=location("src/Math.java","fee(int)","extracted method declaration",5,7);
        after.addAll(location("src/Math.java","compute(int)","source method declaration after extraction",2,4));
        detect(extract,move,"EXTRACT_OPERATION",location("src/Math.java","compute(int)","source method declaration before extraction",2,4),after);
        detect(otherBranch,root,"RENAME_METHOD",location("src/Calc.java","old(int)","original method declaration",2,4),location("src/Calc.java","branchOnly(int)","renamed method declaration",2,4));
        var repositories=mock(RepositoryJpaRepository.class);
        for(var pair:List.of(Map.entry(key,1L),Map.entry(otherKey,2L))) {
            var repo=mock(RepositoryEntity.class);when(repo.getId()).thenReturn(pair.getValue());when(repo.getLocalGitDirectory()).thenReturn(directory.resolve(".git").toString());
            when(repositories.findByRepoKey(pair.getKey())).thenReturn(Optional.of(repo));
        }
        var gitService=new GitRepositoryService();
        var mining=new GitMiningService(gitService,new GitCommitService(),null,new GitFileService(),null,null);
        service=new ElementEvolutionService(repositories,gitService,mining,jdbc,mapper,new ElementEvolutionProjector(),new DataSourceTransactionManager(pool));
    }
    @AfterEach void cleanup() { if(pool!=null){jdbc.execute("DROP SCHEMA "+schema+" CASCADE");pool.close();} }
    void write(String path,String text)throws Exception{var file=directory.resolve(path);Files.createDirectories(file.getParent());Files.writeString(file,text);}
    String commit(Git git,String message)throws Exception{git.add().addFilepattern(".").call();return git.commit().setMessage(message).setAuthor("Test","test@example.com").call().getName();}
    static String calc(String name){return "class Calc {\n int "+name+"(int n) {\n  return n * 2;\n }\n}\n";}
    ArrayNode location(String path,String signature,String description,int start,int end){var a=mapper.createArrayNode();a.addObject().put("filePath",path).put("codeElementType","METHOD_DECLARATION").put("codeElement",signature).put("description",description).put("startLine",start).put("endLine",end).put("startColumn",1).put("endColumn",2);return a;}
    void detect(String sha,String parent,String type,ArrayNode before,ArrayNode after)throws Exception {
        Long job=jdbc.queryForObject("SELECT id FROM refactoring_jobs WHERE repository_id=1 AND commit_sha=?",Long.class,sha);
        jdbc.update("INSERT INTO detected_refactorings(job_id,parent_sha,type,description,before_locations,after_locations) VALUES (?,?,?,?,?::jsonb,?::jsonb)",job,parent,type,type,before.toString(),after.toString());
    }
    @Test void followsRenameMoveExtractionAndInferredUnchangedSpanWithIdempotentStorage() throws Exception {
        assertEquals(3,service.index(key,extract).get("indexedThisRequest"));
        assertEquals(0,service.index(key,extract).get("indexedThisRequest"));
        assertEquals(4,jdbc.queryForObject("SELECT count(*) FROM code_element_links",Integer.class));
        var choices=service.graph(key,extract,"src/Math.java",null);
        assertEquals(2,choices.elements().size());
        String id=choices.elements().stream().filter(n->n.signature().equals("compute(int)")).findFirst().orElseThrow().id();
        var graph=service.graph(key,extract,"src/Math.java",id);
        assertEquals(5,graph.links().size());
        assertEquals(4,graph.links().stream().filter(e->e.confidence().equals("CONFIRMED")).count());
        assertEquals(1,graph.links().stream().filter(e->e.confidence().equals("INFERRED")).count());
        assertTrue(graph.links().stream().anyMatch(e->e.relation().equals("EXTRACT")));
        assertTrue(graph.nodes().stream().anyMatch(n->n.signature().equals("old(int)")));
        assertTrue(graph.nodes().stream().anyMatch(n->n.signature().equals("fee(int)") && n.startLine()==5));
        assertFalse(graph.nodes().stream().anyMatch(n->n.signature().contains("branchOnly")));
        assertEquals(5,graph.coverage().get("commits"));
        assertEquals(0L,graph.coverage().get("unindexedRefactorings"));
    }
    @Test void branchAndHistoricalScopesNeverLeakFutureOrOtherRepositoryElements() throws Exception {
        service.index(key,extract);service.index(key,otherBranch);
        var old=service.graph(key,rename,"src/Calc.java",null);
        String id=old.elements().getFirst().id();
        var graph=service.graph(key,rename,"src/Calc.java",id);
        assertEquals(1,graph.links().size());
        assertFalse(graph.nodes().stream().anyMatch(n->n.filePath().equals("src/Math.java")));
        assertTrue(service.graph(key,root,"src/Calc.java",null).elements().isEmpty());
        var denied=assertThrows(ResponseStatusException.class,()->service.graph(otherKey,extract,"src/Math.java",id));
        assertEquals(404,denied.getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->service.graph(key,extract,"../secret",null));
        assertThrows(ResponseStatusException.class,()->service.graph(key,"main","src/Calc.java",null));
    }
    @Test void pendingAndFailedAnalysesRemainVisibleAsGapsAndDoNotContributeLinks() throws Exception {
        jdbc.update("UPDATE refactoring_jobs SET status='FAILED' WHERE commit_sha=?",move);
        service.index(key,extract);
        var choices=service.graph(key,extract,"src/Math.java",null);
        var graph=service.graph(key,extract,"src/Math.java",choices.elements().getFirst().id());
        assertEquals(1L,graph.coverage().get("failed"));
        assertTrue(graph.links().stream().noneMatch(e->e.relation().equals("MOVE")));
        assertTrue(graph.links().stream().noneMatch(e->e.relation().equals("RENAME")));
    }
    @Test void deletingDetectorResultsCascadesLinksAndNoLongerExposesOrphanedSnapshots() throws Exception {
        service.index(key,extract);
        jdbc.update("DELETE FROM detected_refactorings");
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM code_element_links",Integer.class));
        assertTrue(service.graph(key,extract,"src/Math.java",null).elements().isEmpty());
    }
    @Test void mergeTraversalUsesOnlyTheFirstParentEvenWhenOtherBranchWasIndexed() throws Exception {
        service.index(key,otherBranch);
        String merged;
        try(var git=Git.open(directory.toFile())) {
            git.checkout().setName("main").call();
            merged=git.merge().include(org.eclipse.jgit.lib.ObjectId.fromString(otherBranch))
                    .setStrategy(org.eclipse.jgit.merge.MergeStrategy.OURS).setMessage("Merge other branch").call().getNewHead().getName();
        }
        jdbc.update("INSERT INTO refactoring_jobs(repository_id,commit_sha,status) VALUES (1,?,'COMPLETED')",merged);
        service.index(key,merged);
        var choices=service.graph(key,merged,"src/Math.java",null);
        var graph=service.graph(key,merged,"src/Math.java",choices.elements().getFirst().id());
        assertEquals(6,graph.coverage().get("commits"));
        assertTrue(graph.nodes().stream().noneMatch(n->n.signature().contains("branchOnly")));
    }
    @Test void absentSourceHashesDoNotInventContinuityAndAreMarkedPartial() throws Exception {
        service.index(key,extract);
        jdbc.update("UPDATE code_element_snapshots SET source_hash=NULL WHERE commit_sha=?",rename);
        var choices=service.graph(key,extract,"src/Math.java",null);
        assertTrue(choices.partial());
        var graph=service.graph(key,extract,"src/Math.java",choices.elements().getFirst().id());
        assertTrue(graph.links().stream().noneMatch(e->e.relation().equals("CONTINUITY")));
    }

}

