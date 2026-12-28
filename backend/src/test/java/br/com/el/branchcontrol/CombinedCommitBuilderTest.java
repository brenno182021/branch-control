package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static br.com.el.branchcontrol.Models.*;
import static org.junit.jupiter.api.Assertions.*;

class CombinedCommitBuilderTest {
    @TempDir Path root;
    GitRunner runner=new GitRunner(30);
    Path repo;
    String git(String... args){return runner.require(repo,args).output().strip();}
    String commit(String file,String content) throws Exception {
        Files.writeString(repo.resolve(file),content);git("add",file);git("commit","-qm",file+" "+content.strip());return git("rev-parse","HEAD");
    }
    void fixture() throws Exception {
        repo=Files.createDirectories(root.resolve("repository")).toRealPath();
        git("init","-q","--initial-branch=target");git("config","user.name","Fixture");git("config","user.email","fixture@example.invalid");
        git("config","commit.gpgsign","false");git("config","core.autocrlf","false");
        git("config","core.hooksPath",root.resolve("no-hooks").toString());
        commit("a.txt","base\n");commit("b.txt","base\n");git("switch","-qc","source");
    }
    @Test void showsConflictsOfBothCommitsTogetherAndCreatesOneCommit() throws Exception {
        fixture();
        String first=commit("a.txt","source a\n"),second=commit("b.txt","source b\n");
        commit("excluded.txt","not selected\n");git("switch","-q","target");
        commit("a.txt","target a\n");String head=commit("b.txt","target b\n");
        var combined=new CombinedCommitBuilder(runner).build(repo,root.resolve("sandbox"),List.of(new Commit(first,"","first"),new Commit(second,"","second")));
        assertEquals(head,git("rev-parse","HEAD"));assertEquals("",git("status","--porcelain"));
        assertNotEquals(0,runner.run(repo,"cherry-pick","--no-gpg-sign",combined.hash()).code());
        assertEquals(Set.of("a.txt","b.txt"),new HashSet<>(git("diff","--name-only","--diff-filter=U").lines().toList()));
        git("checkout","--theirs","--","a.txt","b.txt");git("add","a.txt","b.txt");
        runner.require(repo,Map.of("GIT_EDITOR","true"),"cherry-pick","--continue","--no-gpg-sign");
        assertEquals("1",git("rev-list","--count",head+"..HEAD"));
        assertEquals(git("log","-1","--format=%B",first),git("log","-1","--format=%B"));
        assertFalse(Files.exists(repo.resolve("excluded.txt")));
    }
    @Test void singleCommitPreservesConventionalMessageAndBody() throws Exception {
        fixture();
        String message="feat(rhf): incluir cadastro\n\nDetalhes do cadastro.";
        String source=commit("a.txt","source\n");
        git("commit","--amend","-qm",message);source=git("rev-parse","HEAD");
        var combined=new CombinedCommitBuilder(runner).build(repo,root.resolve("sandbox"),List.of(new Commit(source,"","feat(rhf): incluir cadastro")));
        assertEquals(message,combined.message());
        assertEquals(message,git("log","-1","--format=%B",combined.hash()));
    }
    @Test void preparationDoesNotAbortAnExistingRealConflict() throws Exception {
        fixture();String source=commit("a.txt","source\n");git("switch","-q","target");commit("a.txt","target\n");
        assertNotEquals(0,runner.run(repo,"cherry-pick",source).code());
        String before=Files.readString(repo.resolve("a.txt"));
        new CombinedCommitBuilder(runner).build(repo,root.resolve("sandbox"),List.of(new Commit(source,"","source")));
        assertEquals(source,git("rev-parse","CHERRY_PICK_HEAD"));assertEquals(before,Files.readString(repo.resolve("a.txt")));
    }
    @Test void missingSelectedDependencyFailsBeforeTouchingOriginalConflict() throws Exception {
        fixture();String first=commit("a.txt","first\n");commit("a.txt","omitted dependency\n");String last=commit("a.txt","last\n");
        git("switch","-q","target");commit("a.txt","target\n");assertNotEquals(0,runner.run(repo,"cherry-pick",first).code());
        String before=Files.readString(repo.resolve("a.txt"));
        assertThrows(AppException.class,()->new CombinedCommitBuilder(runner).build(repo,root.resolve("sandbox"),List.of(new Commit(first,"","first"),new Commit(last,"","last"))));
        assertEquals(first,git("rev-parse","CHERRY_PICK_HEAD"));assertEquals(before,Files.readString(repo.resolve("a.txt")));
    }
}
