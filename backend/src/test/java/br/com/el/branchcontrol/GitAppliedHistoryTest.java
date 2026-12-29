package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import br.com.el.branchcontrol.Models.Commit;

class GitAppliedHistoryTest {
    @Test void verifiesApplicationAncestryWithoutWritingGitMetadata() throws Exception {
        Path root=Files.createTempDirectory("applied-history-");Path repo=Files.createDirectory(root.resolve("repo")).toRealPath();
        GitRunner runner=new GitRunner(30);
        try {
            runner.require(repo,"init","-q","--initial-branch=target");
            runner.require(repo,"config","user.name","Test");runner.require(repo,"config","user.email","test@example.invalid");
            runner.require(repo,"config","commit.gpgsign","false");runner.require(repo,"config","core.autocrlf","false");runner.require(repo,"config","core.hooksPath",root.resolve("no-hooks").toString());
            Files.writeString(repo.resolve("file.txt"),"base\n");runner.require(repo,"add",".");runner.require(repo,"commit","-qm","base");
            String base=runner.require(repo,"rev-parse","HEAD").output().strip();
            runner.require(repo,"switch","-qc","source");Files.writeString(repo.resolve("file.txt"),"source\n");
            runner.require(repo,"commit","-qam","source");String source=runner.require(repo,"rev-parse","HEAD").output().strip();
            runner.require(repo,"switch","target");Files.writeString(repo.resolve("file.txt"),"target\n");runner.require(repo,"commit","-qam","target");
            String before=runner.require(repo,"rev-parse","HEAD").output().strip();
            if(runner.run(repo,"cherry-pick",source).code()==0)throw new AssertionError("expected conflict");
            Files.writeString(repo.resolve("file.txt"),"resolved content\n");runner.require(repo,"add",".");
            runner.require(repo,Map.of("GIT_EDITOR","true"),"cherry-pick","--continue","--no-gpg-sign");
            String applied=runner.require(repo,"rev-parse","HEAD").output().strip();
            List<Commit> candidates=List.of(new Commit(source,"","source"));
            var history=new GitAppliedHistory(runner);Map<String,Set<String>> records=Map.of(applied,Set.of(source));
            String refs=runner.require(repo,"show-ref").output();
            if(!history.pending(repo,applied,candidates,records).isEmpty())throw new AssertionError("resolved application reappeared");
            if(history.pending(repo,before,candidates,records).size()!=1)throw new AssertionError("hidden from unrelated target");
            if(history.pending(repo,base,candidates,records).size()!=1)throw new AssertionError("hidden after reset");
            if(history.pending(repo,applied,candidates,Map.of("0".repeat(40),Set.of(source))).size()!=1)throw new AssertionError("missing result trusted");
            if(history.pending(repo,applied,candidates,Map.of()).size()!=1)throw new AssertionError("unrecorded result guessed");
            if(!runner.require(repo,"show-ref").output().equals(refs))throw new AssertionError("Git refs changed");
            if(!runner.require(repo,"status","--porcelain").output().isBlank())throw new AssertionError("checkout changed");
        } finally {try(var paths=Files.walk(root)){for(Path file:paths.sorted(Comparator.reverseOrder()).toList()){file.toFile().setWritable(true);Files.delete(file);}}}
    }
    public static void main(String[] args) throws Exception {
        new GitAppliedHistoryTest().verifiesApplicationAncestryWithoutWritingGitMetadata();
        System.out.println("PASS: conflict resolution ancestry, other destination, reset, missing objects and read-only comparison");
    }
}
